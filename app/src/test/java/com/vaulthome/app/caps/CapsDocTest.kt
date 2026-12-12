package com.vaulthome.app.caps

import com.vaulthome.app.caps.CapsFixtures.field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CapsDocTest {
    @Test fun towerxProviderGroupsItsModelsAsChildren() {
        val doc = CapsFixtures.doc("towerx-live-20261201.json")
        assertEquals("2", doc.schemaVersion)
        assertEquals(1, doc.nodes.size)
        val provider = doc.nodes.single()
        assertEquals("TowerX chat proxy", provider.title)
        assertEquals("LLM chat provider", provider.types.single().label)
        assertEquals(2, provider.children.size)
        assertEquals(listOf("Qwen3.5-9B Q5_K_M", "Ternary Bonsai 2.5 27B Q2_0"), provider.children.map { it.node.title })
        // The serving model is referenced twice: by the list and by the serves-model field.
        val served = provider.children.first()
        assertTrue(served.via.size == 2)
        // The array that is now shown as children is not repeated as a field.
        assertTrue(provider.fields.none { it.key == "availableModel" })
        assertNotNull(provider.fields.firstOrNull { it.key == "servesModel" })
    }

    @Test fun fieldNamesComeFromOntologyLabelsAndHelpFromComments() {
        val provider = CapsFixtures.doc("towerx-live-20261201.json").nodes.single()
        val nctx = provider.field("nCtx")
        assertTrue(nctx.known)
        assertNotNull(nctx.help)
        assertEquals(CapsValue.Num(16384.0, "16384"), nctx.values.single())
        val ready = provider.field("ready")
        assertEquals(CapsValue.Flag(true), ready.values.single())
        val access = provider.field("accessMode")
        assertEquals("read-only", access.values.single().text)
        assertEquals("Tailnet".lowercase(), (provider.field("scope").values.single() as CapsValue.Term).text.lowercase())
    }

    @Test fun zenohSessionLiveFromLatitudeRendersLabelsAndLinkedRouters() {
        val node = CapsFixtures.doc("latitude-live-20261212.json").nodes.single()
        assertEquals("Zenoh session", node.types.single().label)
        assertEquals("Zenoh role", node.field("zenohRole").label)
        assertEquals("client", node.field("zenohRole").values.single().text)
        assertEquals(listOf("tcp/n910c.tailf52603.ts.net:7447", "tcp/nitro5.tailf52603.ts.net:7447"), node.field("connectEndpoints").values.map { it.text })
        assertEquals("connect endpoint", node.field("connectEndpoints").label)
        assertTrue(node.field("listenEndpoints").values.isEmpty())
        assertTrue(node.field("listenEndpoints").isList)
        assertEquals("Device latitude", node.field("hostedOn").values.single().text)
    }

    @Test fun unknownKeyFallsBackToTheCompactIri() {
        val raw = """{"@context":"x","@graph":[{"@id":"https://pawelkat.github.io/vault-ontology/id/d-sync","@type":"MadeUpType","madeUpField":"v"}]}"""
        val node = CapsFixtures.parser().parse(raw)!!.nodes.single()
        assertFalse(node.types.single().known)
        assertEquals("vault:MadeUpType", node.types.single().label)
        val f = node.field("madeUpField")
        assertFalse(f.known)
        assertEquals("vault:madeUpField", f.label)
        assertNull(f.help)
    }

    @Test fun termAddedToTheVaultOntologyRendersWithItsLabelAndDateTimeRange() {
        val t = CapsFixtures.terms.overriddenBy(OntologyTerms.parse("""
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
            vault:syncedAt rdfs:label "synced at" ; rdfs:comment "When the last sync finished." ; rdfs:range xsd:dateTime ; vault:jsonField "syncedAt" .
        """.trimIndent()))
        val raw = """{"@graph":[{"@id":"https://pawelkat.github.io/vault-ontology/id/x","@type":"Device","syncedAt":"2026-12-12T11:00:00Z"}]}"""
        val f = CapsFixtures.parser(t).parse(raw)!!.nodes.single().field("syncedAt")
        assertEquals("synced at", f.label)
        assertEquals("When the last sync finished.", f.help)
        val v = f.values.single() as CapsValue.Time
        assertEquals(java.time.Instant.parse("2026-12-12T11:00:00Z").toEpochMilli(), v.epochMs)
    }

    @Test fun dateTimeDetectedFromShapeEvenWithoutOntologyRange() {
        val raw = """{"@graph":[{"@id":"urn:x","@type":"Foo","whenever":"2026-12-12T10:00:00+01:00"}]}"""
        val v = CapsFixtures.parser().parse(raw)!!.nodes.single().field("whenever").values.single()
        assertTrue(v is CapsValue.Time)
        assertEquals(java.time.Instant.parse("2026-12-12T09:00:00Z").toEpochMilli(), (v as CapsValue.Time).epochMs)
    }

    @Test fun doneTotalPairsBecomeOneProgressRow() {
        // Synthetic document: the real sync-status terms do not exist yet; this checks the generic pairing only.
        val raw = """{"@graph":[{"@id":"urn:x","@type":"Foo","catchUpDone":30,"catchUpTotal":120,"pendingCount":4,"loneDone":1}]}"""
        val node = CapsFixtures.parser().parse(raw)!!.nodes.single()
        val p = node.progress.single()
        assertEquals(30.0, p.done, 0.0)
        assertEquals(120.0, p.total, 0.0)
        assertEquals(0.25f, p.fraction, 0.0001f)
        assertEquals(listOf("pendingCount", "loneDone"), node.fields.map { it.key })
    }

    @Test fun zeroTotalGivesEmptyBarNotNaN() {
        assertEquals(0f, CapsProgress("x", null, 0.0, 0.0, "a", "b").fraction, 0f)
        assertEquals(1f, CapsProgress("x", null, 9.0, 3.0, "a", "b").fraction, 0f)
    }

    @Test fun nonGraphJsonRendersAsOneNodeAndGarbageIsNull() {
        val one = CapsFixtures.parser().parse("""{"id":"nitro5","ready":true}""")!!
        assertFalse(one.isGraph)
        assertEquals(1, one.nodes.size)
        assertNull(CapsFixtures.parser().parse("not json"))
    }

    @Test fun bytesFieldsAreHumanised() {
        val raw = """{"@graph":[{"@id":"urn:m","@type":"ChatModel","fileSizeBytes":5368709120}]}"""
        assertEquals("5.0 GB", CapsFixtures.parser().parse(raw)!!.nodes.single().field("fileSizeBytes").values.single().text)
    }

    @Test fun referenceCycleDoesNotLoopOrDropNodes() {
        val raw = """{"@graph":[{"@id":"urn:a","@type":"Foo","servesModel":"urn:b"},{"@id":"urn:b","@type":"Foo","servesModel":"urn:a"}]}"""
        val doc = CapsFixtures.parser().parse(raw)!!
        assertEquals(2, CapsRules.flatten(doc.nodes).size)
    }
}

class CapsTimeTest {
    private val now = java.time.Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
    private fun ago(ms: Long) = CapsTime.relative(now - ms, now, ZoneId.of("UTC"))

    @Test fun relativeBuckets() {
        assertEquals("just now", ago(2_000))
        assertEquals("42 s ago", ago(42_000))
        assertEquals("3 min ago", ago(3 * 60_000L + 5_000))
        assertEquals("2 h ago", ago(2 * 3_600_000L + 1))
        assertEquals("5 d ago", ago(5 * 86_400_000L))
        assertEquals("2026-10-01 12:00 UTC", CapsTime.relative(java.time.Instant.parse("2026-10-01T12:00:00Z").toEpochMilli(), now, ZoneId.of("UTC")))
    }

    @Test fun futureTimesSaySoInsteadOfGoingNegative() {
        assertEquals("in 3 min", CapsTime.relative(now + 3 * 60_000L + 1_000, now))
        assertEquals("just now", CapsTime.relative(now + 1_000, now))
    }

    @Test fun absoluteUsesTheGivenZone() {
        assertEquals("2026-12-12 13:00:00 CET", CapsTime.absolute(now, ZoneId.of("Europe/Zurich")))
    }

    @Test fun parseAcceptsZOffsetAndRejectsOtherText() {
        assertEquals(now, CapsTime.parse("2026-12-12T12:00:00Z"))
        assertEquals(now, CapsTime.parse("2026-12-12T13:00:00+01:00"))
        assertEquals(now, CapsTime.parse("2026-12-12T12:00:00"))
        assertNull(CapsTime.parse("tcp/host:7447"))
        assertNull(CapsTime.parse("2026-12-12"))
    }

    @Test fun bytes() {
        assertEquals("900 B", CapsNumbers.bytes(900))
        assertEquals("1.5 KB", CapsNumbers.bytes(1536))
    }
}
