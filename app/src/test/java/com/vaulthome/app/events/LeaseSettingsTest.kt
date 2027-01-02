package com.vaulthome.app.events

import com.vaulthome.events.LeaseConfig
import com.vaulthome.events.SharedEndpoints
import org.junit.Assert.*
import org.junit.Test

class LeaseSettingsTest {
    private fun shared(s: String) = SharedEndpoints.parse(s.toByteArray())!!

    @Test
    fun usesOwnDeviceSettingsUnlessSharedListIsOff() {
        val c = shared("""{"devices":{"s24":{"mode":"client","leaseMs":120000,"keepAlive":6},"other":{"leaseMs":30000}}}""")
        val s = EventSyncSettings()
        assertEquals(LeaseConfig(120_000, 6), s.linkConfig(c).lease)
        assertEquals(LeaseConfig(), s.copy(useSharedEndpoints = false).linkConfig(c).lease)
        assertEquals(LeaseConfig(), s.linkConfig(null).lease)
    }

    @Test
    fun invalidSettingsUseDefaultsAndWarnWithoutDroppingEndpoints() {
        val c = shared("""{"routers":[{"id":"extra","endpoint":"tcp/extra:7447"}],"devices":{"s24":{"keepAlive":0}}}""")
        val link = EventSyncSettings().linkConfig(c)
        assertTrue(link.connect.contains("tcp/extra:7447"))
        assertTrue(link.leaseWarning.orEmpty().contains("devices.s24.keepAlive"))
        assertEquals(LeaseConfig(), link.lease)
        assertEquals("60000", link.inserts().toMap()["transport/link/tx/lease"])
        assertEquals("4", link.inserts().toMap()["transport/link/tx/keep_alive"])
    }
}
