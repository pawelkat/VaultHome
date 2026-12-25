package com.vaulthome.app.graph

import com.pawelkat.vaultgraph.VaultGraph
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Class diagram built through the real vault-graph SPARQL engine (host build) from the vault files in
 * CLASS_DIAGRAM_VAULT (a local copy of the vault). Skipped without the host library or that folder.
 */
class ClassDiagramNativeTest {
    private var available = false
    private val vault = System.getenv("CLASS_DIAGRAM_VAULT")?.let { File(it) }

    @Before fun check() {
        val dir = System.getProperty("vaultgraph.hostLibDir") ?: return
        if (!File(dir, "libvault_graph.so").isFile) return
        System.setProperty("jna.library.path", dir)
        available = runCatching { VaultGraph.newInMemory() }.isSuccess
    }

    @Test fun realVaultSchemaDiagram() {
        assumeTrue("host libvault_graph.so not built", available)
        assumeTrue("CLASS_DIAGRAM_VAULT not set", vault != null && vault.isDirectory)
        val g = VaultGraph.newInMemory()
        var ttl = 0; var notes = 0
        vault!!.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(vault).path
            if (rel.startsWith(".")) return@forEach
            when {
                rel.endsWith(".ttl") -> { g.loadFile(rel, f.readText()); ttl++ }
                rel.endsWith(".md") -> { runCatching { g.loadNote(rel, f.readText()) }; notes++ }
            }
        }
        g.resolveLinks()
        val t0 = System.nanoTime()
        val triples = ClassDiagramLoader.loadAll { g.query(it).rows }
        val d = ClassDiagramExtractor.extract(triples)
        val ms = (System.nanoTime() - t0) / 1e6
        val layout = ClassDiagramLayout.layout(d, null) { c -> 230f to (46f + 17f * maxOf(1, minOf(5, c.attributes.size))) }
        val boxes = layout.boxes.values.toList()
        var overlaps = 0
        for (i in boxes.indices) for (j in i + 1 until boxes.size) if (boxes[i].overlaps(boxes[j])) overlaps++
        var order = 0
        for (e in d.edges.filter { it.kind == DiagramEdgeKind.SUBCLASS }) {
            if (layout.boxes.getValue(e.to).bottom >= layout.boxes.getValue(e.from).y) order++
        }
        println("files ttl=$ttl md=$notes triples=${triples.size} classes=${d.classes.size} " +
            "subclass=${d.edges.count { it.kind == DiagramEdgeKind.SUBCLASS }} relations=${d.edges.count { it.kind == DiagramEdgeKind.RELATION }} " +
            "attrs=${d.classes.sumOf { c -> c.attributes.count { it.inheritedFrom == null } }} ms=${ms.toInt()} overlaps=$overlaps badOrder=$order " +
            "bounds=${layout.bounds}")
        println("axes=" + d.classes.groupingBy { it.axis }.eachCount())
        println("ns=" + d.classes.groupingBy { it.namespace }.eachCount())
        d.byIri.entries.filter { it.value.name in setOf("Device", "Host", "Project", "Note") }.forEach { println("${it.value.name}: attrs=${it.value.attributes.map { a -> a.name + ":" + a.range }} instances=${it.value.instanceCount} supers=${it.value.superClasses.map(ClassDiagramExtractor::localName)}") }
        println("search towerx/hostedOn: " + ClassDiagramSearch.search(d, "hostedOn").take(3))
        println("instances of Device sample: " + d.instancesOf("https://pawelkat.github.io/vault-ontology/ns#Device").take(5).map { it.label + " -> " + it.notePath })
        assertTrue(d.classes.size > 50)
        assertEquals(0, overlaps)
        assertFalse(triples.isEmpty())
    }
}
