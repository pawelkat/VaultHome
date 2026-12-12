package com.vaulthome.app.caps

import com.vaulthome.app.caps.CapsFixtures.field
import com.vaulthome.events.AgentSyncSnapshot
import com.vaulthome.events.CapsStatus
import com.vaulthome.events.CatchUpState
import com.vaulthome.events.SyncErrorReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled vault-ontology 9624f2a (PR #20) labels the sync status and software inventory nodes. */
class CapsSyncStatusTest {
    /** Top-level nodes and the ones nested under them (an inventory holds its entries as children). */
    private fun all(doc: CapsDoc): List<CapsNode> {
        fun walk(n: CapsNode): List<CapsNode> = listOf(n) + n.children.flatMap { walk(it.node) }
        return doc.nodes.flatMap(::walk)
    }

    private fun node(doc: CapsDoc, type: String) = all(doc).first { it.hasType(type) }

    @Test fun vaultHomeDocumentRendersWithOntologyCaptions() {
        val raw = CapsStatus.document(
            "s24",
            AgentSyncSnapshot(startedMs = 1_765_537_200_000, catchUp = CatchUpState.Running(120, 340), notes = 790, files = 1102),
            "vaulthome 0.1.0+ab3d30f",
            1_765_541_100_000,
        )
        val doc = CapsFixtures.parser().parse(raw)!!
        val sync = node(doc, "AgentSyncStatus")
        assertEquals("Catch-up", sync.field("catchUpState").label)
        assertEquals("Catching up", sync.field("catchUpState").values.single().text)
        assertEquals("1102 files", sync.field("fileCount").values.single().text)
        val p = sync.progress.single()
        assertEquals(120.0, p.done, 0.0)
        assertEquals(340.0, p.total, 0.0)
        val entry = node(doc, "InstalledSoftware")
        assertEquals("VaultHome ab3d30f", entry.field("release").values.single().text)
        assertTrue(node(doc, "SoftwareInventory").field("installedSoftware").values.isNotEmpty())
    }

    @Test fun errorReasonUsesItsCaption() {
        val raw = CapsStatus.document("s24", AgentSyncSnapshot(0, catchUp = CatchUpState.Error(SyncErrorReason.NO_HUB_ANSWERED)), "vaulthome 0.1.0", 0)
        val sync = node(CapsFixtures.parser().parse(raw)!!, "AgentSyncStatus")
        assertEquals("No hub answered", sync.field("catchUpErrorReason").values.single().text)
    }

    @Test fun ontologyExamplesForTheHubAndTowerX() {
        val hub = node(CapsFixtures.doc("caps-v2-sync-status-hub-box.json"), "HubSyncStatus")
        assertEquals("1327", hub.values("storedCount").single())
        val towerx = CapsFixtures.doc("caps-v2-software-towerx.json")
        val searchd = all(towerx).first { it.id?.endsWith("towerx-vault-searchd-installed") == true }
        assertEquals("vault-searchd f10d3a4", searchd.field("release").values.single().text)
    }
}
