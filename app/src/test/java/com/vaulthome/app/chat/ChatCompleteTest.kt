package com.vaulthome.app.chat

import com.vaulthome.app.ask.AskOrchestrator
import com.vaulthome.app.ask.AskSettings
import com.vaulthome.app.ask.ChatMessage
import com.vaulthome.app.ask.ChatOptions
import com.vaulthome.app.ask.ChatRemote
import com.vaulthome.app.ask.ChatReply
import com.vaulthome.app.ask.Health
import com.vaulthome.app.ask.NitroGateway
import com.vaulthome.app.ask.NitroPrompt
import com.vaulthome.app.ask.ProviderRouting
import com.vaulthome.app.ask.TailnetUrls
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [AskOrchestrator.complete] reuses Ask routing/health but must not run vault search. */
class ChatCompleteTest {
    private val towerx = TailnetUrls.derived("towerx", TailnetUrls.FALLBACK_SUFFIX)

    private class FakeNitro : NitroGateway {
        var healthCalls = 0
        var searchShouldNotRun = true
        val chats = mutableListOf<List<ChatMessage>>()
        val options = mutableListOf<ChatOptions>()
        val urls = mutableListOf<String>()
        override suspend fun health(baseUrl: String): Health { healthCalls++; return Health.Ok }
        override suspend fun chat(baseUrl: String, messages: List<ChatMessage>, options: ChatOptions): ChatReply {
            urls += baseUrl
            chats += messages
            this.options += options
            return ChatReply("pong", "bonsai-2.5-27b-q2_0")
        }
    }

    @Test fun completeSendsProvidedHistoryAndSkipsSearch() = runBlocking {
        val gw = FakeNitro()
        var searches = 0
        val o = AskOrchestrator(
            gw,
            { AskSettings(pinnedProviderId = ProviderRouting.TOWERX_PROVIDER_ID) },
            search = { searches++; error("search should not run") },
        )
        val history = listOf(
            ChatMessage("system", ChatSession.DEFAULT_SYSTEM),
            ChatMessage("user", "hello"),
            ChatMessage("assistant", "hi"),
            ChatMessage("user", "again"),
        )
        val out = o.complete(history) as ChatRemote.Ok
        assertEquals("pong", out.content)
        assertEquals("TowerX", out.host)
        assertEquals("bonsai-2.5-27b-q2_0", out.model)
        assertEquals(0, searches)
        assertEquals(1, gw.chats.size)
        assertEquals(history.map { it.role to it.content }, gw.chats[0].map { it.role to it.content })
        assertEquals(null, gw.options[0].skills)
        assertTrue(gw.urls[0] == towerx || gw.urls[0].contains("towerx"))
    }

    @Test fun askStillSendsOnlyTheQuestion() = runBlocking {
        val gw = FakeNitro()
        val o = AskOrchestrator(
            gw,
            { AskSettings(excludedProviderIds = setOf(ProviderRouting.TOWERX_PROVIDER_ID)) },
            search = { emptyList() },
        )
        o.ask("What is open?")
        assertEquals(listOf(NitroPrompt.messages("What is open?")), gw.chats)
    }
}
