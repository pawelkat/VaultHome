package com.vaulthome.app.chat

import com.vaulthome.app.ask.ChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChatSessionTest {
    private class Fake(
        var replies: MutableList<String> = mutableListOf("one", "two"),
        var error: Exception? = null,
    ) {
        val requests = mutableListOf<List<ChatMessage>>()
        val complete: suspend (List<ChatMessage>) -> ChatTurnResult = { messages ->
            requests += messages
            error?.let { throw it }
            val text = if (replies.isEmpty()) "ok" else replies.removeAt(0)
            ChatTurnResult(text, model = "bonsai-2.5-27b-q2_0", host = "TowerX")
        }
    }

    @Test fun messagesAccumulateAndRequestContainsFullHistoryInOrder() = runBlocking {
        val fake = Fake()
        val session = ChatSession(complete = fake.complete)
        session.send("Hi")
        session.send("How are you?")
        val visible = session.messages()
        assertEquals(listOf("user", "assistant", "user", "assistant"), visible.map { it.role })
        assertEquals(listOf("Hi", "one", "How are you?", "two"), visible.map { it.content })
        assertEquals(2, fake.requests.size)
        assertEquals(
            listOf("system", "user"),
            fake.requests[0].map { it.role },
        )
        assertEquals(ChatSession.DEFAULT_SYSTEM, fake.requests[0][0].content)
        assertEquals("Hi", fake.requests[0][1].content)
        assertEquals(
            listOf("system", "user", "assistant", "user"),
            fake.requests[1].map { it.role },
        )
        assertEquals(
            listOf(ChatSession.DEFAULT_SYSTEM, "Hi", "one", "How are you?"),
            fake.requests[1].map { it.content },
        )
    }

    @Test fun newChatClearsHistory() = runBlocking {
        val fake = Fake()
        val session = ChatSession(complete = fake.complete)
        session.send("Hi")
        session.newChat()
        assertTrue(session.messages().isEmpty())
        assertFalse(session.canRetry())
        session.send("Again")
        assertEquals(listOf("user", "assistant"), session.messages().map { it.role })
        assertEquals(listOf("Again", "two"), session.messages().map { it.content })
        assertEquals(2, fake.requests.size)
        assertEquals(listOf("system", "user"), fake.requests[1].map { it.role })
        assertEquals("Again", fake.requests[1][1].content)
        assertTrue(fake.requests[1].none { it.content == "Hi" || it.content == "one" })
    }

    @Test fun errorKeepsTheUserMessage() = runBlocking {
        val fake = Fake(error = ChatException("Nitro answer timed out"))
        val session = ChatSession(complete = fake.complete)
        try {
            session.send("Hi")
            fail("expected ChatException")
        } catch (e: ChatException) {
            assertEquals("Nitro answer timed out", e.message)
        }
        val msgs = session.messages()
        assertEquals(1, msgs.size)
        assertEquals("user", msgs[0].role)
        assertEquals("Hi", msgs[0].content)
        assertEquals("Nitro answer timed out", msgs[0].error)
        assertTrue(session.canRetry())
        assertEquals(listOf("system", "user"), session.requestMessages().map { it.role })
        assertEquals("Hi", session.requestMessages()[1].content)
    }

    @Test fun retryResendsFullHistoryAfterErrorThenAppendsReply() = runBlocking {
        val fake = Fake(error = ChatException("boom"))
        val session = ChatSession(complete = fake.complete)
        try {
            session.send("Hi")
            fail("expected ChatException")
        } catch (_: ChatException) { }
        fake.error = null
        val result = session.retry()
        assertEquals("one", result.content)
        assertEquals("TowerX", result.host)
        assertEquals(listOf("user", "assistant"), session.messages().map { it.role })
        assertEquals(null, session.messages()[0].error)
        assertFalse(session.canRetry())
        assertEquals(2, fake.requests.size)
        assertEquals(fake.requests[0].map { it.role to it.content }, fake.requests[1].map { it.role to it.content })
    }
}
