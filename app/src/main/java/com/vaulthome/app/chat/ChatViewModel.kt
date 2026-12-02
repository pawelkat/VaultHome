package com.vaulthome.app.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.ChatRemote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class ChatUiState(
    val messages: List<Message> = emptyList(),
    val draft: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    val canRetry: Boolean = false,
    val host: String? = null,
    val model: String? = null,
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as VaultHomeApp).graph
    private val session = ChatSession { messages ->
        when (val r = graph.askOrchestrator.complete(messages)) {
            is ChatRemote.Ok -> ChatTurnResult(r.content, r.model, r.host)
            is ChatRemote.Failed -> throw ChatException(r.detail)
        }
    }
    private val flow = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = flow
    private var job: Job? = null

    fun onDraftChange(value: String) {
        flow.value = flow.value.copy(draft = value)
    }

    fun send() {
        val q = flow.value.draft.trim()
        if (q.isEmpty() || flow.value.busy) return
        job?.cancel()
        flow.value = flow.value.copy(draft = "", busy = true, error = null)
        job = viewModelScope.launch { runTurn { session.send(q) } }
    }

    fun retry() {
        if (!session.canRetry() || flow.value.busy) return
        job?.cancel()
        flow.value = flow.value.copy(busy = true, error = null)
        job = viewModelScope.launch { runTurn { session.retry() } }
    }

    fun newChat() {
        job?.cancel()
        session.newChat()
        flow.value = ChatUiState()
    }

    private suspend fun runTurn(block: suspend () -> ChatTurnResult) {
        publish(busy = true)
        try {
            val result = block()
            flow.value = flow.value.copy(
                messages = session.messages(),
                busy = false,
                error = null,
                canRetry = false,
                host = result.host ?: flow.value.host,
                model = result.model ?: flow.value.model,
            )
        } catch (e: CancellationException) {
            publish(busy = false)
            throw e
        } catch (e: Exception) {
            flow.value = flow.value.copy(
                messages = session.messages(),
                busy = false,
                error = e.message ?: "Chat failed",
                canRetry = session.canRetry(),
            )
        }
    }

    private fun publish(busy: Boolean) {
        flow.value = flow.value.copy(
            messages = session.messages(),
            busy = busy,
            canRetry = session.canRetry(),
        )
    }

    override fun onCleared() {
        job?.cancel()
    }
}
