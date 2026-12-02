package com.vaulthome.app.ttl

import com.vaulthome.app.vault.VaultFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurtleTest {
    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/ontology/$name")!!.bufferedReader().readText()

    @Test fun tokenizesPrefixesIrisPrefixedNamesStringsAndComments() {
        val src = """
            @prefix vault: <https://example.org/ns#> .
            # a comment
            vault:Device a owl:Class ;
                rdfs:label "Device" .
        """.trimIndent()
        val kinds = Turtle.tokenize(src).filter { it.kind != TurtleTokenKind.Whitespace }.map { it.kind to it.text }
        assertEquals(TurtleTokenKind.PrefixKeyword, kinds[0].first)
        assertEquals("@prefix", kinds[0].second)
        assertEquals(TurtleTokenKind.PrefixedName, kinds[1].first)
        assertEquals("vault:", kinds[1].second)
        assertEquals(TurtleTokenKind.Iri, kinds[2].first)
        assertEquals("<https://example.org/ns#>", kinds[2].second)
        assertTrue(kinds.any { it.first == TurtleTokenKind.Comment && it.second.startsWith("# a comment") })
        assertTrue(kinds.any { it.first == TurtleTokenKind.PrefixedName && it.second == "vault:Device" })
        assertTrue(kinds.any { it.first == TurtleTokenKind.KeywordA && it.second == "a" })
        assertTrue(kinds.any { it.first == TurtleTokenKind.Literal && it.second == "\"Device\"" })
    }

    @Test fun groupsDevicesFixtureBySubjectAndResolvesIris() {
        val doc = Turtle.parse(fixture("devices.ttl"))
        assertTrue("parse errors: ${doc.errors}", doc.errors.isEmpty())
        assertEquals("https://pawelkat.github.io/vault-ontology/ns#", doc.prefixes["vault"])
        assertEquals("https://pawelkat.github.io/vault-ontology/id/", doc.prefixes["vid"])
        assertEquals("http://www.w3.org/2000/01/rdf-schema#", doc.prefixes["rdfs"])

        val subjects = doc.groups.map { it.subject.display }
        assertEquals(
            listOf("vid:note4c", "vid:nitro5", "vid:towerx", "vid:s24", "vid:box"),
            subjects,
        )

        val nitro = doc.groupFor("https://pawelkat.github.io/vault-ontology/id/nitro5")!!
        assertEquals("vid:nitro5", nitro.subject.display)
        val preds = nitro.triples.map { it.predicate.display to it.obj.display }
        assertTrue(preds.contains("a" to "vault:Device"))
        assertTrue(preds.contains("vault:deviceId" to "\"nitro5\""))
        assertTrue(preds.contains("rdfs:label" to "\"Nitro 5\""))
        // comma-separated objects stay as two triples
        val notes = nitro.triples.filter { it.predicate.display == "vault:vaultNote" }.map { it.obj.display }
        assertEquals(
            listOf("\"Notes/nitro5.md\"", "\"Inventory/Computer/Acer Nitro 5 AN517-52.md\""),
            notes,
        )

        val type = nitro.triples.first { it.predicate.display == "a" }
        assertEquals(Turtle.RDF_TYPE, type.predicate.resolvedIri)
        assertEquals("https://pawelkat.github.io/vault-ontology/ns#Device", type.obj.resolvedIri)
        assertEquals("https://pawelkat.github.io/vault-ontology/id/nitro5", nitro.subject.resolvedIri)
    }

    @Test fun tokensCarryResolvedIrisForLaterLinkJump() {
        val doc = Turtle.parse(fixture("devices.ttl"))
        val names = doc.tokens.filter { it.kind == TurtleTokenKind.PrefixedName && it.text == "vid:towerx" }
        assertTrue(names.isNotEmpty())
        assertTrue(names.all { it.resolvedIri == "https://pawelkat.github.io/vault-ontology/id/towerx" })
        val a = doc.tokens.filter { it.kind == TurtleTokenKind.KeywordA }
        assertTrue(a.isNotEmpty())
        assertTrue(a.all { it.resolvedIri == Turtle.RDF_TYPE })
        // subject index is the hook a click uses to jump inside the same file
        assertNotNull(doc.groupFor("https://pawelkat.github.io/vault-ontology/id/towerx"))
        assertNull(doc.groupFor("https://pawelkat.github.io/vault-ontology/ns#Device"))
    }

    @Test fun groupsBlankNodesAndCollections() {
        val src = """
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix vault: <https://example.org/ns#> .
            [] a owl:AllDisjointClasses ;
                owl:members ( vault:A vault:B ) .
        """.trimIndent()
        val doc = Turtle.parse(src)
        assertTrue("parse errors: ${doc.errors}", doc.errors.isEmpty())
        assertEquals(1, doc.groups.size)
        val g = doc.groups.single()
        assertTrue(g.subject.display.startsWith("_:b"))
        assertEquals(TurtleTermKind.Anon, g.subject.kind)
        val type = g.triples.first { it.predicate.display == "a" }
        assertEquals("owl:AllDisjointClasses", type.obj.display)
        assertEquals("http://www.w3.org/2002/07/owl#AllDisjointClasses", type.obj.resolvedIri)
        val members = g.triples.first { it.predicate.display == "owl:members" }
        assertEquals(TurtleTermKind.Collection, members.obj.kind)
        assertEquals("(vault:A vault:B)", members.obj.display)
    }

    @Test fun typedLiteralKeepsDatatype() {
        val src = """
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix vault: <https://example.org/ns#> .
            @prefix vid: <https://example.org/id/> .
            vid:x vault:endpointUrl "https://host/v1"^^xsd:anyURI .
        """.trimIndent()
        val doc = Turtle.parse(src)
        assertTrue(doc.errors.isEmpty())
        val obj = doc.triples.single().obj
        assertEquals("\"https://host/v1\"^^xsd:anyURI", obj.display)
        assertEquals("http://www.w3.org/2001/XMLSchema#anyURI", obj.resolvedIri)
    }

    @Test fun localNamesMayContainDots() {
        val src = """
            @prefix vid: <https://example.org/id/> .
            @prefix vault: <https://example.org/ns#> .
            vid:towerx-qwen3.5-9b-q5_k_m a vault:ChatModel .
        """.trimIndent()
        val doc = Turtle.parse(src)
        assertTrue(doc.errors.isEmpty())
        assertEquals("vid:towerx-qwen3.5-9b-q5_k_m", doc.groups.single().subject.display)
        assertEquals("https://example.org/id/towerx-qwen3.5-9b-q5_k_m", doc.groups.single().subject.resolvedIri)
    }
}

class VaultFilesTest {
    @Test fun classifiesMarkdownAndTurtle() {
        assertTrue(VaultFiles.isMarkdown("Notes/A.md"))
        assertTrue(VaultFiles.isMarkdown("A.MARKDOWN"))
        assertTrue(VaultFiles.isTurtle("Ontology/core.ttl"))
        assertTrue(VaultFiles.isTurtle("shapes.TTL"))
        assertFalse(VaultFiles.isTurtle("Notes/A.md"))
        assertFalse(VaultFiles.isMarkdown("Ontology/core.ttl"))
        assertTrue(VaultFiles.isOpenable("Ontology/core.ttl"))
    }

    @Test fun openCandidatesTryTtl() {
        assertEquals(
            listOf("Ontology/core.ttl", "Ontology/core.ttl.md", "Ontology/core.ttl.markdown", "Ontology/core.ttl.ttl"),
            VaultFiles.openCandidates("Ontology/core.ttl"),
        )
        assertEquals(
            listOf("Ontology/core", "Ontology/core.md", "Ontology/core.markdown", "Ontology/core.ttl"),
            VaultFiles.openCandidates("Ontology/core#Classes"),
        )
    }
}
