package com.vaulthome.app.graph

import com.pawelkat.vaultgraph.VaultGraph
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class TripleInspectorTest {
    @Test fun encodingKeepsTheUnreservedAndPathCharacters() {
        assertEquals("Inventory/Computer/TowerX.md", TripleInspector.encodePath("Inventory/Computer/TowerX.md"))
        assertEquals("a-b_c.d~e:f", TripleInspector.encodePath("a-b_c.d~e:f"))
    }

    @Test fun encodingPercentEncodesSpacesUmlautsAndSpecials() {
        assertEquals("Notes/My%20Note.md", TripleInspector.encodePath("Notes/My Note.md"))
        assertEquals("Notes/Za%C5%BC%C3%B3%C5%82%C4%87.md", TripleInspector.encodePath("Notes/Zażółć.md"))
        assertEquals("Notes/a%23b%3Fc%25d%5Be%5D.md", TripleInspector.encodePath("Notes/a#b?c%d[e].md"))
        assertEquals("Notes/%22q%22%20%3Cx%3E.md", TripleInspector.encodePath("Notes/\"q\" <x>.md"))
        assertEquals("urn:vault:file:Daily/2026-12-18.md", TripleInspector.fileGraphIri("Daily/2026-12-18.md"))
    }

    @Test fun sparqlTargetsTheFileGraph() {
        assertEquals(
            "SELECT ?s ?p ?o WHERE { GRAPH <urn:vault:file:Notes/My%20Note%20%231.md> { ?s ?p ?o } } ORDER BY ?s ?p ?o",
            TripleInspector.sparql("Notes/My Note #1.md"),
        )
    }

    @Test fun copyLinesAreNTriplesLike() {
        val text = TripleInspector.lines(
            listOf(
                GraphTriple("urn:vault:note:a", "urn:vault:linksTo", "urn:vault:note:b"),
                GraphTriple("urn:vault:note:a", "https://pawelkat.github.io/vault-ontology/ns#title", "Quote \" and \\ slash"),
                GraphTriple("_:b0", "urn:p", "_:b1"),
            ),
        )
        assertEquals(
            "<urn:vault:note:a> <urn:vault:linksTo> <urn:vault:note:b> .\n" +
                "<urn:vault:note:a> <https://pawelkat.github.io/vault-ontology/ns#title> \"Quote \\\" and \\\\ slash\" .\n" +
                "_:b0 <urn:p> _:b1 .",
            text,
        )
    }

    @Test fun missingBackendIsReported() {
        val r = TripleInspector.inspect(null, "Notes/a.md")
        assertEquals("The graph is not loaded yet.", r.error)
        assertTrue(r.triples.isEmpty())
    }
}

/** On the real vault-graph host library: inspector triples match loadNote / loadFile counts, also for encoded paths. */
class TripleInspectorNativeTest {
    private var available = false

    @Before fun check() {
        val dir = System.getProperty("vaultgraph.hostLibDir") ?: return
        if (!File(dir, "libvault_graph.so").isFile) return
        System.setProperty("jna.library.path", dir)
        available = runCatching { VaultGraph.newInMemory() }.isSuccess
    }

    private class Host(val g: VaultGraph) : VaultGraphBackend {
        override val label = "host"
        override fun loadFile(path: String, ttl: String) = g.loadFile(path, ttl).triples.toLong()
        override fun loadNote(path: String, markdown: String) = g.loadNote(path, markdown).triples.toLong()
        override fun removeFile(path: String) = g.removeFile(path).toLong()
        override fun loadedFiles() = g.loadedFiles().map { GraphFileInfo(it.path, it.triples.toLong()) }
        override fun totalTriples() = g.tripleCount().toLong()
        override fun fileHash(path: String) = g.fileHash(path)
        override fun snapshot() = g.snapshot().let { GraphSnapshotData(it.manifest, it.nquads) }
        override fun restore(snap: GraphSnapshotData) = g.restore(com.pawelkat.vaultgraph.GraphSnapshot(snap.manifest, snap.nquads))
        override fun resolveLinks() = GraphResolveInfo(0, 0, 0, emptyList())
        override fun linkMismatches() = emptyList<GraphLinkMismatch>()
        override fun query(sparql: String) = g.query(sparql).rows
    }

    @Test fun inspectorReturnsExactlyTheFilesTriples() {
        assumeTrue("host libvault_graph.so not built", available)
        val b = Host(VaultGraph.newInMemory())
        val counts = mapOf(
            "Inventory/TowerX.md" to b.loadNote("Inventory/TowerX.md", "---\ntype: Device\niri: https://pawelkat.github.io/vault-ontology/id/towerx\ntags: [zorg, server]\n---\n# TowerX\nSee [[nitro5]] and [[S24 Ultra]]. #hub\n"),
            "Notes/My Note #1.md" to b.loadNote("Notes/My Note #1.md", "---\ntitle: \"Spaced\"\n---\nLinks [[TowerX]].\n"),
            "Notes/Zażółć gęślą jaźń.md" to b.loadNote("Notes/Zażółć gęślą jaźń.md", "# Zażółć\n[[My Note #1]] #żółw\n"),
            "Notes/100% \"quoted\" <x>.md" to b.loadNote("Notes/100% \"quoted\" <x>.md", "Body [[TowerX]].\n"),
            "Ontology/instances/d.ttl" to b.loadFile(
                "Ontology/instances/d.ttl",
                "@prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .\n@prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .\nvid:towerx a vault:Device ; vault:label \"Tower X\" .\n",
            ),
        )
        for ((path, n) in counts) {
            val r = TripleInspector.inspect(b, path)
            assertNull(path, r.error)
            assertTrue("$path has triples", n > 0)
            assertEquals("$path inspector count vs load count", n, r.triples.size.toLong())
        }
        // No triple of another file leaks in, and the note's own IRI is the subject.
        val spaced = TripleInspector.inspect(b, "Notes/My Note #1.md")
        assertEquals("urn:vault:file:Notes/My%20Note%20%231.md", spaced.graphIri)
        assertTrue(spaced.triples.all { it.subject.contains("My%20Note%20%231") || it.subject.startsWith("_:") })
        val ttl = TripleInspector.inspect(b, "Ontology/instances/d.ttl")
        assertTrue(ttl.triples.any { it.obj == "Tower X" })
        // Sorted by s, p, o.
        val keys = ttl.triples.map { "${it.subject}\u0000${it.predicate}\u0000${it.obj}" }
        assertEquals(keys.sorted(), keys)
        // Unknown file: empty, no error.
        val none = TripleInspector.inspect(b, "Notes/missing.md")
        assertNull(none.error)
        assertTrue(none.triples.isEmpty())
    }
}
