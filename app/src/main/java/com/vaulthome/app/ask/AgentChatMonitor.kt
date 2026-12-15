package com.vaulthome.app.ask

import com.vaulthome.events.QueryReply
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class AgentChatState(
    /** Agent turns by request id (pending and recently finished). */
    val jobs: Map<String, AgentJob> = emptyMap(),
)

/**
 * Client of doorbell coding-agent workers on the Event Sync Zenoh session. Workers are the vault/workers snapshots
 * that [LlamaSwitchMonitor] already follows, joined with caps v3 CodingAgent nodes ([CodingAgents.join]). Each turn is
 * a DoorbellRequest put on the worker's requestKey; progress arrives on vault/progress/<worker>/<id>, the terminal
 * callback on vault/callback/vaulthome (routed here by [DoorbellRouter]). A missed answer is fetched from the
 * progress queryable, then from the synced result note.
 */
object AgentChatMonitor {
    private val mutable = MutableStateFlow(AgentChatState())
    val state: StateFlow<AgentChatState> = mutable

    @Volatile var putter: ((String, String) -> Boolean)? = null
    @Volatile var querier: ((String, String?, Long) -> List<QueryReply>)? = null
    /** Vault-relative path -> note text from the synced vault (read-only), or null. */
    @Volatile var resultReader: (String) -> String? = { null }
    @Volatile var clock: () -> Long = System::currentTimeMillis
    @Volatile var random: () -> Int = { java.security.SecureRandom().nextInt() }
    @Volatile var run: (Runnable) -> Unit = { io.execute(it) }
    @Volatile var autoTick: Boolean = true

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "agent-chat").apply { isDaemon = true } }
    private const val QUERY_TIMEOUT_MS = 5_000L
    private const val GRACE_MS = 60_000L
    private const val POLL_MS = 5_000L
    /** Without any progress for this long, ask the progress queryable (a dropped sample or a reconnect). */
    private const val QUIET_POLL_MS = 20_000L

    init {
        runCatching { io.scheduleWithFixedDelay({ if (autoTick) runCatching { tick() } }, POLL_MS, POLL_MS, TimeUnit.MILLISECONDS) }
    }

    /** Coding-agent workers known right now. */
    fun workers(
        snapshots: Collection<WorkerSnapshot> = LlamaSwitchMonitor.state.value.workers.values,
        capsDocs: Collection<String> = ProviderMonitor.state.value.evidence.values.map { it.rawJson },
    ): List<AgentWorker> = CodingAgents.join(snapshots, capsDocs.flatMap { CodingAgents.parseCaps(it) })

    fun owns(id: String): Boolean = mutable.value.jobs.containsKey(id)

    fun job(id: String): AgentJob? = mutable.value.jobs[id]

    /** Why a turn cannot go to [worker] now, or null. */
    fun blockedReason(worker: AgentWorker?, s: AgentChatState = mutable.value): String? = when {
        worker == null -> "no coding agent online"
        putter == null -> "Event sync is off"
        s.jobs.values.any { it.workerId == worker.workerId && it.pending } -> "a turn is still running on ${worker.title}"
        else -> null
    }

    /** Send one turn. Returns the job (also in [state]); [AgentJob.Phase.NotSent] when it could not be sent. */
    fun send(worker: AgentWorker, prompt: String, sessionRef: String?): AgentJob {
        val now = clock()
        val id = AgentRequest.newId(now, random())
        val ref = sessionRef?.takeIf(AgentRequest::sessionRefOk)
        val base = AgentJob(id, worker.workerId, worker.device, prompt.trim(), ref, now)
        fun notSent(why: String) = base.copy(phase = AgentJob.Phase.NotSent, status = "NotSent", reason = why).also(::put)
        blockedReason(worker)?.let { return notSent(it) }
        val p = putter ?: return notSent("Event sync is off")
        val body = runCatching { AgentRequest.build(id, worker.workerId, prompt, ref) }.getOrElse { return notSent(it.message ?: "bad request") }
        put(base)
        val sent = runCatching { p(worker.requestKey, body) }.getOrDefault(false)
        if (!sent) return notSent("put on ${worker.requestKey} failed")
        return base
    }

    /**
     * After a restart: follow a turn sent earlier (persisted by the Ask view model). Asks the progress queryable, then
     * reads the result note; the job stays pending until one of them or the timeout ends it.
     */
    fun recover(job: AgentJob) {
        if (owns(job.id)) return
        put(job.copy(phase = if (job.phase.terminal) AgentJob.Phase.Waiting else job.phase))
        run { catchUp(job.id) }
    }

    fun forget(id: String) = mutable.update { s -> s.copy(jobs = s.jobs - id) }

    private fun put(job: AgentJob) = mutable.update { s -> s.copy(jobs = s.jobs + (job.id to job)) }

    private fun change(id: String, f: (AgentJob) -> AgentJob): AgentJob? {
        var out: AgentJob? = null
        mutable.update { s ->
            val cur = s.jobs[id] ?: return@update s
            val next = f(cur)
            out = next
            if (next == cur) s else s.copy(jobs = s.jobs + (id to next))
        }
        return out
    }

    /** Samples under vault/progress (wildcard subscription). Transport thread. */
    fun onProgress(key: String, payload: String) {
        val (_, id) = AgentRequest.progressKeyParts(key) ?: return
        if (!owns(id)) return
        val p = AgentProgress.parse(payload)?.takeIf { it.id == id } ?: return
        change(id) { AgentJobs.applyProgress(it, p, clock()) }
    }

    /** A callback [DoorbellRouter] gave to the agent chat. */
    fun onCallback(cb: Doorbell.Callback) {
        val next = change(cb.id) { AgentJobs.applyCallback(it, cb, clock()) } ?: return
        if (next.phase == AgentJob.Phase.Fetching) run { catchUp(cb.id) }
    }

    /** Progress queryable for the latest message, then the result note. */
    internal fun catchUp(id: String) {
        val job = job(id) ?: return
        querier?.let { q ->
            val replies = runCatching { q(AgentRequest.progressKey(job.workerId, id), null, QUERY_TIMEOUT_MS) }.getOrDefault(emptyList())
            replies.mapNotNull { AgentProgress.parse(it.payload) }.filter { it.id == id }.sortedBy { it.seq }
                .forEach { p -> change(id) { AgentJobs.applyProgress(it.copy(lastSeq = if (p.terminal) 0 else it.lastSeq), p, clock()) } }
        }
        val after = job(id) ?: return
        if (after.answer != null && after.phase == AgentJob.Phase.Fetching) {
            change(id) { it.copy(phase = if (it.status == "Done") AgentJob.Phase.Done else AgentJob.Phase.Failed) }
        }
        if (job(id)?.let { it.pending || it.answer == null && it.resultRef != null } == true) readNote(id)
    }

    private fun readNote(id: String) {
        val job = job(id) ?: return
        val rel = job.resultRef?.takeIf { it.startsWith("Agents/Results/") && ".." !in it } ?: AgentResultNote.path(id, job.startedMs)
        val text = runCatching { resultReader(rel) }.getOrNull() ?: return
        val note = AgentResultNote.parse(text) ?: return
        change(id) { AgentJobs.applyResultNote(it, note, clock()) }
    }

    internal fun tick() {
        val now = clock()
        for (job in mutable.value.jobs.values.filter { it.pending }) {
            when {
                now - job.startedMs > AgentRequest.TIMEOUT_MS + GRACE_MS -> {
                    readNote(job.id)
                    change(job.id) { AgentJobs.timedOut(it, now) }
                }
                job.phase == AgentJob.Phase.Fetching || now - job.updatedMs > QUIET_POLL_MS -> {
                    catchUp(job.id)
                    change(job.id) { if (it.pending) it.copy(updatedMs = now) else it }
                }
            }
        }
    }

    fun onSessionClosed() { /* jobs stay: the answer can still come from the result note or the next session */ }

    fun resetForTests() {
        putter = null
        querier = null
        resultReader = { null }
        clock = System::currentTimeMillis
        random = { 0x1234abcd }
        run = { it.run() }
        autoTick = false
        mutable.value = AgentChatState()
    }
}

/** The one subscriber entry for vault/callback/vaulthome and the vault/progress wildcard: routes by request id. */
object DoorbellSamples {
    fun onSample(key: String, payload: String) {
        when {
            key == Doorbell.CALLBACK_KEY -> {
                val cb = Doorbell.parseCallback(payload) ?: return
                when (DoorbellRouter.route(cb.id, AgentChatMonitor::owns, LlamaSwitchMonitor::owns)) {
                    DoorbellRouter.Target.Agent -> AgentChatMonitor.onCallback(cb)
                    DoorbellRouter.Target.Llama -> LlamaSwitchMonitor.onCallback(cb)
                    DoorbellRouter.Target.None -> Unit
                }
            }
            key.startsWith("vault/progress/") -> AgentChatMonitor.onProgress(key, payload)
            else -> LlamaSwitchMonitor.onSample(key, payload)
        }
    }
}
