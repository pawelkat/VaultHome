package com.vaulthome.app.zorg

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZorgLivelinessTest {
    @After fun reset() = ZorgLiveliness.onSessionClosed()

    @Test fun exactKeysAndWildcardClose() {
        ZorgLiveliness.onToken("devices/towerx-power", true)
        ZorgLiveliness.onToken("devices/garage", false)
        assertEquals(true, ZorgLiveliness.alive("devices/towerx-power"))
        assertEquals(false, ZorgLiveliness.alive("devices/garage"))
        assertNull(ZorgLiveliness.alive("devices/other"))
        ZorgLiveliness.onToken("devices/*", true) // ignored
        assertEquals(true, ZorgLiveliness.alive("devices/towerx-power"))
        ZorgLiveliness.onToken("devices/*", false) // session closing
        assertNull(ZorgLiveliness.alive("devices/towerx-power"))
    }

    @Test fun sessionClosedForgets() {
        ZorgLiveliness.onToken("devices/towerx-power", true)
        ZorgLiveliness.onSessionClosed()
        assertNull(ZorgLiveliness.alive("devices/towerx-power"))
    }

    @Test fun watchKeysAddBoardWildcardAndGraphKeys() {
        val base = listOf("vault/presence/towerx", "vault/presence/*", "vault/workers/*")
        assertEquals(base + "devices/*" + "devices/towerx-power", ZorgLiveliness.watchKeys(base, ZorgFixtures.model))
        assertEquals(base + "devices/*", ZorgLiveliness.watchKeys(base, ZorgModel.EMPTY))
    }
}
