package com.vaulthome.app.devices

import com.vaulthome.app.ask.HealthSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLogicTest {
    private val now = 1_000_000L
    private val ok = HealthSample(true, "up", now - 5_000)
    private val failed = HealthSample(false, "refused", now - 5_000)
    private val stale = HealthSample(true, "up", now - DeviceLive.HEALTH_TTL_MS - 1)
    private val bundled = DeviceRegistryJson.bundled()
    private val towerx = bundled.byId("towerx")!!
    private val board = bundled.byId("towerx-power")!!
    private val power = towerx.power!!

    @Test fun tokenDecidesBeforeHealth() {
        assertEquals(Live.Online, DeviceLive.of(true, failed, now))
        assertEquals(Live.Offline, DeviceLive.of(false, ok, now))
    }

    @Test fun healthDecidesWithoutToken() {
        assertEquals(Live.Online, DeviceLive.of(null, ok, now))
        assertEquals(Live.Offline, DeviceLive.of(null, failed, now))
        assertEquals(Live.Unknown, DeviceLive.of(null, stale, now))
        assertEquals(Live.Unknown, DeviceLive.of(null, null, now))
    }

    @Test fun aliveSourcePerDevice() {
        val tokens: (String) -> Boolean? = { if (it == "devices/towerx-power") true else null }
        assertEquals(true, DeviceLive.alive(board, tokens) { null })
        assertEquals(true, DeviceLive.alive(towerx, tokens) { if (it == "towerx") true else null })
        assertNull(DeviceLive.alive(bundled.byId("nitro5")!!, tokens) { null })
        assertNull(DeviceLive.alive(board, { null }) { true })
        // Any board key is watched now (no towerx-power hardcode).
        val other = board.copy(liveliness = "devices/other")
        assertEquals(false, DeviceLive.alive(other, { if (it == "devices/other") false else null }) { true })
        assertNull(DeviceLive.alive(other, tokens) { true })
    }

    @Test fun powerButtonsFollowTheDescriptor() {
        assertEquals(listOf(PowerAction.Status, PowerAction.On, PowerAction.Off), PowerUi.buttons(power))
        assertEquals(listOf(PowerAction.On), PowerUi.buttons(power.copy(actions = listOf("on"))))
        assertTrue(PowerUi.needsConfirm(power, PowerAction.Off))
        assertFalse(PowerUi.needsConfirm(power, PowerAction.On))
        assertFalse(PowerUi.needsConfirm(power, PowerAction.Status))
    }

    @Test fun powerGreyedUnlessBoardOnlineAndIdle() {
        val alive: (String) -> Boolean? = { if (it == "devices/towerx-power") true else null }
        assertTrue(PowerUi.enabled(power, false, alive))
        assertFalse(PowerUi.enabled(power, false) { false })
        assertFalse(PowerUi.enabled(power, false) { null })
        assertFalse(PowerUi.enabled(power, true, alive))
        assertFalse(PowerUi.enabled(power.copy(key = "devices/unwatched"), false, alive))
        assertTrue(PowerUi.enabled(power.copy(key = "devices/garage"), false) { it == "devices/garage" })
    }

    @Test fun dialogAndCooldownWording() {
        assertEquals("Force off TowerX?", PowerUi.confirmTitle("TowerX", PowerAction.Off))
        assertEquals("Holds the power button for 6 s. Unsaved work on TowerX is lost.", PowerUi.confirmText("TowerX", power, PowerAction.Off))
        assertEquals("After a pulse the board ignores another for 45 s.", PowerUi.cooldownNote(power))
        assertNull(PowerUi.cooldownNote(power.copy(cooldownS = 0)))
    }

    @Test fun lastSeenWording() {
        assertEquals("now", LastSeen.text(null, now, Live.Online))
        assertEquals("never seen", LastSeen.text(null, now, Live.Offline))
        assertEquals("just now", LastSeen.text(now - 30_000, now, Live.Offline))
        assertEquals("5 min ago", LastSeen.text(now - 300_000, now, Live.Unknown))
        assertEquals("3 h ago", LastSeen.text(now - 3 * 3_600_000, now, Live.Offline))
        assertEquals("2 d ago", LastSeen.text(now - 2 * 86_400_000, now, Live.Offline))
    }
}
