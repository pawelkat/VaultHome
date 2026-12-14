package com.vaulthome.app.towerx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TowerXRulesTest {
    @Test fun availability() {
        assertTrue(TowerXRules.askAvailable(true, true))
        assertTrue(TowerXRules.askAvailable(null, true))
        assertFalse(TowerXRules.askAvailable(false, true))
        assertFalse(TowerXRules.askAvailable(true, false))
        assertFalse(TowerXRules.askAvailable(true, null))
    }

    @Test fun keys() {
        // The power board token is no longer TowerX-specific: it comes from the Zorg graph (ZorgLiveliness.watchKeys).
        assertEquals(listOf("vault/presence/towerx"), TowerXKeys.WATCH)
    }

    @Test fun monitorFollowsOnlyTheAgentToken() {
        TowerXMonitor.onToken("devices/towerx-power", true)
        assertNull(TowerXMonitor.state.value.agentAlive)
        TowerXMonitor.onToken(TowerXKeys.AGENT_TOKEN, true)
        assertEquals(true, TowerXMonitor.state.value.agentAlive)
        TowerXMonitor.onSessionClosed()
        assertNull(TowerXMonitor.state.value.agentAlive)
    }
}
