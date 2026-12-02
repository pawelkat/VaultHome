package com.vaulthome.app.chat

import com.vaulthome.app.ask.ChatMessage

/**
 * One turn in a chat session. [role] is `system`, `user` or `assistant`.
 * [error] is set on a user message when the request failed; the message stays in history for retry.
 */
data class Message(
    val id: Long,
    val role: String,
    val content: String,
    val error: String? = null,
) {
    val isUser: Boolean get() = role == ROLE_USER
    val isAssistant: Boolean get() = role == ROLE_ASSISTANT
    val isSystem: Boolean get() = role == ROLE_SYSTEM

    companion object {
        const val ROLE_SYSTEM = "system"
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
    }
}

data class ChatTurnResult(val content: String, val model: String? = null, val host: String? = null)

class ChatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Persistence seam for later (app_settings/VaultHome/). Not used yet; [ChatSession] keeps history in memory.
 */
interface ChatStore {
    suspend fun load(): List<Message>
    suspend fun save(messages: List<Message>)
}

/**
 * In-memory multi-turn chat: messages accumulate, each request is the full history in order
 * (system + user/assistant), and a failed turn keeps the user message so [retry] can resend it.
 */
class ChatSession(
    private val systemPrompt: String = DEFAULT_SYSTEM,
    private val complete: suspend (List<ChatMessage>) -> ChatTurnResult,
) {
    private var nextId = 1L
    private val history = mutableListOf<Message>()

    fun messages(): List<Message> = history.toList()

    fun canRetry(): Boolean = history.lastOrNull()?.let { it.isUser && it.error != null } == true

    /** Full payload for `/v1/chat/completions`, in order. Failed user turns are included (content only). */
    fun requestMessages(): List<ChatMessage> = buildList {
        if (systemPrompt.isNotBlank()) add(ChatMessage(Message.ROLE_SYSTEM, systemPrompt))
        history.forEach { add(ChatMessage(it.role, it.content)) }
    }

    fun newChat() {
        history.clear()
    }

    suspend fun send(text: String): ChatTurnResult {
        val q = text.trim()
        require(q.isNotEmpty()) { "Empty message" }
        val user = Message(nextId++, Message.ROLE_USER, q)
        history += user
        return finishTurn(user)
    }

    suspend fun retry(): ChatTurnResult {
        val last = history.lastOrNull() ?: throw ChatException("Nothing to retry")
        if (!(last.isUser && last.error != null)) throw ChatException("Nothing to retry")
        history[history.lastIndex] = last.copy(error = null)
        return finishTurn(history.last())
    }

    private suspend fun finishTurn(user: Message): ChatTurnResult = try {
        val result = complete(requestMessages())
        history += Message(nextId++, Message.ROLE_ASSISTANT, result.content)
        result
    } catch (e: kotlinx.coroutines.CancellationException) {
        markError(user.id, "Cancelled")
        throw e
    } catch (e: Exception) {
        markError(user.id, e.message ?: "Chat failed")
        throw e
    }

    private fun markError(id: Long, detail: String) {
        val idx = history.indexOfFirst { it.id == id }
        if (idx >= 0) history[idx] = history[idx].copy(error = detail)
    }

    companion object {
        const val DEFAULT_SYSTEM = "You are a helpful assistant."
    }
}
