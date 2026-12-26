package com.vaulthome.app.ask

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaulthome.app.VaultHomeApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One question and its outcome in the Ask conversation. */
data class AskTurn(
    val question: String,
    val outcome: AskOutcome?,
)

data class AskUiState(
    val question: String = "",
    val phase: AskPhase? = null,
    /** Conversation so far, oldest first. The last turn with an [AskTurn.outcome] is the current answer. */
    val turns: List<AskTurn> = emptyList(),
    /** The cached conversation is hidden while a source note opened from it is on screen. */
    val hidden: Boolean = false,
    /** Path of the source note opened from the answer; leaving it (back) restores the cached conversation. */
    val returnTo: String? = null,
    /** Persisted [AskSession] this thread belongs to; null until the first question of a new session. */
    val sessionId: String? = null,
    /** Host label of the chat provider being tried (for "Asking <host>…"); null = generic text. */
    val phaseHost: String? = null,
    /** Coding-agent turn in flight (live steps in the pending bubble); null when none. */
    val agentPending: AgentJob? = null,
) {
    /** A chat ask or an agent turn is running. */
    val busy: Boolean get() = phase != null || agentPending != null

    /** Last completed answer; null while the first question is in flight or the thread is empty. */
    val outcome: AskOutcome? get() = turns.lastOrNull { it.outcome != null }?.outcome
    val asked: String get() = turns.lastOrNull { it.outcome != null }?.question.orEmpty()
}

/**
 * Pure transitions for the in-memory Ask conversation (unit-tested). Opening a source hides the thread
 * instead of dropping it; going back from that source shows it again with the same questions, answers and sources.
 */
object AskCache {
    fun visible(s: AskUiState, askMode: Boolean) = askMode && s.turns.any { it.outcome != null } && !s.hidden

    fun openSource(s: AskUiState, path: String): AskUiState =
        if (s.outcome == null) s else s.copy(hidden = true, returnTo = path)

    /** Back from [path]: when it is the source opened from the answer, unhide the thread and report true. */
    fun returnFrom(s: AskUiState, path: String): Pair<AskUiState, Boolean> =
        if (s.outcome != null && s.hidden && s.returnTo == path) s.copy(hidden = false, returnTo = null) to true
        else s to false

    fun canReturnFrom(s: AskUiState, path: String) = s.outcome != null && s.hidden && s.returnTo == path

    /** Switching Search/Ask: the cached conversation is shown again the next time Ask is active. */
    fun modeChanged(s: AskUiState): AskUiState = s.copy(hidden = false, returnTo = null)

    fun answered(question: String, outcome: AskOutcome, draft: String = question) = AskUiState(
        question = draft,
        turns = listOf(AskTurn(question, outcome)),
    )
}

/** Builds the prior chat messages a follow-up [AskOrchestrator.ask] should send. */
object AskThread {
    fun priorMessages(turns: List<AskTurn>): List<ChatMessage> = turns.mapNotNull { t ->
        val answer = answerText(t.outcome) ?: return@mapNotNull null
        listOf(ChatMessage("user", t.question), ChatMessage("assistant", answer))
    }.flatten()

    fun answerText(outcome: AskOutcome?): String? = when (outcome) {
        is AskOutcome.Nitro -> outcome.answer
        is AskOutcome.Local -> outcome.answer
        is AskOutcome.SearchOnly -> null
        // An agent turn's context lives in its own agent session (sessionRef), not in chat history.
        is AskOutcome.Agent -> null
        null -> null
    }
}

/** Agent job -> Ask outcome, and what the thread keeps as the next sessionRef (unit-tested). */
object AgentOutcomes {
    fun of(j: AgentJob): AskOutcome.Agent = AskOutcome.Agent(
        answer = j.answer.orEmpty(),
        worker = j.workerId,
        device = j.device,
        status = when {
            j.phase == AgentJob.Phase.Done -> "Done"
            else -> j.status ?: "Error"
        },
        requestId = j.id,
        sessionId = j.nextSessionRef,
        steps = j.steps,
        reason = j.reason,
        truncated = j.answerTruncated,
    )

    /** (ref to store, clear the stored one). Done stores the session; a rejected unknown session clears it. */
    fun sessionUpdate(j: AgentJob): Pair<String?, Boolean> = when {
        j.phase == AgentJob.Phase.Done -> j.nextSessionRef to false
        j.status == "Rejected" && j.reason?.contains("session", ignoreCase = true) == true -> null to true
        else -> null to false
    }
}

/** A sent agent turn persisted across restarts, so its answer is not lost (progress query, then the result note). */
object AgentPendingCodec {
    data class Pending(val job: AgentJob, val askSessionId: String?)

    fun encode(j: AgentJob, askSessionId: String?): String = JSONObject()
        .put("id", j.id).put("w", j.workerId).put("dev", j.device).put("q", j.prompt)
        .put("ref", j.sessionRef ?: JSONObject.NULL).put("t", j.startedMs).put("s", askSessionId ?: JSONObject.NULL).toString()

    fun decode(raw: String?): Pending? = runCatching {
        val o = JSONObject(raw ?: return null)
        val id = o.getString("id").takeIf(AgentRequest::idOk) ?: return null
        val w = o.getString("w").takeIf(WorkerSnapshot::slugOk) ?: return null
        val q = o.optString("q").ifBlank { return null }
        fun s(k: String) = if (o.isNull(k)) null else o.optString(k).ifBlank { null }
        Pending(AgentJob(id, w, o.optString("dev"), q, s("ref"), o.getLong("t")), s("s"))
    }.getOrNull()
}

/** Maps a stored session to the Ask UI thread (answered turns only). */
object AskSessionView {
    fun open(s: AskSession) = AskUiState(turns = s.turns.filter { it.outcome != null }, sessionId = s.id)
}

class AskViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as VaultHomeApp).graph
    private val flow = MutableStateFlow(AskUiState())
    val state: StateFlow<AskUiState> = flow
    private var job: Job? = null
    private var agentJob: Job? = null
    private val sessions = graph.askSessions
    private val pendingPrefs = app.getSharedPreferences("vaulthome_agent_pending", android.content.Context.MODE_PRIVATE)

    init {
        // Old history stored one entry per ask: turn each into a single-turn session (once).
        sessions.migrate(graph.queryHistory.state.value)
        // Continue the active session after a restart (thread hidden until Ask is used).
        sessions.state.value.active?.let { flow.value = AskSessionView.open(it).copy(hidden = true) }
        restorePendingAgent()
    }

    /** An agent turn sent before a restart: follow it again (its thread must still be the active one). */
    private fun restorePendingAgent() {
        val p = AgentPendingCodec.decode(pendingPrefs.getString(KEY_PENDING, null)) ?: return
        if (p.askSessionId != sessions.state.value.activeId) { clearPending(); return }
        AgentChatMonitor.recover(p.job)
        flow.value = flow.value.copy(agentPending = AgentChatMonitor.job(p.job.id) ?: p.job)
        follow(p.job.id)
    }

    private fun clearPending() = pendingPrefs.edit().remove(KEY_PENDING).apply()

    /** One turn to the coding-agent worker [workerId]; the thread's sessionRef continues its agent session. */
    private fun askAgent(q: String, workerId: String) {
        job?.cancel()
        agentJob?.cancel()
        val worker = AgentChatMonitor.workers().firstOrNull { it.workerId == workerId }
        val ref = AskSessions.agentRef(sessions.state.value, workerId)
        val now = System.currentTimeMillis()
        val sent = if (worker == null) {
            AgentJob(AgentRequest.newId(now, 0), workerId, "", q, ref, now, AgentJob.Phase.NotSent, status = "NotSent", reason = "$workerId is not online")
        } else {
            AgentChatMonitor.send(worker, q, ref)
        }
        flow.value = flow.value.copy(question = "", phase = null, phaseHost = null, hidden = false, returnTo = null, agentPending = sent.takeIf { it.pending })
        if (!sent.pending) { finishAgent(sent); return }
        pendingPrefs.edit().putString(KEY_PENDING, AgentPendingCodec.encode(sent, sessions.state.value.activeId)).apply()
        follow(sent.id)
    }

    private fun follow(id: String) {
        agentJob?.cancel()
        agentJob = viewModelScope.launch {
            val done = AgentChatMonitor.state.map { it.jobs[id] }.filterNotNull()
                .onEach { if (it.pending) flow.value = flow.value.copy(agentPending = it) }
                .first { !it.pending }
            finishAgent(done)
        }
    }

    private fun finishAgent(j: AgentJob) {
        val turn = AskTurn(j.prompt, AgentOutcomes.of(j))
        val doc = sessions.append(turn)
        val (ref, clear) = AgentOutcomes.sessionUpdate(j)
        val after = sessions.setAgent(doc.activeId, j.workerId, ref, clear)
        clearPending()
        AgentChatMonitor.forget(j.id)
        flow.value = flow.value.copy(
            agentPending = null,
            turns = after.active?.turns?.filter { it.outcome != null } ?: (flow.value.turns + turn),
            sessionId = after.activeId,
        )
    }

    /** Stop waiting for the running agent turn (the worker has no cancel; its result note stays in the vault). */
    private fun dropAgent() {
        agentJob?.cancel()
        flow.value.agentPending?.let { AgentChatMonitor.forget(it.id) }
        clearPending()
        flow.value = flow.value.copy(agentPending = null)
    }

    fun onQuestionChange(value: String) {
        flow.value = flow.value.copy(question = value)
    }

    fun ask() {
        val q = flow.value.question.trim()
        if (q.isEmpty()) return
        if (flow.value.agentPending != null) return
        graph.askSettings.state.value.agentWorkerId?.let { askAgent(q, it); return }
        job?.cancel()
        val prior = AskThread.priorMessages(flow.value.turns)
        flow.value = flow.value.copy(
            question = "",
            phase = AskPhase.CheckingNitro,
            hidden = false,
            returnTo = null,
        )
        job = viewModelScope.launch {
            val outcome = graph.askOrchestrator.ask(
                q, prior,
                onPhase = { phase -> flow.value = flow.value.copy(phase = phase) },
                onProvider = { host -> flow.value = flow.value.copy(phaseHost = host) },
            )
            val turn = AskTurn(q, outcome)
            val doc = sessions.append(turn)
            flow.value = flow.value.copy(phase = null, phaseHost = null, turns = doc.active?.turns?.filter { it.outcome != null } ?: (flow.value.turns + turn), sessionId = doc.activeId)
        }
    }

    /**
     * Re-run or restore a history Ask. If the last cached answer is for [question], the thread is shown again
     * (no new request); otherwise [ask] runs as a new turn.
     */
    fun replay(question: String) {
        val q = question.trim()
        if (q.isEmpty()) return
        val cur = flow.value
        if (cur.asked == q && cur.outcome != null) {
            flow.value = cur.copy(question = q, hidden = false, returnTo = null, phase = null)
            return
        }
        onQuestionChange(q)
        ask()
    }

    /** Opening a source from the answer keeps the conversation cached (hidden) so back from that note restores it. */
    fun openSource(path: String) {
        flow.value = AskCache.openSource(flow.value, path)
    }

    /** Called when navigating back from [path]; returns true when it restored the cached conversation. */
    fun returnFrom(path: String): Boolean {
        val (next, restored) = AskCache.returnFrom(flow.value, path)
        flow.value = next
        return restored
    }

    fun modeChanged() {
        flow.value = AskCache.modeChanged(flow.value)
    }

    /** Hides the conversation (the home body goes back to the note); keeps the turns and the draft. */
    fun dismissAnswer() {
        job?.cancel()
        flow.value = flow.value.copy(phase = null, hidden = true)
    }

    /** Clear button in Ask mode: empties the field and starts a new conversation. */
    fun clear() {
        job?.cancel()
        dropAgent()
        sessions.startNew()
        flow.value = AskUiState()
    }

    /** "New session": the next question starts a new persisted session. */
    fun newChat() {
        job?.cancel()
        dropAgent()
        sessions.startNew()
        flow.value = AskUiState()
    }

    /** Reopen a session from history: show its thread and make it active so follow-ups continue it. */
    fun openSession(id: String) {
        job?.cancel()
        dropAgent()
        val s = sessions.reopen(id).active?.takeIf { it.id == id } ?: return
        flow.value = AskSessionView.open(s)
        // A migrated session has no stored answer: ask its question again inside it.
        if (flow.value.turns.isEmpty()) { onQuestionChange(s.turns.last().question); ask() }
    }

    /** Delete one persisted session. If it was the active session, reset the active thread view. */
    fun deleteSession(id: String) {
        val wasActive = sessions.state.value.activeId == id || flow.value.sessionId == id
        if (wasActive) {
            job?.cancel()
            dropAgent()
        }
        sessions.delete(id)
        if (wasActive) flow.value = AskUiState()
    }

    fun clearSessions() {
        job?.cancel()
        dropAgent()
        sessions.clear()
        flow.value = AskUiState()
    }

    fun cancel() {
        job?.cancel()
        dropAgent()
        flow.value = flow.value.copy(phase = null, phaseHost = null)
    }

    override fun onCleared() {
        job?.cancel()
        agentJob?.cancel()
    }

    private companion object {
        const val KEY_PENDING = "job"
    }
}
