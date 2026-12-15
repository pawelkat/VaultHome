package com.vaulthome.app.zorg

import com.vaulthome.app.zorg.ZorgFixtures.V
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZorgModelTest {
    private val model = ZorgFixtures.model
    private fun m(id: String) = assertNotNull("member $id", model.member(id)).let { model.member(id)!! }

    @Test fun pinnedCommitIsRecorded() {
        assertEquals("8c65ae389b2293f3b91351529479244bc8ea0c80", model.pinned)
        assertTrue(ZorgOntologyAssets.FILES.all { ZorgFixtures.open("ontology/$it").isNotBlank() })
    }

    @Test fun everyZorgMemberThroughTheSubClassClosure() {
        // No instance is typed zorg:ZorgMember directly: all come in through RouterHost, ZorgClient, ... subClassOf*.
        assertEquals(listOf("box", "latitude", "nitro5", "note4c", "s24", "towerx", "towerx-power"), model.members.map { it.id })
        val direct = ZorgFixtures.engine.triples.subjects(Z.TYPE, Z.MEMBER)
        assertTrue(direct.isEmpty())
    }

    @Test fun memberFactsRowsAreLexical() {
        val rows = ZorgFixtures.engine.select(ZorgQueries.ENTITY_FACTS).asSet()
        assertTrue(mapOf("m" to V + "towerx-power", "p" to Z.LIVELINESS_KEY, "o" to "devices/towerx-power") in rows)
        assertTrue(mapOf("m" to V + "s24", "p" to Z.ASSIMILATED_ON, "o" to "2026-12-14") in rows)
        assertTrue(mapOf("m" to V + "s24", "p" to Z.LABEL, "o" to "S24 Ultra") in rows)
    }

    @Test fun naturesRolesAndStatus() {
        val s24 = m("s24")
        assertEquals(listOf("Phone"), s24.natures.map { it.local })
        assertEquals(listOf("WorkerHost", "ZMonitorHost", "ZorgClient"), s24.roleLocals)
        assertEquals(ZorgStatus.Assimilated, s24.status)
        assertEquals("2026-12-14", s24.assimilatedOn)
        assertEquals(listOf("ZMonitoring"), s24.capabilities)

        assertEquals(listOf("RouterHost", "ZorgBridge"), m("note4c").roleLocals)
        assertEquals(listOf("RouterHost", "WorkerHost", "ZorgClient"), m("nitro5").roleLocals)
        assertEquals(listOf("CloudHost"), m("box").natures.map { it.local })
        assertEquals(listOf("HubHost"), m("box").roleLocals)
        assertEquals(listOf("Server"), m("towerx").natures.map { it.local })
        assertEquals(listOf("MicrocontrollerBoard"), m("towerx-power").natures.map { it.local })
        assertEquals(listOf("ZorgEdgeDevice"), m("towerx-power").roleLocals)

        val lat = m("latitude")
        assertEquals(ZorgStatus.Candidate, lat.status)
        assertNull(lat.assimilatedOn)
        assertEquals("Latitude 5300", lat.label)
        assertTrue(model.members.filter { it.id != "latitude" }.all { it.status == ZorgStatus.Assimilated && it.assimilatedOn == "2026-12-14" })
    }

    @Test fun classLabelsComeFromTheOntology() {
        val s24 = m("s24")
        assertTrue(s24.natures.single().label.isNotBlank())
        assertFalse(s24.roles.any { it.label.isBlank() })
    }

    @Test fun hostedServicesAndWorkers() {
        val note4c = m("note4c")
        assertTrue(note4c.services.any { it.iri == V + "note4c-bridge" && it.types.any { t -> t.local == "DeviceBridge" } })
        assertEquals(setOf("towerx-qwen", "towerx-grok", "towerx-llama"), m("towerx").services.mapNotNull { it.workerId }.toSet())
        assertEquals(setOf("latitude-grok"), m("latitude").services.mapNotNull { it.workerId }.toSet())
        assertTrue(m("s24").services.any { it.iri == V + "s24-zmonitor" })
        assertTrue(m("towerx-power").services.any { it.iri == V + "towerx-power-controller" && it.types.any { t -> t.local == "PowerController" } })
        assertTrue("s24-grok4" in model.workerIds)
    }

    @Test fun powerChainTowerXToNote4cBridge() {
        val chain = assertNotNull(m("towerx").power).let { m("towerx").power!! }
        assertEquals(V + "towerx", chain.device)
        assertEquals("towerx-power-controller", chain.controllerId)
        assertEquals(V + "towerx-power", chain.board)
        assertEquals("towerx-power", chain.boardId)
        assertEquals("devices/towerx-power", chain.livelinessKey)
        assertEquals("devices/towerx-power", chain.callKey)
        assertEquals("note4c-bridge", chain.bridgeId)
        assertEquals("note4c", chain.bridgeHostId)
        assertEquals(listOf(V + "towerx"), m("towerx-power").controls.map { it.device })
        assertNull(m("nitro5").power)
        assertEquals(listOf(V + "note4c-bridge"), m("towerx-power").bridgedBy)
    }

    @Test fun livelinessKeysForTheWatchList() {
        assertEquals(listOf("devices/towerx-power"), model.livelinessKeys)
    }

    @Test fun literalLexicalForms() {
        assertEquals("2026-12-14", ZorgTriples.lexical("\"2026-12-14\"^^xsd:date"))
        assertEquals("S24 Ultra", ZorgTriples.lexical("\"S24 Ultra\"@en"))
        assertEquals("a \"q\" b", ZorgTriples.lexical("\"a \\\"q\\\" b\""))
        assertEquals("line1\nline2", ZorgTriples.lexical("\"\"\"line1\nline2\"\"\""))
        assertEquals("true", ZorgTriples.lexical("true"))
        assertEquals("42", ZorgTriples.lexical("42"))
    }

    @Test fun subClassClosureIsReflexiveAndTransitive() {
        val c = ZorgFixtures.engine.triples.subClassesOf(Z.MEMBER)
        assertTrue(Z.MEMBER in c)
        assertTrue(Z.ZORG + "RouterHost" in c) // via zorg:ZorgHost
        assertTrue(Z.ZORG + "ZorgPeer" in c)
        assertFalse(Z.ZORG + "Phone" in c)
    }
}
