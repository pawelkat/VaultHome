package com.vaulthome.app.ask

import com.vaulthome.events.QueryReply
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One model switch this phone asked for. */
data class SwitchJob(
    val id: String,
    val workerId: String,
    val device: String,
    val modelId: String,
    val modelLabel: String,
    val startedMs: Long,
    val phase: Phase,
    val reason: String? = null,
    val resultRef: String? = null,
    val endedMs: Long? = null,
) {
    enum class Phase(val terminal: Boolean) {
        /** Put on the worker's request key; waiting for the callback. */
        Waiting(false),
        Done(true),
        Rejected(true),
        Failed(true),
        TimedOut(true),
        NotSent(true),
    }

    val pending: Boolean get() = !phase.terminal

    /** One status line for the Providers page. */
    fun line(nowMs: Long, workerStatus: String?): String = when (phase) {
        Phase.Waiting -> buildString {
            append("Switching to $modelLabel… ${elapsed(nowMs - startedMs)}")
            workerStatus?.let { append(" · worker $it") }
            append(" · this can take several minutes")
        }
        Phase.Done -> "Switched to $modelLabel"
        Phase.Rejected -> "Switch to $modelLabel refused: ${reason ?: "rejected"}"
        Phase.Failed -> "Switch to $modelLabel failed: ${reason ?: "error"}" + (resultRef?.let { " · report $it" } ?: "")
        Phase.TimedOut -> "No answer from $workerId after ${Doorbell.TIMEOUT_MS / 60_000} min; check caps"
        Phase.NotSent -> "Switch not sent: ${reason ?: "no Zenoh session"}"
    }

    companion object {
        fun elapsed(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
        }
    }
}

data class LlamaSwitchState(
    /** Live LlamaSwitch (and other) worker snapshots by worker id, from the `vault/workers/` wildcard. */
    val workers: Map<String, WorkerSnapshot> = emptyMap(),
    /** Last switch per worker id (pending or finished). */
    val jobs: Map<String, SwitchJob> = emptyMap(),
    /** Worker id -> wall-clock ms until which switching stays disabled after a quiet-hours refusal. */
    val quietUntil: Map<String, Long> = emptyMap(),
)

/**
 * Generic LlamaSwitch client on the Event Sync Zenoh session. Workers come from the `vault/workers/` wildcard (liveliness plus
 * snapshot puts and queries); a switch is a doorbell `switch <modelId>` put on the worker's advertised `requestKey`,
 * sent as `vaulthome` with `approved: true` after the user confirmed. The terminal callback arrives on
 * `vault/callback/vaulthome`; then caps are refreshed so `servesModel` shows the new model.
 */
object LlamaSwitchMonitor {
    private val mutable = MutableStateFlow(LlamaSwitchState())
    val state: StateFlow<LlamaSwitchState> = mutable

    /** `(key, payload) -> sent`, set while a Zenoh session runs. */
    @Volatile var putter: ((String, String) -> Boolean)? = null

    /** `(selector, payload, timeoutMs) -> replies`, set while a Zenoh session runs. */
    @Volatile var querier: ((String, String?, Long) -> List<QueryReply>)? = null

    /** Caps refresh after a switch ends (default: [ProviderMonitor.refresh]). */
    @Volatile var refreshCaps: (String) -> Unit = { ProviderMonitor.refresh(it) }

    @Volatile var clock: () -> Long = System::currentTimeMillis

    @Volatile var random: () -> Int = { java.security.SecureRandom().nextInt() }

    /** Background work; tests make it synchronous. */
    @Volatile var run: (Runnable) -> Unit = { io.execute(it) }

    /** Background poll/timeout tick; tests call [tick] themselves. */
    @Volatile var autoTick: Boolean = true

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "llama-switch").apply { isDaemon = true } }

    private const val QUERY_TIMEOUT_MS = 5_000L
    /** Slack on top of the request timeout before the phone gives up waiting. */
    private const val GRACE_MS = 60_000L
    const val QUIET_COOLDOWN_MS = 15 * 60_000L
    private const val POLL_MS = 5_000L

    init {
        runCatching {
            io.scheduleWithFixedDelay({ if (autoTick) runCatching { tick() } }, POLL_MS, POLL_MS, TimeUnit.MILLISECONDS)
        }
    }

    /** Liveliness on the `vault/workers/` wildcard (and the wildcard itself going false when the session ends). */
    fun onToken(key: String, alive: Boolean) {
        if (key == WorkerSnapshot.WILDCARD) { if (!alive) onSessionClosed(); return }
        val id = WorkerSnapshot.idOfKey(key) ?: return
        if (!alive) {
            mutable.update { it.copy(workers = it.workers - id) }
            return
        }
        run { fetchWorker(id) }
    }

    /** Plain samples: worker snapshot puts and our callbacks. Transport thread. */
    fun onSample(key: String, payload: String) {
        when {
            key == Doorbell.CALLBACK_KEY -> Doorbell.parseCallback(payload)?.let(::onCallback)
            WorkerSnapshot.idOfKey(key) != null -> WorkerSnapshot.parse(payload)?.takeIf { key.endsWith("/${it.workerId}") }?.let(::putWorker)
        }
    }

    /** True when [id] is a switch this phone sent (callback routing, see [DoorbellRouter]). */
    fun owns(id: String): Boolean = mutable.value.jobs.values.any { it.id == id }

    fun onSessionStarted() {
        run { fetchAllWorkers() }
    }

    /** Session ended: workers are unknown. Transport hooks are owned (and cleared) by the event sync service. */
    fun onSessionClosed() {
        mutable.update { it.copy(workers = emptyMap()) }
    }

    private fun putWorker(w: WorkerSnapshot) = mutable.update { it.copy(workers = it.workers + (w.workerId to w)) }

    private fun fetchWorker(id: String) {
        val q = querier ?: return
        val replies = runCatching { q("${WorkerSnapshot.PREFIX}$id", null, QUERY_TIMEOUT_MS) }.getOrDefault(emptyList())
        replies.firstNotNullOfOrNull { r -> WorkerSnapshot.parse(r.payload)?.takeIf { it.workerId == id } }?.let(::putWorker)
    }

    fun fetchAllWorkers() {
        val q = querier ?: return
        val replies = runCatching { q(WorkerSnapshot.WILDCARD, null, QUERY_TIMEOUT_MS) }.getOrDefault(emptyList())
        replies.mapNotNull { WorkerSnapshot.parse(it.payload) }.forEach(::putWorker)
    }

    /** Why [target] cannot switch now, or null when it can. */
    fun blockedReason(target: SwitchTarget, s: LlamaSwitchState = mutable.value, now: Long = clock()): String? {
        val w = target.worker ?: return "no LlamaSwitch worker for ${target.provider.hostLabel}"
        val live = s.workers[w.workerId] ?: w
        return when {
            putter == null -> "Event sync is off"
            s.jobs[w.workerId]?.pending == true -> "a switch is running"
            live.status == "Busy" -> "worker ${w.workerId} is busy"
            live.status == "QuietHours" -> "quiet hours on ${target.provider.hostLabel}"
            (s.quietUntil[w.workerId] ?: 0L) > now -> "quiet hours on ${target.provider.hostLabel} (refused at the last try)"
            else -> null
        }
    }

    /**
     * Send `switch <modelId>` for [model] to [target]'s worker. Call only after the user confirmed. Returns the job
     * (also in [state]); a [SwitchJob.Phase.NotSent] job when it could not be sent.
     */
    fun requestSwitch(target: SwitchTarget, model: ChatModelInfo): SwitchJob {
        val now = clock()
        val worker = target.worker
        val modelId = model.modelId
        val id = Doorbell.requestId(now, random())
        fun notSent(why: String): SwitchJob {
            val job = SwitchJob(id, worker?.workerId ?: "", target.provider.device, modelId ?: "", model.label, now, SwitchJob.Phase.NotSent, why, endedMs = now)
            if (worker != null) mutable.update { it.copy(jobs = it.jobs + (worker.workerId to job)) }
            return job
        }
        if (worker == null || !worker.isLlamaSwitch) return notSent("no LlamaSwitch worker")
        if (modelId == null || !CapsModels.modelIdOk(modelId)) return notSent("model has no safe id")
        if (target.models.none { it.modelId == modelId }) return notSent("model is not in the advertised list")
        blockedReason(target)?.let { return notSent(it) }
        val put = putter ?: return notSent("Event sync is off")
        val body = Doorbell.request(id, worker, Doorbell.switchBody(modelId), approved = true)
        val job = SwitchJob(id, worker.workerId, worker.device, modelId, model.label, now, SwitchJob.Phase.Waiting)
        mutable.update { it.copy(jobs = it.jobs + (worker.workerId to job)) }
        val sent = runCatching { put(worker.requestKey, body) }.getOrDefault(false)
        if (!sent) return notSent("put on ${worker.requestKey} failed")
        return job
    }

    internal fun onCallback(cb: Doorbell.Callback) {
        val now = clock()
        var ended: SwitchJob? = null
        mutable.update { s ->
            val (wid, job) = s.jobs.entries.firstOrNull { it.value.id == cb.id && it.value.pending }?.toPair() ?: return@update s
            val phase = when (cb.status) {
                "Done" -> SwitchJob.Phase.Done
                "Rejected" -> SwitchJob.Phase.Rejected
                "Timeout", "Expired" -> SwitchJob.Phase.TimedOut
                else -> SwitchJob.Phase.Failed
            }
            val next = job.copy(phase = phase, reason = cb.reason ?: cb.status.takeIf { phase == SwitchJob.Phase.Failed }, resultRef = cb.resultRef, endedMs = now)
            ended = next
            val quiet = phase == SwitchJob.Phase.Rejected && cb.reason?.contains("quiet hours", ignoreCase = true) == true
            s.copy(
                jobs = s.jobs + (wid to next),
                quietUntil = if (quiet) s.quietUntil + (wid to now + QUIET_COOLDOWN_MS) else s.quietUntil,
            )
        }
        ended?.let { job -> run { afterEnd(job) } }
    }

    private fun afterEnd(job: SwitchJob) {
        // A switch (or a rollback) restarts llama-server: read caps so servesModel, nCtx and ready are current.
        runCatching { refreshCaps(job.device) }
        fetchWorker(job.workerId)
    }

    /** Periodic: poll the worker while a switch is pending, and give up after the request timeout. */
    internal fun tick() {
        val now = clock()
        val pending = mutable.value.jobs.values.filter { it.pending }
        for (job in pending) {
            if (now - job.startedMs > Doorbell.TIMEOUT_MS + GRACE_MS) {
                var timedOut: SwitchJob? = null
                mutable.update { s ->
                    val cur = s.jobs[job.workerId]?.takeIf { it.id == job.id && it.pending } ?: return@update s
                    timedOut = cur.copy(phase = SwitchJob.Phase.TimedOut, endedMs = now)
                    s.copy(jobs = s.jobs + (job.workerId to timedOut!!))
                }
                timedOut?.let(::afterEnd)
            } else {
                fetchWorker(job.workerId)
            }
        }
    }

    fun dismiss(workerId: String) = mutable.update { s ->
        if (s.jobs[workerId]?.pending == true) s else s.copy(jobs = s.jobs - workerId)
    }

    fun resetForTests() {
        putter = null
        querier = null
        refreshCaps = {}
        clock = System::currentTimeMillis
        random = { 0x1234 }
        run = { it.run() }
        autoTick = false
        mutable.value = LlamaSwitchState()
    }
}
