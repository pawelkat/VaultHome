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
}
