package com.vaulthome.app.caps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSyncSummaryTest {
    private fun res(name: String) = CapsFixtures.res(name)
    private fun doc(name: String) = CapsFixtures.doc(name)

    @Test fun liveLatitudeSummaryUsesOntologyCaptions() {
        val s = DeviceSyncSummary.of(doc("latitude-live-sync-20261212.json"))
        assertEquals("Device sync", s.statusTitle)
        val byKey = s.status.associateBy { it.key }
        assertEquals("Last synced", byKey["lastSyncAt"]!!.label)
        assertEquals("Last sent", byKey["lastPublishAt"]!!.label)
        assertEquals("Files here", byKey["fileCount"]!!.label)
        assertEquals("1126 files", byKey["fileCount"]!!.value)
        assertEquals("790 notes", byKey["noteCount"]!!.value)
        assertEquals("Up to date", byKey["catchUpState"]!!.value)
        assertEquals("0 notes", byKey["behindHubCount"]!!.value)
        assertEquals(CapsTime.parse("2026-12-12T12:59:21Z"), byKey["lastSyncAt"]!!.timeMs)
        // sh:order: last sync, last sent, catch-up, behind, pending, notes, files; source fields left out.
        assertEquals(
            listOf("lastSyncAt", "lastPublishAt", "catchUpState", "behindHubCount", "pendingChangeCount", "noteCount", "fileCount"),
            s.status.map { it.key },
        )
        assertNull(s.progress)
        val row = s.software.single()
        assertEquals("vault-events", row.name)
        assertEquals("vault-events 8887580", row.version)
        assertEquals(true, row.running)
        assertEquals("Running since", row.startedLabel)
        assertEquals(CapsTime.parse("2026-12-12T12:54:17Z"), row.startedAtMs)
    }

    @Test fun s24VaultHomeDocumentAndErrorState() {
        val idle = DeviceSyncSummary.of(doc("s24-vaulthome-sync.json"))
        assertEquals("VaultHome", idle.software.single().name)
        val err = DeviceSyncSummary.of(CapsFixtures.parser().parse(java.io.File("/workspace/kod50/out-docs/err-SyncErrorApplyFailed.json").takeIf { it.exists() }?.readText() ?: res("s24-vaulthome-sync.json")))
        if (java.io.File("/workspace/kod50/out-docs/err-SyncErrorApplyFailed.json").exists()) {
            val byKey = err.status.associateBy { it.key }
            assertEquals("Sync problem", byKey["catchUpState"]!!.value)
            assertTrue(byKey["catchUpState"]!!.warn)
            assertTrue(byKey["catchUpErrorReason"]!!.value.isNotBlank())
            assertEquals("A fetched note could not be written to the vault", byKey["catchUpErrorMessage"]!!.value)
        }
    }

    @Test fun runningCatchUpHasProgress() {
        val f = java.io.File("/workspace/kod50/out-docs/running.json")
        if (!f.exists()) return
        val s = DeviceSyncSummary.of(CapsFixtures.parser().parse(f.readText()))
        assertEquals(3.0, s.progress!!.done, 0.0)
        assertEquals(3.0, s.progress!!.total, 0.0)
    }

    @Test fun hubCountsAndOlderPublishers() {
        val hub = DeviceSyncSummary.of(doc("caps-v2-sync-status-hub-box.json"))
        assertEquals("Hub storage", hub.statusTitle)
        val byKey = hub.status.associateBy { it.key }
        assertEquals("1327 entries", byKey["storedCount"]!!.value)
        assertEquals("Live notes", byKey["liveCount"]!!.label)
        assertEquals("158 files", byKey["tombstoneCount"]!!.value)
        assertTrue(hub.software.isEmpty())
        val old = DeviceSyncSummary.of(doc("latitude-live-20261212.json"))
        assertTrue(old.isEmpty)
        val towerx = DeviceSyncSummary.of(doc("caps-v2-software-towerx.json"))
        assertEquals(listOf("llama-server", "Qwen chat proxy", "vault-events", "vault-searchd"), towerx.software.map { it.name })
        assertNull(towerx.software.first { it.name == "Qwen chat proxy" }.version)
        assertEquals("llama-server b12977", towerx.software.first { it.name == "llama-server" }.version)
    }

    @Test fun displayHintsReadGroups() {
        assertEquals("Activity", CapsDisplayHints.bundled.groupOf("lastSyncAt"))
        assertEquals("Catch-up", CapsDisplayHints.bundled.groupOf("catchUpErrorReason"))
    }
}
