package com.vaulthome.app.ask

import com.vaulthome.app.caps.CapsFixtures
import com.vaulthome.events.QueryReply
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Live caps of latitude (VaultSearch #31, 8887580) captured with caps-get on the box hub, 2026-12-12.
 * No provider node: AgentSyncStatus, SoftwareInventory, InstalledSoftware, ZenohSession.
 */
class CapsNoProviderDocTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("caps/$name")!!.readText()
    private val lat by lazy { res("latitude-live-sync-20261212.json") }
    private val s24 by lazy { res("s24-vaulthome-sync.json") }
    private val hub by lazy { res("caps-v2-sync-status-hub-box.json") }

    @Before fun setUp() = ProviderMonitor.resetForTests()
    @After fun tearDown() = ProviderMonitor.resetForTests()

    @Test fun liveLatitudeDocIsValidV2ButHasNoProvider() {
        assertTrue(ProviderManifest.parse(lat).getOrThrow().isEmpty())
        assertNull(ProviderManifest.forDevice(lat, "latitude"))
        assertEquals(setOf("latitude"), CapsDocument.devices(lat))
        assertTrue(ProviderMonitor.isFor(lat, "latitude"))
    }

    @Test fun ontologyParserRendersTheLiveLatitudeDoc() {
        val doc = CapsFixtures.parser().parse(lat)!!
        val all = CapsFixtures.let { com.vaulthome.app.caps.CapsRules.flatten(doc.nodes) }
        assertTrue(all.any { it.hasType("AgentSyncStatus") })
        assertEquals(listOf("1126 files"), all.first { it.hasType("AgentSyncStatus") }.fields.first { it.key == "fileCount" }.values.map { it.text })
        assertTrue(all.any { it.hasType("SoftwareInventory") })
        assertTrue(all.any { it.hasType("InstalledSoftware") })
    }

    @Test fun liveReplyWithoutProvidersBecomesTheDevicesEvidence() {
        ProviderMonitor.selfDevice = "s24"
        ProviderMonitor.querier = { sel, _, _ -> if (sel == "vault/caps/latitude") listOf(QueryReply("vault/caps/latitude", lat)) else emptyList() }
        ProviderMonitor.refresh("latitude")
        val ev = ProviderMonitor.state.value.evidence["latitude"]
        assertNotNull(ev)
        assertEquals(lat, ev!!.rawJson)
        assertEquals(CapsSource.Zenoh, ev.source)
        assertFalse(ev.stale)
        assertNull(ProviderMonitor.state.value.manifests["latitude"])
        assertEquals(ev, ProviderMonitor.evidenceFor("latitude"))
    }

    @Test fun liveReplyReplacesACachedOlderCopy() {
        val store = MemoryCapsStore()
        store.put(CapsRecord("latitude", res("latitude-live-20261212.json"), CapsSource.Zenoh, 1_000L))
        ProviderMonitor.bind(store)
        assertTrue(ProviderMonitor.state.value.evidence["latitude"]!!.stale)
        ProviderMonitor.querier = { sel, _, _ -> if (sel == "vault/caps/latitude") listOf(QueryReply("vault/caps/latitude", lat)) else emptyList() }
        ProviderMonitor.refresh("latitude", now = 5_000L)
        val ev = ProviderMonitor.state.value.evidence["latitude"]!!
        assertEquals(lat, ev.rawJson)
        assertFalse(ev.stale)
        assertEquals(5_000L, ev.atMs)
        assertEquals(lat, store.get("latitude")!!.json)
    }

    @Test fun withoutALiveReplyTheCacheIsShownAsCached() {
        val store = MemoryCapsStore()
        store.put(CapsRecord("latitude", lat, CapsSource.Zenoh, 1_000L))
        ProviderMonitor.bind(store)
        ProviderMonitor.querier = { _, _, _ -> emptyList() }
        ProviderMonitor.refresh("latitude", now = 9_000L)
        val ev = ProviderMonitor.state.value.evidence["latitude"]!!
        assertEquals(lat, ev.rawJson)
        assertTrue(ev.stale)
        assertTrue(CapsJson.sourceLabel(ev).startsWith("cached Zenoh"))
        assertTrue(CapsAge.line(ev.source, ev.atMs, ev.stale, 9_000L).contains("cached Zenoh (stale"))
    }

    @Test fun ownPhoneDocumentIsReadInProcess() {
        ProviderMonitor.selfDevice = "s24"
        ProviderMonitor.selfCaps = { s24 }
        var queried = false
        ProviderMonitor.querier = { _, _, _ -> queried = true; emptyList() }
        ProviderMonitor.refresh("s24")
        val ev = ProviderMonitor.state.value.evidence["s24"]!!
        assertEquals(s24, ev.rawJson)
        assertEquals(CapsSource.Local, ev.source)
        assertFalse(queried)
    }

    @Test fun hubStatusIsKeptUnderItsOwnKey() {
        ProviderMonitor.querier = { sel, _, _ -> if (sel == "vault/caps/box-hub") listOf(QueryReply("vault/caps/box-hub", hub)) else emptyList() }
        ProviderMonitor.refresh("box")
        assertEquals(hub, ProviderMonitor.state.value.evidence["box-hub"]?.rawJson)
        ProviderMonitor.refresh("box-hub")
        assertEquals(hub, ProviderMonitor.state.value.evidence["box-hub"]?.rawJson)
    }
}
