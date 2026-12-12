package com.vaulthome.events

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncStatusTest {
    @get:Rule val tmp = TemporaryFolder()

    private val id = CapsStatus.ID_BASE

    private fun graph(doc: String): List<JsonObject> =
        Json.parseToJsonElement(doc).jsonObject["@graph"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun documentHasSyncStatusAndInventory() {
        val snap = AgentSyncSnapshot(
            startedMs = 1_765_537_200_000, lastSyncMs = 1_765_541_000_000, catchUp = CatchUpState.Running(5, 3),
            behindHub = 0, notes = 790, files = 1102,
        )
        val doc = CapsStatus.document("s24", snap, "vaulthome 0.1.0+ab3d30f", 1_765_541_100_000)
        val (sync, inv, entry) = graph(doc)
        assertEquals("AgentSyncStatus", sync.str("@type"))
        assertEquals(id + "s24-agent-sync", sync.str("@id"))
        assertEquals(id + "s24-agent", sync.str("snapshotOf"))
        assertEquals(id + "s24-vaulthome-installed", sync.str("syncProgram"))
        assertEquals("CatchUpRunning", sync.str("catchUpState"))
        assertEquals("3", sync.str("catchUpDone"))
        assertEquals("2025-12-12T12:05:00Z", sync.str("observedAt"))
        assertNull("unknown is omitted", sync["lastPublishAt"])
        assertNull("no queue in VaultHome", sync["pendingChangeCount"])
        assertEquals("1102", sync.str("fileCount"))
        assertEquals("SoftwareInventory", inv.str("@type"))
        assertEquals(listOf(id + "s24-vaulthome-installed"), (inv["installedSoftware"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(id + "release-vaulthome-ab3d30f", entry.str("release"))
        assertEquals("true", entry.str("running"))
        assertEquals(id + "vaulthome", entry.str("software"))
    }

    @Test fun errorCarriesReasonAndFixedDetail() {
        for (r in SyncErrorReason.entries) {
            val doc = CapsStatus.document("s24", AgentSyncSnapshot(0, catchUp = CatchUpState.Error(r)), "vaulthome 0.1.0+unknown", 0)
            val sync = graph(doc)[0]
            assertEquals("CatchUpError", sync.str("catchUpState"))
            assertEquals(r.wire, sync.str("catchUpErrorReason"))
            val msg = sync.str("catchUpErrorMessage")!!
            assertTrue(msg.length in 1..160 && msg.none { it in "/\\=@\n\r" })
            assertNull(sync["catchUpDone"])
            assertNull("no release for an unknown build", graph(doc)[2]["release"])
        }
        assertEquals(
            listOf("SyncErrorNoHubAnswered", "SyncErrorReplyUnreadable", "SyncErrorApplyFailed", "SyncErrorStateNotSaved", "SyncErrorOther"),
            SyncErrorReason.entries.map { it.wire },
        )
    }

    @Test fun releaseNeedsACleanSha() {
        assertEquals("release-vaulthome-ab3d30f", CapsStatus.release("vaulthome", "vaulthome 0.1.0+ab3d30f"))
        assertNull(CapsStatus.release("vaulthome", "vaulthome 0.1.0+ab3d30f-dirty"))
        assertNull(CapsStatus.release("vaulthome", "vaulthome 0.1.0+unknown"))
        assertTrue(CapsStatus.deviceOk("s24"))
        assertFalse(CapsStatus.deviceOk("S24 Ultra"))
    }

    @Test fun trackerNotesTheFirstReason() {
        val t = SyncStatusTracker(1)
        t.catchUpStarted()
        t.note(SyncErrorReason.STATE_NOT_SAVED)
        t.note(SyncErrorReason.APPLY_FAILED)
        t.failedNoted()
        assertEquals(CatchUpState.Error(SyncErrorReason.STATE_NOT_SAVED), t.snapshot().catchUp)
        t.catchUpStarted()
        t.failedNoted()
        assertEquals(CatchUpState.Error(SyncErrorReason.OTHER), t.snapshot().catchUp)
        t.finished(2, 99)
        assertEquals(CatchUpState.Idle, t.snapshot().catchUp)
        assertEquals(2L, t.snapshot().behindHub)
    }

    /** A link whose hub index comes from [index]; records the caps queryable. */
    private class FakeLink(val index: () -> IndexReply?) : EventLink {
        var caps: Pair<String, () -> String?>? = null
        override fun subscribe(onSample: (String, ByteArray) -> Unit) {}
        override fun publish(ev: NoteEvent) {}
        override fun fetchIndex(timeoutMs: Long) = index()
        override fun fetchNote(path: String, timeoutMs: Long): NoteEvent? = null
        override fun routerCount() = 1
        override fun peerCount() = 0
        override fun serveQueryable(keyExpr: String, answer: () -> String?): AutoCloseable? {
            caps = keyExpr to answer
            return AutoCloseable {}
        }
        override fun close() {}
    }

    private fun run(link: FakeLink, files: Map<String, String> = emptyMap()): SyncEngine {
        val dir = tmp.newFolder()
        for ((p, text) in files) File(dir, p).apply { parentFile.mkdirs(); writeText(text) }
        val e = SyncEngine(
            SyncCore(FileVaultTree(dir), "s24", AgentState("s24", dir.path)),
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = { link },
            options = EngineOptions(catchupIntervalMs = 60_000, rescanIntervalMs = 60_000, partialDir = File(tmp.root, "p"), hubWaitMs = 0),
            capsBuild = "vaulthome 0.1.0+ab3d30f",
        )
        e.start()
        return e
    }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(20)
        }
    }

    @Test fun engineMapsCatchUpOutcomes() {
        val none = run(FakeLink { null })
        waitFor { none.syncStatus.snapshot().catchUp == CatchUpState.Error(SyncErrorReason.NO_HUB_ANSWERED) }
        none.stop()
        val bad = run(FakeLink { throw ReplyUnreadableException("x") })
        waitFor { bad.syncStatus.snapshot().catchUp == CatchUpState.Error(SyncErrorReason.REPLY_UNREADABLE) }
        bad.stop()
        val link = FakeLink { IndexReply(1, "box", emptyList()) }
        val ok = run(link, mapOf("Notes/a.md" to "a\n", "Notes/pic.png" to "p"))
        waitFor { ok.syncStatus.snapshot().catchUp == CatchUpState.Idle && ok.syncStatus.snapshot().files == 2L }
        assertEquals(1L, ok.syncStatus.snapshot().notes)
        val (key, answer) = link.caps!!
        assertEquals("vault/caps/s24", key)
        val sync = graph(answer()!!)[0]
        assertEquals("CatchUpIdle", sync.str("catchUpState"))
        assertEquals("2", sync.str("fileCount"))
        ok.stop()
    }
}
