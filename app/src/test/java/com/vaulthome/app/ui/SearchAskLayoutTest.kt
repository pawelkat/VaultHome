package com.vaulthome.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAskLayoutTest {
    @Test fun searchKeepsTheInputAtTheTopAndAskPutsItAtTheBottom() {
        assertEquals(QueryFieldSlot.Top, SearchAskLayout.fieldSlot(askMode = false))
        assertEquals(QueryFieldSlot.Bottom, SearchAskLayout.fieldSlot(askMode = true))
    }

    @Test fun askThreadDoesNotCoverAFileOpenedFromTheGraph() {
        assertTrue(SearchAskLayout.showsAskThread(askMode = true, askVisibleOrBusy = true, viewingOpenedFile = false))
        assertFalse(SearchAskLayout.showsAskThread(askMode = true, askVisibleOrBusy = true, viewingOpenedFile = true))
        assertFalse(SearchAskLayout.showsAskThread(askMode = false, askVisibleOrBusy = true, viewingOpenedFile = true))
        assertFalse(SearchAskLayout.showsAskThread(askMode = true, askVisibleOrBusy = false, viewingOpenedFile = false))
    }

    @Test fun askComposerPolicyExpandsCollapsesAndValidatesSubmit() {
        assertEquals(AskComposerMode.Expanded, AskComposerPolicy.toggle(AskComposerMode.Compact))
        assertEquals(AskComposerMode.Compact, AskComposerPolicy.toggle(AskComposerMode.Expanded))
        assertEquals(AskComposerMode.Compact, AskComposerPolicy.afterModeChange(askMode = false, current = AskComposerMode.Expanded))
        assertEquals(AskComposerMode.Expanded, AskComposerPolicy.afterModeChange(askMode = true, current = AskComposerMode.Expanded))
        assertEquals(AskComposerMode.Compact, AskComposerPolicy.afterSubmit())

        assertTrue(AskComposerPolicy.canSubmit("hello", busy = false))
        assertFalse(AskComposerPolicy.canSubmit("   \n  ", busy = false))
        assertFalse(AskComposerPolicy.canSubmit("hello", busy = true))

        assertEquals("0 chars", AskComposerPolicy.statsLabel(""))
        assertEquals("1 line · 5 chars", AskComposerPolicy.statsLabel("hello"))
        assertEquals("3 lines · 11 chars", AskComposerPolicy.statsLabel("a\nb\n1234567"))
        assertTrue(AskComposerPolicy.COMPACT_MAX_LINES > AskComposerPolicy.COMPACT_MIN_LINES)
    }
}
