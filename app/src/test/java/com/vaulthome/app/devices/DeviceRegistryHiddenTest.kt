package com.vaulthome.app.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRegistryHiddenTest {
    @Test fun hiddenIsOptionalAndRoundTrips() {
        val r = DeviceRegistryJson.parse("""{"version":1,"devices":[{"id":"box","name":"Box","kind":"cloud","hidden":true},{"id":"nitro5","name":"Nitro 5","kind":"pc"}]}""").getOrThrow()
        assertTrue(r.byId("box")!!.hidden)
        assertFalse(r.byId("nitro5")!!.hidden)
        val again = DeviceRegistryJson.parse(DeviceRegistryJson.encode(r)).getOrThrow()
        assertEquals(r, again)
        assertFalse(DeviceRegistryJson.encodeOne(r.byId("nitro5")!!).contains("hidden"))
    }

    @Test fun bundledDefaultsUnchanged() {
        val b = DeviceRegistryJson.bundled()
        assertEquals(listOf("nitro5", "towerx", "towerx-power"), b.devices.map { it.id })
        assertTrue(b.devices.none { it.hidden })
        assertEquals(b, DeviceRegistryJson.parse(DeviceRegistryJson.encode(b)).getOrThrow())
    }
}
