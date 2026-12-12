package com.vaulthome.app.ask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskCacheTest {
    private val cites = listOf(Citation("Daily/2026-10-31.md", "", "walked"))
    private val nitro = AskOutcome.Nitro("You walked.", "qwen3", cites, null)
    private val answered = AskCache.answered("what I did yesterday?", nitro)

    @Test fun openSourceHidesButKeepsAnswerAndBackRestoresIt() {
        assertTrue(AskCache.visible(answered, askMode = true))
        val opened = AskCache.openSource(answered, "Daily/2026-10-31.md")
        assertFalse(AskCache.visible(opened, askMode = true))
        assertEquals(answered.outcome, opened.outcome)
        assertTrue(AskCache.canReturnFrom(opened, "Daily/2026-10-31.md"))

        val (back, restored) = AskCache.returnFrom(opened, "Daily/2026-10-31.md")
        assertTrue(restored)
        assertTrue(AskCache.visible(back, askMode = true))
        assertEquals(answered.asked, back.asked)
        assertEquals(answered.question, back.question)
        assertEquals(answered.outcome, back.outcome)
        assertNull(back.returnTo)
    }

    @Test fun backFromAWikilinkInsideTheSourceDoesNotRestoreYet() {
        val opened = AskCache.openSource(answered, "Daily/2026-10-31.md")
        val (still, restored) = AskCache.returnFrom(opened, "People/Anna.md")
        assertFalse(restored)
        assertFalse(AskCache.visible(still, askMode = true))
        assertTrue(AskCache.returnFrom(still, "Daily/2026-10-31.md").second)
    }

    @Test fun noAnswerNothingToRestore() {
        val empty = AskUiState()
        assertEquals(empty, AskCache.openSource(empty, "x.md"))
        assertFalse(AskCache.returnFrom(empty, "x.md").second)
    }

    @Test fun modeSwitchShowsCachedAnswerAgainInAsk() {
        val opened = AskCache.openSource(answered, "Daily/2026-10-31.md")
        val switched = AskCache.modeChanged(opened)
        assertFalse(AskCache.visible(switched, askMode = false))
        assertTrue(AskCache.visible(switched, askMode = true))
    }
}

class AskThreadTest {
    private val first = AskTurn("Where is nitro5?", AskOutcome.Nitro("On the desk.", "qwen3", emptyList(), null, host = "TowerX"))
    private val second = AskTurn("And the S24?", AskOutcome.Nitro("In the bag.", "qwen3", emptyList(), null, host = "TowerX"))

    @Test fun priorMessagesAreUserAssistantPairsInOrder() {
        val msgs = AskThread.priorMessages(listOf(first, second))
        assertEquals(listOf("user", "assistant", "user", "assistant"), msgs.map { it.role })
        assertEquals(listOf("Where is nitro5?", "On the desk.", "And the S24?", "In the bag."), msgs.map { it.content })
    }

    @Test fun searchOnlyTurnsAreSkippedInPriorMessages() {
        val onlySearch = AskTurn(
            "find notes",
            AskOutcome.SearchOnly(NitroSkip.Down, "down", "no local", emptyList(), null),
        )
        assertTrue(AskThread.priorMessages(listOf(onlySearch)).isEmpty())
        val mixed = AskThread.priorMessages(listOf(onlySearch, first))
        assertEquals(listOf("Where is nitro5?", "On the desk."), mixed.map { it.content })
    }

    @Test fun nitroPromptAppendsTheNewQuestionAfterPriorTurns() {
        val prior = AskThread.priorMessages(listOf(first))
        val msgs = NitroPrompt.messages("And the S24?", prior)
        assertEquals(listOf("user", "assistant", "user"), msgs.map { it.role })
        assertEquals("And the S24?", msgs.last().content)
        assertEquals(listOf(ChatMessage("user", "solo")), NitroPrompt.messages("solo"))
    }
}
