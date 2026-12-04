package com.vaulthome.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchAskLayoutTest {
    @Test fun searchKeepsTheInputAtTheTopAndAskPutsItAtTheBottom() {
        assertEquals(QueryFieldSlot.Top, SearchAskLayout.fieldSlot(askMode = false))
        assertEquals(QueryFieldSlot.Bottom, SearchAskLayout.fieldSlot(askMode = true))
    }
}
