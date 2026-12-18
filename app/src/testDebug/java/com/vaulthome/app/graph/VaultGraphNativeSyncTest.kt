package com.vaulthome.app.graph

import com.pawelkat.vaultgraph.VaultGraph
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Adapts a host vault-graph instance to [VaultGraphBackend], like the debug OxigraphBackend does on the phone. */
private class HostBackend(val g: VaultGraph) : VaultGraphBackend {
    override val label = "host"
    override fun loadFile(path: String, ttl: String) = g.loadFile(path, ttl).triples.toLong()
    override fun loadNote(path: String, markdown: String) = g.loadNote(path, markdown).triples.toLong()
    override fun removeFile(path: String) = g.removeFile(path).toLong()
    override fun loadedFiles() = g.loadedFiles().map { GraphFileInfo(it.path, it.triples.toLong()) }
    override fun totalTriples() = g.tripleCount().toLong()
    override fun fileHash(path: String) = g.fileHash(path)
    override fun snapshot() = g.snapshot().let { GraphSnapshotData(it.manifest, it.nquads) }
    override fun restore(snap: GraphSnapshotData) = g.restore(com.pawelkat.vaultgraph.GraphSnapshot(snap.manifest, snap.nquads))
    override fun resolveLinks() = g.resolveLinks().let { r ->
        GraphResolveInfo(r.triples.toLong(), r.resolvedLinks.toLong(), r.unresolvedLinks.toLong(),
            r.mismatches.map { GraphLinkMismatch(it.path, it.key, it.kind, it.detail) })
    }
    override fun query(sparql: String) = g.query(sparql).rows
    override fun linkMismatches() = g.linkMismatches().map { GraphLinkMismatch(it.path, it.key, it.kind, it.detail) }
}

/**
 * VaultGraphSync on the real vault-graph (host build, tools/build-vault-graph-host.sh): notes + ttl, Step 1a
 * resolution and mismatches, snapshot round trip through the Kotlin VG1 codec. Skipped without the host library.
 */
class VaultGraphNativeSyncTest {
    @get:Rule val tmp = TemporaryFolder()
    private var available = false

    @Before fun check() {
        val dir = System.getProperty("vaultgraph.hostLibDir") ?: return
        if (!File(dir, "libvault_graph.so").isFile) return
        System.setProperty("jna.library.path", dir)
        available = runCatching { VaultGraph.newInMemory() }.isSuccess
    }

    private val files = linkedMapOf(
        "Ontology/instances/devices.ttl" to """
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
            @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
            vid:towerx a vault:Device ; vault:vaultNote "Inventory/TowerX.md" .
            vid:nitro5 a vault:Device ; vault:vaultNote "Inventory/nitro5.md" .
        """.trimIndent(),
        "Inventory/TowerX.md" to "---\niri: https://pawelkat.github.io/vault-ontology/id/towerx\n---\n# TowerX\nSee [[nitro5]].\n",
        "Inventory/nitro5.md" to "# nitro5\n",
        "Notes/Copy.md" to "---\nhost: \"[[nitro5]]\"\nhost_id: vid:towerx\n---\nBody.\n",
    )
    private val mtimes = HashMap<String, Long>()

    private fun scan() = files.map { (p, _) ->
        GraphSource(p, VaultGraphSync.kindOf(p)!!, mtimes[p] ?: 1L) { files[p] }
    }

    private fun sync() = VaultGraphSync({ scan() }, { HostBackend(VaultGraph.newInMemory()) }, File(tmp.root, "g/vault-graph.snapshot"))

    @Test fun notesTtlResolutionMismatchesAndSnapshotRestore() {
        assumeTrue("host libvault_graph.so not built", available)
        val r = sync().sync()
        assertEquals(GraphStart.NO_SNAPSHOT, r.start)
        assertEquals(1, r.ttlCount)
        assertEquals(3, r.noteCount)
        assertTrue("resolved links > 0: ${r.resolvedLinks}", r.resolvedLinks > 0)
        assertTrue("mismatch reported: ${r.mismatches}", r.mismatches.any { it.path == "Notes/Copy.md" && it.kind == "link-id-mismatch" })

        val r2 = sync().sync()
        assertEquals(GraphStart.SNAPSHOT, r2.start)
        assertEquals(0, r2.loaded)
        assertEquals(4, r2.unchanged)
        assertEquals(r.totalTriples, r2.totalTriples)
        assertEquals(r.resolvedLinks, r2.resolvedLinks)
        assertEquals(r.mismatches, r2.mismatches)

        files.remove("Notes/Copy.md")
        files["Inventory/nitro5.md"] = "# nitro5\nNow links [[TowerX]].\n"
        mtimes["Inventory/nitro5.md"] = 5L
        val r3 = sync().sync()
        assertEquals(GraphStart.SNAPSHOT, r3.start)
        assertEquals(1, r3.loaded)
        assertEquals(listOf("Notes/Copy.md"), r3.removed)
        assertTrue(r3.mismatches.none { it.path == "Notes/Copy.md" })
    }

    @Test fun snapshotWrittenByKotlinIsReadableAndCorruptOneRebuilds() {
        assumeTrue("host libvault_graph.so not built", available)
        sync().sync()
        val snap = File(tmp.root, "g/vault-graph.snapshot")
        val decoded = GraphSnapshotCodec.decode(snap.readBytes())
        assertTrue(decoded.manifest.contains("Inventory/TowerX.md\t"))
        snap.writeBytes(snap.readBytes().copyOf(20))
        val r = sync().sync()
        assertEquals(GraphStart.BAD_SNAPSHOT, r.start)
        assertEquals(4, r.loaded)
    }
}
