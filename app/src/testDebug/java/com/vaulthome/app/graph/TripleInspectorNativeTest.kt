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

    @Test fun missingBackendIsReported() {
        val r = TripleInspector.inspect(null, "Notes/a.md")
        assertEquals("The graph is not loaded yet.", r.error)
        assertTrue(r.triples.isEmpty())
    }

    private val V = "https://pawelkat.github.io/vault-ontology/ns#"
    private val TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type"

    @Test fun turtleEmitsOnlyUsedPrefixesAndGroupsBySubject() {
        val s = "urn:vault:note:Notes/foo.md"
        val text = TripleInspector.turtle(
            listOf(
                GraphTriple(s, V + "title", "foo"),
                GraphTriple(s, TYPE, V + "Note"),
                GraphTriple(s, V + "path", "Notes/foo.md"),
                GraphTriple(s, TYPE, V + "GeneralNote"),
                GraphTriple(s, V + "inFolder", "Notes"),
            ),
        )
        assertEquals(
            """
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .

            <urn:vault:note:Notes/foo.md>
                a vault:GeneralNote, vault:Note ;
                vault:inFolder "Notes" ;
                vault:path "Notes/foo.md" ;
                vault:title "foo" .
            """.trimIndent(),
            text,
        )
        assertTrue("rdf prefix not used (a shorthand)", "@prefix rdf:" !in text)
    }

    @Test fun turtleSeparatesSubjectsAndKeepsBlankNodes() {
        val text = TripleInspector.turtle(
            listOf(
                GraphTriple("_:b0", "urn:p", "_:b1"),
                GraphTriple("https://pawelkat.github.io/vault-ontology/id/towerx", TYPE, "https://pawelkat.github.io/vault-ontology/zorg#Device"),
                GraphTriple("https://pawelkat.github.io/vault-ontology/id/towerx", "http://www.w3.org/2000/01/rdf-schema#label", "TowerX"),
            ),
        )
        assertEquals(
            """
            @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
            @prefix zorg: <https://pawelkat.github.io/vault-ontology/zorg#> .
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .

            _:b0
                <urn:p> _:b1 .
            vid:towerx
                a zorg:Device ;
                rdfs:label "TowerX" .
            """.trimIndent(),
            text,
        )
    }

    @Test fun turtleKeepsFullIriWhenLocalNameIsNotSimple() {
        assertEquals(null, TripleInspector.prefixed(V + "a b"))
        assertEquals(null, TripleInspector.prefixed(V + "a/b"))
        assertEquals(null, TripleInspector.prefixed(V + "ends."))
        assertEquals(null, TripleInspector.prefixed(V))
        assertEquals("vault:has_Tag-2.x" , TripleInspector.prefixed(V + "has_Tag-2.x")?.second)
        val text = TripleInspector.turtle(
            listOf(
                GraphTriple("urn:vault:note:a", V + "linksTo", V + "weird local"),
                GraphTriple("urn:vault:note:a", V + "tag", "https://pawelkat.github.io/vault-ontology/tag/kotlin"),
            ),
        )
        assertTrue(text, "<" + V + "weird local>" in text)
        assertTrue(text, "vault:linksTo" in text)
        assertTrue(text, "tag:kotlin" in text)
        assertTrue(text, "@prefix tag: <https://pawelkat.github.io/vault-ontology/tag/> ." in text)
        // urn:vault:note: paths contain '/', so note IRIs are never shortened.
        assertTrue(text, "<urn:vault:note:a>" in text)
    }

    @Test fun turtleEscapesLiterals() {
        val value = "Quote \" and \\ slash\nnew\rline\ttab"
        val text = TripleInspector.turtle(listOf(GraphTriple("urn:vault:note:a", V + "title", value)))
        val expected = """vault:title "Quote \" and \\ slash\nnew\rline\ttab" ."""
        assertTrue(text + "\n--expected--\n" + expected, expected in text)
    }

    @Test fun turtleOfNothingIsEmpty() {
        assertEquals("", TripleInspector.turtle(emptyList()))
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

/** The generated Turtle must parse cleanly with VaultHome's existing TTL parser (the clickable TTL viewer uses it). */
class TripleInspectorTurtleParseTest {
    private fun check(triples: List<GraphTriple>): Pair<String, com.vaulthome.app.ttl.TurtleDocument> {
        val ttl = TripleInspector.turtle(triples)
        val doc = com.vaulthome.app.ttl.Turtle.parse(ttl)
        assertEquals("parse errors in:\n$ttl\n${doc.errors}", emptyList<String>(), doc.errors)
        assertEquals("triple count in:\n$ttl", triples.distinct().size, doc.triples.size)
        return ttl to doc
    }

    private val V = "https://pawelkat.github.io/vault-ontology/ns#"
    private val TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type"

    @Test fun noteWithPrefixesTypesAndGroupedObjectsParses() {
        val s = "urn:vault:note:Notes/foo.md"
        val (ttl, doc) = check(
            listOf(
                GraphTriple(s, TYPE, V + "Note"),
                GraphTriple(s, TYPE, V + "GeneralNote"),
                GraphTriple(s, V + "inFolder", "Notes"),
                GraphTriple(s, V + "linksTo", "urn:vault:note:Inventory/TowerX.md"),
                GraphTriple(s, V + "linksTo", "urn:vault:note:Inventory/nitro5.md"),
                GraphTriple(s, V + "hasTag", "https://pawelkat.github.io/vault-ontology/tag/zorg"),
            ),
        )
        assertTrue(ttl, "a vault:GeneralNote, vault:Note ;" in ttl)
        assertEquals(setOf("vault", "tag"), doc.prefixes.keys)
        assertEquals(1, doc.groups.size)
    }

    @Test fun pathsWithSpacesAndSpecialCharactersParse() {
        for (path in listOf("Notes/My Note #1.md", "Notes/Zażółć gęślą jaźń.md", "Notes/100% \"quoted\" <x>.md", "Notes/a?b&c.md")) {
            val s = "urn:vault:note:" + TripleInspector.encodePath(path)
            val (_, doc) = check(
                listOf(
                    GraphTriple(s, TYPE, V + "Note"),
                    GraphTriple(s, V + "path", path),
                    GraphTriple(s, V + "linksTo", s),
                ),
            )
            assertEquals(path, TripleInspector.notePathOf(doc.groups.single().subject.resolvedIri!!))
        }
    }

    @Test fun blankNodesLiteralsWithEscapesAndOddIrisParse() {
        check(
            listOf(
                GraphTriple("_:b0", "urn:p", "_:b1"),
                GraphTriple("_:b0", V + "title", "Quote \" and \\ slash\nnew\ttab"),
                GraphTriple("urn:vault:note:a", V + "linksTo", V + "weird local"),
                GraphTriple("urn:vault:note:a", V + "n", "123 not a number?"),
                GraphTriple("urn:vault:note:a", V + "empty", ""),
            ),
        )
    }

    @Test fun notePathRoundTrips() {
        for (path in listOf("Inventory/TowerX.md", "Notes/My Note #1.md", "Notes/Zażółć gęślą jaźń.md", "Notes/100%.md")) {
            assertEquals(path, TripleInspector.notePathOf("urn:vault:note:" + TripleInspector.encodePath(path)))
        }
        assertEquals(null, TripleInspector.notePathOf("https://pawelkat.github.io/vault-ontology/id/towerx"))
        assertEquals(null, TripleInspector.notePathOf("urn:vault:note:"))
    }
}
