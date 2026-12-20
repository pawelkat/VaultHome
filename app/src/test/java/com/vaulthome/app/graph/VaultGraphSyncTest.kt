package com.vaulthome.app.graph

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** In-memory fake: one "triple" per non-blank line; snapshot = manifest of hashes + `path\u0000text` lines. */
private class FakeGraph : VaultGraphBackend {
    override val label = "fake"
    val texts = linkedMapOf<String, String>()
    var resolves = 0
    var loads = 0
    override fun loadFile(path: String, ttl: String): Long {
        if (ttl.contains("BROKEN")) throw IllegalArgumentException("reason=Parser error in $path")
        loads++
        texts[path] = ttl
        return ttl.lines().count { it.isNotBlank() }.toLong()
    }
    override fun loadNote(path: String, markdown: String): Long = loadFile(path, markdown)
    override fun removeFile(path: String): Long { val t = texts.remove(path) ?: return 0; return t.lines().count { it.isNotBlank() }.toLong() }
    override fun loadedFiles() = texts.map { GraphFileInfo(it.key, it.value.lines().count { l -> l.isNotBlank() }.toLong()) }
    override fun totalTriples() = loadedFiles().sumOf { it.triples }
    override fun fileHash(path: String) = texts[path]?.let { sha256Hex(it) }
    override fun snapshot(): GraphSnapshotData {
        val manifest = texts.keys.sorted().joinToString("") { "$it\t${sha256Hex(texts[it]!!)}\n" }
        val nq = texts.entries.joinToString("") { "${it.key}\u0000${it.value.replace("\n", "\\n")}\n" }
        return GraphSnapshotData(manifest, nq)
    }
    override fun restore(snap: GraphSnapshotData) {
        texts.clear()
        snap.nquads.lines().filter { it.isNotEmpty() }.forEach {
            val i = it.indexOf('\u0000')
            require(i > 0) { "bad nquads" }
            texts[it.substring(0, i)] = it.substring(i + 1).replace("\\n", "\n")
        }
    }
    override fun resolveLinks(): GraphResolveInfo {
        resolves++
        val links = texts.values.sumOf { t -> Regex("\\[\\[").findAll(t).count() }
        return GraphResolveInfo(links.toLong(), links.toLong(), 0, linkMismatches())
    }
    override fun query(sparql: String): List<List<String>> = emptyList()
    override fun linkMismatches() = texts.filter { it.value.contains("MISMATCH") }.map { GraphLinkMismatch(it.key, "host", "link-id-mismatch", "x") }
}

class VaultGraphSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private val vault = linkedMapOf<String, Pair<String, Long>>() // path -> text, mtime
    private var reads = 0
    private val backends = mutableListOf<FakeGraph>()

    private fun scan() = vault.map { (p, v) ->
        GraphSource(p, VaultGraphSync.kindOf(p) ?: GraphFileKind.NOTE, v.second) { reads++; v.first }
    }

    private fun sync(file: File = File(tmp.root, "vault-graph/vault-graph.snapshot")) =
        VaultGraphSync({ scan() }, { FakeGraph().also { backends += it } }, file)

    private fun seed() {
        vault["Ontology/core.ttl"] = "@prefix a: <urn:a:> .\na:b a:c a:d ." to 10L
        vault["Inventory/TowerX.md"] = "---\niri: https://x/id/towerx\n---\n[[Nitro5]]" to 11L
        vault["Notes/Copy.md"] = "MISMATCH [[TowerX]]" to 12L
        vault[".obsidian/hidden.md"] = "hidden" to 1L
    }

    @Test fun firstSyncLoadsTtlAndNotesThenSnapshotRestoresInANewProcess() {
        seed()
        val s = sync()
        val r = s.sync()
        assertEquals(GraphStart.NO_SNAPSHOT, r.start)
        assertEquals(1, r.ttlCount)
        assertEquals(2, r.noteCount)
        assertEquals(3, r.loaded)
        assertTrue(r.savedSnapshot)
        assertEquals(1, r.mismatches.size)
        assertTrue(File(tmp.root, "vault-graph/vault-graph.snapshot").isFile)
        assertFalse(r.files.any { it.path.startsWith(".") })

        // New process: fresh sync object and backend, same snapshot file.
        reads = 0
        val r2 = sync().sync()
        assertEquals(GraphStart.SNAPSHOT, r2.start)
        assertEquals(0, r2.loaded)
        assertEquals(3, r2.unchanged)
        assertEquals(0, reads) // mtime sidecar skipped every read
        assertEquals(r.totalTriples, r2.totalTriples)
        assertFalse(r2.savedSnapshot)
    }

    @Test fun changedAndDeletedFilesAreUpdated() {
        seed()
        sync().sync()
        vault["Inventory/TowerX.md"] = "---\niri: https://x/id/towerx\n---\nchanged [[Nitro5]] [[S24]]" to 20L
        vault.remove("Notes/Copy.md")
        vault["Notes/New.md"] = "new" to 21L
        val s = sync()
        val r = s.sync()
        assertEquals(GraphStart.SNAPSHOT, r.start)
        assertEquals(2, r.loaded) // changed + new
        assertEquals(listOf("Notes/Copy.md"), r.removed)
        assertTrue(r.savedSnapshot)
        assertEquals(0, r.mismatches.size)
        assertEquals(setOf("Ontology/core.ttl", "Inventory/TowerX.md", "Notes/New.md"), backends.last().texts.keys)
    }

    @Test fun sameMtimeButSameContentIsNotReloaded() {
        seed()
        sync().sync()
        vault["Notes/Copy.md"] = "MISMATCH [[TowerX]]" to 99L // touched, content identical
        val r = sync().sync()
        assertEquals(0, r.loaded)
        assertEquals(3, r.unchanged)
    }

    @Test fun corruptSnapshotFallsBackToAFullRebuild() {
        seed()
        sync().sync()
        val snap = File(tmp.root, "vault-graph/vault-graph.snapshot")
        snap.writeText("VG1\n999\ntruncated")
        val r = sync().sync()
        assertEquals(GraphStart.BAD_SNAPSHOT, r.start)
        assertEquals(3, r.loaded)
        assertEquals(1, r.ttlCount)
        assertTrue(r.snapshotNote != null)
        assertTrue(snap.readText().startsWith("VG1\n"))
        assertEquals(GraphStart.SNAPSHOT, sync().sync().start)
    }

    @Test fun rebuildDropsTheSnapshotAndLoadsEverything() {
        seed()
        val s = sync()
        s.sync()
        val r = s.rebuild()
        assertEquals(GraphStart.REBUILD, r.start)
        assertEquals(3, r.loaded)
        assertEquals(GraphStart.MEMORY, s.sync().start)
    }

    @Test fun parseErrorIsReportedAndTheOldGraphStays() {
        seed()
        sync().sync()
        vault["Ontology/core.ttl"] = "BROKEN" to 30L
        val r = sync().sync()
        val row = r.files.first { it.path == "Ontology/core.ttl" }
        assertEquals("Parser error in Ontology/core.ttl", row.error)
        assertEquals(2L, row.triples)
        assertEquals(1, r.failed.size)
    }

    @Test fun codecRoundTripsAndMatchesTheVaultGraphFormat() {
        val snap = GraphSnapshotData("Notes/ą.md\tabc\n", "<urn:a> <urn:b> <urn:c> <urn:g> .\n")
        val bytes = GraphSnapshotCodec.encode(snap)
        assertTrue(String(bytes, Charsets.UTF_8).startsWith("VG1\n16\n")) // "Notes/ą.md" is 11 bytes + tab + 3? check below
        assertEquals(snap, GraphSnapshotCodec.decode(bytes))
    }

    @Test fun kindFilterMatchesVaultGraph() {
        assertEquals(GraphFileKind.TTL, VaultGraphSync.kindOf("Ontology/instances/x.ttl"))
        assertEquals(GraphFileKind.TTL, VaultGraphSync.kindOf("Ontology/instances/shared/security.ttl"))
        assertEquals(GraphFileKind.TTL, VaultGraphSync.kindOf("Ontology/instances/zones/pawel/private.ttl"))
        assertEquals(GraphFileKind.NOTE, VaultGraphSync.kindOf("Notes/a.markdown"))
        assertNull(VaultGraphSync.kindOf(".trash/a.md"))
        assertNull(VaultGraphSync.kindOf("Ontology/instances/zones/pawel/.hidden.ttl"))
        assertNull(VaultGraphSync.kindOf("a.png"))
    }

    @Test fun partitionedInstancesAndOfflineNarrowingPruneSnapshotAndMtimeSidecar() {
        vault["Ontology/instances/flat.ttl"] = "flat-triple\n" to 10L
        vault["Ontology/instances/shared/core.ttl"] = "shared-triple\n" to 10L
        vault["Ontology/instances/zones/pawel/private.ttl"] = "pawel-secret-triple\n" to 10L
        vault["Notes/Public.md"] = "public body\n" to 10L
        vault["Notes/Secret.md"] = "pawel secret note\n" to 10L

        val first = sync().sync()
        assertEquals(3, first.ttlCount)
        assertEquals(2, first.noteCount)
        assertTrue(first.savedSnapshot)

        // Simulate offline narrowing: VaultHome is closed, vault-events prunes Secret.md
        // and zones/pawel/private.ttl locally, then a fresh VaultGraphSync restores the
        // persisted snapshot and reconciles against the vault.
        vault.remove("Notes/Secret.md")
        vault.remove("Ontology/instances/zones/pawel/private.ttl")

        val restarted = sync().sync()
        assertEquals(GraphStart.SNAPSHOT, restarted.start)
        assertEquals(listOf("Notes/Secret.md", "Ontology/instances/zones/pawel/private.ttl"), restarted.removed)
        assertEquals(2, restarted.ttlCount)
        assertEquals(1, restarted.noteCount)
        assertTrue(restarted.savedSnapshot)

        // Persisted snapshot on disk and .mtimes sidecar must contain zero stale traces.
        val snapText = File(tmp.root, "vault-graph/vault-graph.snapshot").readText()
        assertFalse(snapText.contains("pawel-secret-triple"))
        assertFalse(snapText.contains("pawel secret note"))
        assertFalse(snapText.contains("Notes/Secret.md"))
        assertFalse(snapText.contains("Ontology/instances/zones/pawel/private.ttl"))

        val mtimes = GraphMtimeIndex.read(File(tmp.root, "vault-graph/vault-graph.snapshot.mtimes"))
        assertFalse("Notes/Secret.md" in mtimes)
        assertFalse("Ontology/instances/zones/pawel/private.ttl" in mtimes)
        assertTrue("Ontology/instances/shared/core.ttl" in mtimes)

        // A second restart from the rewritten snapshot stays completely clean.
        val third = sync().sync()
        assertEquals(GraphStart.SNAPSHOT, third.start)
        assertTrue(third.removed.isEmpty())
        assertEquals(2, third.ttlCount)
        assertEquals(1, third.noteCount)
    }
}
