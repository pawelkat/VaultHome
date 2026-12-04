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

class AskViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as VaultHomeApp).graph
    private val flow = MutableStateFlow(AskUiState())
    val state: StateFlow<AskUiState> = flow
    private var job: Job? = null

    fun onQuestionChange(value: String) {
        flow.value = flow.value.copy(question = value)
    }

    fun ask() {
        val q = flow.value.question.trim()
        if (q.isEmpty()) return
        graph.queryHistory.record(q, com.vaulthome.app.search.QueryMode.Ask)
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
            flow.value = flow.value.copy(phase = null, turns = flow.value.turns + AskTurn(q, outcome))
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
            graph.queryHistory.record(q, com.vaulthome.app.search.QueryMode.Ask)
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
        flow.value = AskUiState()
    }

    fun newChat() {
        job?.cancel()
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
