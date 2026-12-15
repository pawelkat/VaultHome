package com.vaulthome.app.caps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

object CapsFixtures {
    fun res(name: String) = CapsFixtures::class.java.classLoader!!.getResource("caps/$name")!!.readText()
    val terms get() = CapsOntologyLoader.bundledTerms
    val context get() = CapsOntologyLoader.bundledContext
    fun parser(t: OntologyTerms = terms) = CapsParser(t, context)
    fun doc(name: String, t: OntologyTerms = terms) = parser(t).parse(res(name))!!
    fun CapsNode.field(key: String) = fields.first { it.key == key }
}

class OntologyTermsTest {
    private val vault = "https://pawelkat.github.io/vault-ontology/ns#"

    @Test fun bundledOntologyGivesLabelAndCommentForAProperty() {
        val t = CapsFixtures.terms.term(vault + "zenohRole")!!
        assertEquals("Zenoh role", t.label)
        assertTrue(t.comment!!.startsWith("client dials and does not listen"))
    }

    @Test fun rangeAndSubclassAreIndexed() {
        assertEquals("http://www.w3.org/2001/XMLSchema#dateTime", CapsFixtures.terms.term(vault + "observedAt")!!.range)
        val zorg = "https://pawelkat.github.io/vault-ontology/zorg#"
        assertTrue(CapsFixtures.terms.isSubClassOf(zorg + "ChatProvider", zorg + "AskProvider"))
        assertTrue(CapsFixtures.terms.isSubClassOf(zorg + "CodingAgent", zorg + "AutonomousAgent"))
        assertFalse(CapsFixtures.terms.isSubClassOf(zorg + "SearchIndex", zorg + "AskProvider"))
        assertFalse(CapsFixtures.terms.isSubClassOf(vault + "ZenohSession", zorg + "AskProvider"))
    }

    @Test fun jsonFieldAndJsonValueAreIndexed() {
        assertEquals(vault + "connectEndpoint", CapsFixtures.terms.propertyForJsonField("connectEndpoints"))
        assertEquals(vault + "ReadOnly", CapsFixtures.terms.termForJsonValue("ReadOnly"))
        assertEquals(vault + "ZenohSession", CapsFixtures.terms.termForJsonValue("ZenohSession"))
    }

    @Test fun compactIriForUnknownNamespaces() {
        assertEquals("vault:foo", OntologyTerms.compact(vault + "foo"))
        assertEquals("vid:towerx", OntologyTerms.compact("https://pawelkat.github.io/vault-ontology/id/towerx"))
        assertEquals("https://example.org/x", OntologyTerms.compact("https://example.org/x"))
    }

    @Test fun literalsAreUnquoted() {
        assertEquals("a b", OntologyTerms.literalText("\"a b\""))
        assertEquals("a b", OntologyTerms.literalText("\"a b\"@en"))
        assertEquals("say \"hi\"", OntologyTerms.literalText("\"say \\\"hi\\\"\""))
        assertEquals("x", OntologyTerms.literalText("\"\"\"x\"\"\""))
        assertEquals("42", OntologyTerms.literalText("42"))
    }

    @Test fun vaultTermsOverrideBundledOnesAndAddNewOnes() {
        val vaultTtl = """
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
            vault:zenohRole rdfs:label "Session role (vault copy)" .
            vault:newThing rdfs:label "New thing" ; rdfs:comment "Added after the app shipped." ; vault:jsonField "newThingField" .
        """.trimIndent()
        val merged = CapsFixtures.terms.overriddenBy(OntologyTerms.parse(vaultTtl))
        assertEquals("Session role (vault copy)", merged.label(vault + "zenohRole"))
        assertEquals("New thing", merged.label(vault + "newThing"))
        assertEquals(vault + "newThing", merged.propertyForJsonField("newThingField"))
        assertEquals("Zenoh session", merged.label(vault + "ZenohSession"))
    }

    @Test fun contextExpandsCompactKeysToTheOntologyIri() {
        val c = CapsFixtures.context
        assertEquals(vault + "connectEndpoint", c.expand("connectEndpoints"))
        assertEquals(vault + "hostedOn", c.expand("hostedOn"))
        assertEquals("http://www.w3.org/2000/01/rdf-schema#label", c.expand("label"))
        assertEquals(vault + "someFutureTerm", c.expand("someFutureTerm"))
        assertNull(c.expand("schemaVersion"))
        assertNull(c.expand("@id"))
        assertEquals("http://www.w3.org/2001/XMLSchema#dateTime", c.def("observedAt")!!.type)
    }

    @Test fun everyFieldOfTheRealFixturesHasAnOntologyLabel() {
        val files = listOf(
            "towerx-live-20261201.json", "nitro5-live-20261201.json", "latitude-live-20261212.json",
            "example-zenoh-router-towerx.json", "example-worker-runtime-towerx.json",
        )
        for (name in files) {
            val unknown = CapsRules.flatten(CapsFixtures.doc(name).nodes).flatMap { n -> n.fields.filter { !it.known }.map { n.title + "." + it.key } }
            assertEquals("unlabelled fields in $name", emptyList<String>(), unknown)
        }
    }

    @Test fun loaderMergesVaultFilesOverBundledAndCaches() {
        CapsOntologyLoader.resetForTests()
        var reads = 0
        val ttl = """
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
            vault:lastSyncAt rdfs:label "last sync" ; vault:jsonField "lastSyncAt" .
        """.trimIndent()
        val src = OntologyFileSource {
            listOf(
                OntologyFile("Ontology/ontology/x.ttl", 5L) { reads++; ttl },
                OntologyFile("Ontology/shapes/s.ttl", 5L) { reads++; ttl },
                OntologyFile("Ontology/instances/i.ttl", 5L) { reads++; ttl },
            )
        }
        val a = CapsOntologyLoader.load(src)
        assertEquals(3, a.vaultFiles)
        assertEquals("last sync", a.terms.label(vault_ns + "lastSyncAt"))
        assertEquals("Zenoh role", a.terms.label(vault_ns + "zenohRole"))
        CapsOntologyLoader.load(src)
        assertEquals("unchanged stamps must not re-parse", 3, reads)
        CapsOntologyLoader.resetForTests()
    }

    @Test fun unreadableVaultFallsBackToBundled() {
        CapsOntologyLoader.resetForTests()
        assertEquals(0, CapsOntologyLoader.load(null).vaultFiles)
        assertEquals(0, CapsOntologyLoader.load(OntologyFileSource { error("no permission") }).vaultFiles)
        assertNotNull(CapsOntologyLoader.load(null).terms.term(vault_ns + "zenohRole"))
    }

    @Test fun onlyTermFilesAreWanted() {
        assertTrue(CapsOntologyLoader.isTermFile("Ontology/core.ttl"))
        assertTrue(CapsOntologyLoader.isTermFile("Ontology/ontology/core.ttl"))
        assertTrue(CapsOntologyLoader.isTermFile("Ontology/instances/devices.ttl"))
        assertTrue(CapsOntologyLoader.isTermFile("Ontology/shapes/inventory.shacl.ttl"))
        assertFalse(CapsOntologyLoader.isTermFile("Ontology/findings/zorg-drift.ttl"))
        assertFalse(CapsOntologyLoader.isTermFile("Notes/core.ttl"))
        assertFalse(CapsOntologyLoader.isTermFile("Ontology/readme.md"))
    }

    private val vault_ns = vault
}
