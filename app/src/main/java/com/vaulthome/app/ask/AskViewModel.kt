package com.vaulthome.app.ask

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaulthome.app.VaultHomeApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
) {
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
        null -> null
    }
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
    private val sessions = graph.askSessions

    init {
        // Old history stored one entry per ask: turn each into a single-turn session (once).
        sessions.migrate(graph.queryHistory.state.value)
        // Continue the active session after a restart (thread hidden until Ask is used).
        sessions.state.value.active?.let { flow.value = AskSessionView.open(it).copy(hidden = true) }
    }

    fun onQuestionChange(value: String) {
        flow.value = flow.value.copy(question = value)
    }

    fun ask() {
        val q = flow.value.question.trim()
        if (q.isEmpty()) return
        job?.cancel()
        val prior = AskThread.priorMessages(flow.value.turns)
        flow.value = flow.value.copy(
            question = "",
            phase = AskPhase.CheckingNitro,
            hidden = false,
            returnTo = null,
        )
        job = viewModelScope.launch {
            val outcome = graph.askOrchestrator.ask(q, prior) { phase -> flow.value = flow.value.copy(phase = phase) }
            val turn = AskTurn(q, outcome)
            val doc = sessions.append(turn)
            flow.value = flow.value.copy(phase = null, turns = doc.active?.turns?.filter { it.outcome != null } ?: (flow.value.turns + turn), sessionId = doc.activeId)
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
        sessions.startNew()
        flow.value = AskUiState()
    }

    /** "New session": the next question starts a new persisted session. */
    fun newChat() {
        job?.cancel()
        sessions.startNew()
        flow.value = AskUiState()
    }

    /** Reopen a session from history: show its thread and make it active so follow-ups continue it. */
    fun openSession(id: String) {
        job?.cancel()
        val s = sessions.reopen(id).active?.takeIf { it.id == id } ?: return
        flow.value = AskSessionView.open(s)
        // A migrated session has no stored answer: ask its question again inside it.
        if (flow.value.turns.isEmpty()) { onQuestionChange(s.turns.last().question); ask() }
    }

    fun clearSessions() {
        job?.cancel()
        sessions.clear()
        flow.value = AskUiState()
    }

    fun cancel() {
        job?.cancel()
        flow.value = flow.value.copy(phase = null)
    }

    override fun onCleared() {
        job?.cancel()
    }
}
