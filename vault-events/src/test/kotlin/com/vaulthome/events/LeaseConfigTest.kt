package com.vaulthome.events

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LeaseConfigTest {
    private fun fixture() = Json.parseToJsonElement(
        javaClass.classLoader!!.getResource("lease-cases.json")!!.readText(),
    ).jsonArray

    @Test
    fun defaultsGiveFifteenSecondKeepalive() {
        val c = LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:7447"))
        assertEquals(LeaseConfig(60_000, 4), c.lease)
        assertEquals(15_000L, c.lease.keepaliveIntervalMs)
        assertEquals("60000", c.inserts().toMap()["transport/link/tx/lease"])
        assertEquals("4", c.inserts().toMap()["transport/link/tx/keep_alive"])
        assertEquals(LeaseConfig(), LeaseConfig.fromEndpoints(null, "s24"))
    }

    /** Same cases as VaultSearch crates/vault-common/tests/lease-cases.json. */
    @Test
    fun sharedParityCases() {
        for (el in fixture()) {
            val case = el.jsonObject
            val name = case["name"]!!.jsonPrimitive.content
            val device = case["device"]!!.jsonPrimitive.content
            val file = case["file"]!!.jsonObject
            val shared = SharedEndpoints.parse(file.toString().toByteArray())!!
            if (case["error"]?.jsonPrimitive?.booleanOrNull == true) {
                try {
                    shared.lease(device)
                    fail("$name: expected an error")
                } catch (e: IllegalArgumentException) {
                    assertTrue(name, e.message.orEmpty().contains("endpoints.json"))
                }
            } else {
                val got = shared.lease(device)
                assertEquals(name, case["leaseMs"]!!.jsonPrimitive.long, got.leaseMs)
                assertEquals(name, case["keepAlive"]!!.jsonPrimitive.int, got.keepAlive)
                for (mode in LinkMode.entries) {
                    val c = io.zenoh.Config.default()
                    for ((k, v) in LinkConfig(mode, emptyList(), lease = got).inserts()) {
                        c.insertJson5(k, v).getOrThrow()
                    }
                }
            }
        }
    }

    @Test
    fun directInvalidValuesAreRejected() {
        for ((lease, keep) in listOf(999L to 4, 60_000L to 0)) {
            try {
                LeaseConfig(lease, keep)
                fail("expected rejection: $lease / $keep")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun rewritingOwnEntryPreservesManualTuning() {
        val self = DeviceEntry("s24", "VaultHome", LinkMode.CLIENT)
        for (tuning in listOf("\"leaseMs\":120000,\"keepAlive\":6", "\"leaseMs\":5,\"keepAlive\":null")) {
            val existing = """{"schemaVersion":1,"devices":{"s24":{"app":"VaultHome","mode":"client","listen":[],$tuning}}}"""
            val first = SharedEndpoints.mergeSelf(existing.toByteArray(), self, 1_000L)!!
            val expected = Json.parseToJsonElement(existing).jsonObject["devices"]!!.jsonObject["s24"]!!.jsonObject
            val actual = Json.parseToJsonElement(String(first)).jsonObject["devices"]!!.jsonObject["s24"]!!.jsonObject
            for (f in LeaseConfig.FIELDS) assertEquals(expected[f], actual[f])
            // Unchanged tuning must not cause a rewrite on every connection.
            assertNull(SharedEndpoints.mergeSelf(first, self, 2_000L))
            val refreshed = SharedEndpoints.mergeSelf(first, self, 1_000L + SharedEndpoints.LAST_SEEN_REFRESH_MS)!!
            val again = Json.parseToJsonElement(String(refreshed)).jsonObject["devices"]!!.jsonObject["s24"]!!.jsonObject
            for (f in LeaseConfig.FIELDS) assertEquals(expected[f], again[f])
        }
    }
}
