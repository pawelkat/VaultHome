package com.vaulthome.app.devices

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerControlTest {
    @After fun reset() = PowerControl.resetForTests()

    @Test fun keys() {
        assertEquals("devices/towerx-power/call/power_on", PowerKeys.call(PowerAction.On.tool, "devices/towerx-power"))
        assertEquals("devices/garage/call/power_off", PowerKeys.call(PowerAction.Off.tool, "devices/garage"))
    }

    @Test fun refuse() {
        val k = "devices/towerx-power"
        assertNotNull(PowerRules.refuse(PowerAction.On, k, true, connected = false, confirmed = false))
        assertNotNull(PowerRules.refuse(PowerAction.On, k, null, connected = true, confirmed = false))
        assertNotNull(PowerRules.refuse(PowerAction.On, k, false, connected = true, confirmed = false))
        assertNotNull(PowerRules.refuse(PowerAction.Off, k, true, connected = true, confirmed = false))
        assertNull(PowerRules.refuse(PowerAction.Off, k, true, connected = true, confirmed = true))
        assertNull(PowerRules.refuse(PowerAction.On, k, true, connected = true, confirmed = false))
    }

    @Test fun replies() {
        assertEquals(
            "power GPIO27 HIGH, reset GPIO26 HIGH, cooldown 0 ms, ip 192.168.1.30",
            PowerRules.parseReply("""{"ok":true,"result":{"text":"power GPIO27 HIGH, reset GPIO26 HIGH, cooldown 0 ms, ip 192.168.1.30"}}""").getOrThrow(),
        )
        assertEquals("cooldown", PowerRules.parseReply("""{"ok":false,"error":"cooldown"}""").exceptionOrNull()?.message)
        assertTrue(PowerRules.parseReply(null).isFailure)
        assertTrue(PowerRules.parseReply("nope").isFailure)
    }

    @Test fun anyBoardKeyWorksWhenItsTokenIsAlive() = runBlocking {
        val calls = ArrayList<Pair<String, String?>>()
        PowerControl.caller = { sel, payload, _ -> calls += sel to payload; """{"ok":true,"result":{"text":"pulsed"}}""" }
        PowerControl.liveliness = { it == "devices/garage" }
        assertEquals("pulsed", PowerControl.power(PowerAction.On, "devices/garage").getOrThrow())
        assertEquals("pulsed", PowerControl.power(PowerAction.Off, "devices/garage", confirmed = true).getOrThrow())
        assertEquals(listOf("devices/garage/call/power_on" to null, "devices/garage/call/power_off" to PowerKeys.OFF_PAYLOAD), calls)
        assertEquals("Force off: pulsed", PowerControl.state.value.lastReply["devices/garage"])
        assertTrue(PowerControl.state.value.busy.isEmpty())
    }

    @Test fun offlineBoardIsRefusedWithoutACall() = runBlocking {
        var called = false
        PowerControl.caller = { _, _, _ -> called = true; "{}" }
        PowerControl.liveliness = { null }
        assertTrue(PowerControl.power(PowerAction.On, "devices/towerx-power").isFailure)
        assertEquals(false, called)
        assertTrue(PowerControl.state.value.lastReply.getValue("devices/towerx-power").contains("offline"))
    }
}
