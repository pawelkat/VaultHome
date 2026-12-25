package com.vaulthome.app.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassDiagramTest {
    private val V = ClassDiagramExtractor.VAULT
    private val Z = "https://pawelkat.github.io/vault-ontology/zorg#"
    private val ID = "https://pawelkat.github.io/vault-ontology/id/"
    private val E = ClassDiagramExtractor

    private fun iri(s: String, p: String, o: String) = DiagramTriple(s, p, o, TermKind.IRI)
    private fun lit(s: String, p: String, o: String) = DiagramTriple(s, p, o, TermKind.LITERAL)
    private fun blank(s: String, p: String, o: String, k: TermKind = TermKind.BLANK) = DiagramTriple(s, p, o, k)

    private val schema: List<DiagramTriple> = buildList {
        fun cls(c: String, label: String? = null) {
            add(iri(c, E.TYPE, E.OWL + "Class"))
            if (label != null) add(lit(c, E.LABEL, label))
        }
        cls(V + "Device", "Device")
        cls(V + "Host")
        cls(V + "Software")
        cls(V + "Project")
        cls(Z + "ZorgAgent")
        cls(Z + "CodingAgent")
        cls(V + "DriftFinding")
        add(lit(V + "Device", E.COMMENT, "A physical device."))
        add(iri(V + "Host", E.SUBCLASS, V + "Device"))
        add(iri(Z + "CodingAgent", E.SUBCLASS, Z + "ZorgAgent"))

        // datatype properties
        add(iri(V + "deviceId", E.TYPE, E.OWL + "DatatypeProperty"))
        add(iri(V + "deviceId", E.TYPE, E.OWL + "FunctionalProperty"))
        add(iri(V + "deviceId", E.DOMAIN, V + "Device"))
        add(iri(V + "deviceId", E.RANGE, E.XSD + "string"))
        add(iri(V + "hostname", E.TYPE, E.OWL + "DatatypeProperty"))
        add(iri(V + "hostname", E.DOMAIN, V + "Host"))
        add(iri(V + "hostname", E.RANGE, E.XSD + "string"))
        add(iri(V + "ready", E.TYPE, E.OWL + "DatatypeProperty"))
        add(blank(V + "ready", E.DOMAIN, "_:u1"))
        add(blank("_:u1", E.UNION, "_:l1"))
        add(iri("_:l1", E.FIRST, Z + "ZorgAgent"))
        add(blank("_:l1", E.REST, "_:l2"))
        add(iri("_:l2", E.FIRST, V + "Software"))
        add(iri("_:l2", E.REST, E.NIL))
        add(iri(V + "ready", E.RANGE, E.XSD + "boolean"))

        // object properties
        add(iri(V + "runs", E.TYPE, E.OWL + "ObjectProperty"))
        add(iri(V + "runs", E.DOMAIN, V + "Host"))
        add(iri(V + "runs", E.RANGE, V + "Software"))
        add(iri(V + "workFor", E.TYPE, E.OWL + "ObjectProperty"))
        add(iri(V + "workFor", E.DOMAIN, Z + "ZorgAgent"))
        add(blank(V + "workFor", E.RANGE, "_:u2"))
        add(blank("_:u2", E.UNION, "_:l3"))
        add(iri("_:l3", E.FIRST, V + "Project"))
        add(blank("_:l3", E.REST, "_:l4"))
        add(iri("_:l4", E.FIRST, V + "Device"))
        add(iri("_:l4", E.REST, E.NIL))

        // instances
        add(iri(ID + "towerx", E.TYPE, V + "Host"))
        add(lit(ID + "towerx", E.LABEL, "TowerX"))
        add(lit(ID + "towerx", V + "vaultNote", "Inventory/Computer/TowerX.md"))
        add(iri(ID + "s24", E.TYPE, V + "Device"))
        add(lit(ID + "s24", E.LABEL, "S24 Ultra"))
        add(iri(ID + "grok", E.TYPE, Z + "CodingAgent"))
        add(iri("urn:vault:note:Notes/My%20Plan.md", E.TYPE, V + "Project"))
    }

    private val d = ClassDiagramExtractor.extract(schema)
    private fun c(name: String) = d.classes.first { it.name == name }

    @Test fun extractsClassesWithHierarchy() {
        assertEquals(
            listOf("CodingAgent", "Device", "DriftFinding", "Host", "Project", "Software", "ZorgAgent"),
            d.classes.map { it.name },
        )
        assertEquals(listOf(V + "Device"), c("Host").superClasses)
        assertEquals(listOf(V + "Host"), c("Device").subClasses)
        assertEquals("Device", c("Device").label)
        assertEquals("A physical device.", c("Device").comment)
        assertTrue(d.edges.contains(DiagramEdge(V + "Host", V + "Device", DiagramEdgeKind.SUBCLASS)))
    }

    @Test fun datatypeAttributesWithUnionDomainsAndInheritance() {
        assertEquals(listOf("deviceId: string"), c("Device").attributes.map { "${it.name}: ${it.range}" })
        val host = c("Host").attributes
        assertEquals(listOf("hostname: string", "deviceId: string"), host.map { "${it.name}: ${it.range}" })
        assertNull(host[0].inheritedFrom)
        assertEquals(V + "Device", host[1].inheritedFrom)
        assertEquals(listOf("ready: boolean"), c("ZorgAgent").attributes.map { "${it.name}: ${it.range}" })
        assertEquals(listOf("ready: boolean"), c("CodingAgent").attributes.map { "${it.name}: ${it.range}" })
        assertEquals(Z + "ZorgAgent", c("CodingAgent").attributes.single().inheritedFrom)
        assertEquals(listOf("ready: boolean"), c("Software").attributes.map { "${it.name}: ${it.range}" })
    }

    @Test fun objectRelationsIncludingUnionRanges() {
        val rel = d.edges.filter { it.kind == DiagramEdgeKind.RELATION }.map { "${c(ClassDiagramExtractor.localName(it.from)).name} -${it.label}-> ${ClassDiagramExtractor.localName(it.to)}" }
        assertEquals(listOf("Host -runs-> Software", "ZorgAgent -workFor-> Device", "ZorgAgent -workFor-> Project"), rel)
    }

    @Test fun axesAndNamespaces() {
        assertEquals(DiagramAxis.HARDWARE, c("Host").axis)
        assertEquals(DiagramAxis.AGENT, c("CodingAgent").axis)
        assertEquals(DiagramAxis.SOFTWARE, c("Software").axis)
        assertEquals(DiagramAxis.PROJECT, c("Project").axis)
        assertEquals(DiagramAxis.DRIFT, c("DriftFinding").axis)
        assertEquals(DiagramNamespace.ZORG, c("ZorgAgent").namespace)
        assertEquals(DiagramNamespace.VAULT, c("Device").namespace)
    }

    @Test fun instancesAreGroupedPerClassIncludingSubclassesButNeverBecomeBoxes() {
        assertEquals(listOf("S24 Ultra", "TowerX"), d.instancesOf(V + "Device").map { it.label })
        assertEquals(listOf("TowerX"), d.instancesOf(V + "Host").map { it.label })
        assertEquals("Inventory/Computer/TowerX.md", d.instancesOf(V + "Host").single().notePath)
        assertEquals("Notes/My Plan.md", d.instancesOf(V + "Project").single().notePath)
        assertEquals(2, c("Device").instanceCount)
        assertEquals(1, c("ZorgAgent").instanceCount)
        // The diagram's nodes are classes only.
        assertTrue(d.classes.none { it.iri.startsWith(ID) || it.iri.startsWith("urn:vault:note:") })
    }

    @Test fun neighborhoodCoversIncomingAndOutgoing() {
        assertEquals(setOf(V + "Host", V + "Device", V + "Software"), d.neighborhood(V + "Host"))
    }

    @Test fun loaderPagesPastTheRowCap() {
        val all = (0 until 12_345).map { DiagramTriple("s$it", "p", "o", TermKind.LITERAL) }
        var calls = 0
        val got = ClassDiagramLoader.loadAll { q ->
            calls++
            val off = q.substringAfter("OFFSET ").toInt()
            val lim = q.substringAfter("LIMIT ").substringBefore(" ").toInt()
            all.drop(off).take(minOf(lim, 10_000)).map { listOf(it.s, it.p, it.o, "L") }
        }
        assertEquals(12_345, got.size)
        assertEquals(3, calls)
        assertTrue(ClassDiagramLoader.pageQuery(0).contains("isLiteral(?o)"))
    }

    // ---- layout ----

    private val fixed = ClassDiagramLayout.Sizer { c -> classSizeFor(c) }
    private fun classSizeFor(c: DiagramClass): Pair<Float, Float> = 230f to (46f + 17f * maxOf(1, minOf(5, c.attributes.size)))

    private fun assertNoOverlap(l: DiagramLayoutResult) {
        val b = l.boxes.values.toList()
        for (i in b.indices) for (j in i + 1 until b.size) assertFalse("overlap ${b[i]} ${b[j]}", b[i].overlaps(b[j]))
    }

    @Test fun layoutPutsSuperclassesAboveSubclassesAndNeverOverlaps() {
        val l = ClassDiagramLayout.layout(d, null, fixed)
        assertEquals(d.classes.size, l.boxes.size)
        assertTrue(l.boxes.getValue(V + "Device").bottom < l.boxes.getValue(V + "Host").y)
        assertTrue(l.boxes.getValue(Z + "ZorgAgent").bottom < l.boxes.getValue(Z + "CodingAgent").y)
        assertTrue(l.layers.getValue(V + "Device") < l.layers.getValue(V + "Host"))
        assertNoOverlap(l)
    }

    @Test fun layoutIsDeterministicAndRespectsVisibility() {
        val a = ClassDiagramLayout.layout(d, null, fixed)
        val b = ClassDiagramLayout.layout(d, null, fixed)
        assertEquals(a, b)
        val vis = setOf(V + "Device", V + "Host")
        val f = ClassDiagramLayout.layout(d, vis, fixed)
        assertEquals(vis, f.boxes.keys)
        assertNoOverlap(f)
    }

    @Test fun layoutOfManyClassesHasNoOverlaps() {
        val big = buildList {
            add(iri(V + "Root", E.TYPE, E.OWL + "Class"))
            for (i in 0 until 120) {
                val c = V + "C$i"
                add(iri(c, E.TYPE, E.OWL + "Class"))
                add(iri(c, E.SUBCLASS, if (i % 4 == 0) V + "Root" else V + "C${i / 4}"))
                add(iri(V + "p$i", E.TYPE, E.OWL + "ObjectProperty"))
                add(iri(V + "p$i", E.DOMAIN, c))
                add(iri(V + "p$i", E.RANGE, V + "C${(i * 7) % 120}"))
            }
        }
        val bd = ClassDiagramExtractor.extract(big)
        assertEquals(121, bd.classes.size)
        val l = ClassDiagramLayout.layout(bd, null, fixed)
        assertEquals(121, l.boxes.size)
        assertNoOverlap(l)
        for (e in bd.edges.filter { it.kind == DiagramEdgeKind.SUBCLASS }) {
            assertTrue("parent above child", l.boxes.getValue(e.to).bottom < l.boxes.getValue(e.from).y)
        }
    }

    @Test fun separateResolvesForcedOverlaps() {
        val m = mutableMapOf(
            "a" to DiagramRect(0f, 0f, 100f, 50f),
            "b" to DiagramRect(10f, 5f, 100f, 50f),
            "c" to DiagramRect(20f, 10f, 100f, 50f),
        )
        ClassDiagramLayout.separate(m)
        val b = m.values.toList()
        for (i in b.indices) for (j in i + 1 until b.size) assertFalse(b[i].overlaps(b[j]))
    }

    // ---- search ----

    @Test fun searchRanksClassesAttributesAndRelations() {
        val byName = ClassDiagramSearch.search(d, "host")
        assertEquals(V + "Host", byName.first().classIri)
        assertEquals(DiagramMatchKind.CLASS, byName.first().kind)

        val attr = ClassDiagramSearch.search(d, "deviceId")
        assertTrue(attr.any { it.kind == DiagramMatchKind.ATTRIBUTE && it.classIri == V + "Device" })

        val rel = ClassDiagramSearch.search(d, "workFor")
        assertEquals(2, rel.count { it.kind == DiagramMatchKind.RELATION })
        assertTrue(rel.all { it.classIri == Z + "ZorgAgent" })

        val iriHit = ClassDiagramSearch.search(d, "zorg#codingagent")
        assertEquals(Z + "CodingAgent", iriHit.first().classIri)

        assertTrue(ClassDiagramSearch.search(d, "   ").isEmpty())
        assertTrue(ClassDiagramSearch.search(d, "zzz-none").isEmpty())
        // Filter restricts results to visible classes.
        assertTrue(ClassDiagramSearch.search(d, "host", setOf(V + "Software")).isEmpty())
    }
}
