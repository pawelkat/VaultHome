package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.DeviceRegistryJson
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.devices.StatusTone
import com.vaulthome.app.zorg.ZorgFixtures.V
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** vault-ontology slice 10 in the Devices view: agents under their host, control paths, drift findings. */
class ZorgAgentsControlDriftTest {
    private val model = ZorgFixtures.model
    private val dm = ZorgFixtures.driftModel
    private val empty = DeviceRegistry(1, emptyList())
    private fun m(id: String) = model.member(id)!!
    private fun name(iri: String) = model.byIri(iri)?.label ?: Z.local(iri)
    private val zurich = ZoneId.of("Europe/Zurich")

    // ---- agents ------------------------------------------------------------------

    @Test fun everyAgentFromTheInstancesNestedUnderItsHost() {
        assertEquals(
            listOf(
                "agent-latitude-grok", "agent-nitro5-grok", "agent-nitro5-qwen", "agent-s24-grok4", "agent-towerx-coding-agent",
                "agent-towerx-grok", "agent-towerx-llama", "agent-towerx-qwen",
            ),
            model.agents.map { it.id }.sorted(),
        )
        assertEquals(listOf("agent-towerx-coding-agent", "agent-towerx-grok", "agent-towerx-qwen", "agent-towerx-llama"), model.agentsOn(V + "towerx").map { it.id })
        assertEquals(listOf("agent-s24-grok4"), model.agentsOn(V + "s24").map { it.id })
        assertEquals(listOf("agent-latitude-grok"), model.agentsOn(V + "latitude").map { it.id })
        assertEquals(listOf("agent-nitro5-grok", "agent-nitro5-qwen"), model.agentsOn(V + "nitro5").map { it.id })
        assertTrue(model.agentsOn(V + "box").isEmpty())
    }

    @Test fun agentKindStatusAndWorker() {
        val a = model.agents.associateBy { it.id }
        assertEquals(AgentKind.Tool, a.getValue("agent-towerx-llama").kind)
        assertEquals(AgentKind.Intelligent, a.getValue("agent-towerx-coding-agent").kind)
        assertEquals(ZorgStatus.Candidate, a.getValue("agent-latitude-grok").status)
        assertNull(a.getValue("agent-latitude-grok").assimilatedOn)
        assertEquals("2026-12-14", a.getValue("agent-towerx-grok").assimilatedOn)
        assertEquals("towerx-grok", a.getValue("agent-towerx-grok").workerId)          // vault:workerId of the worker node
        assertEquals("towerx-coding-agent", a.getValue("agent-towerx-coding-agent").workerId) // no worker node: from its liveliness key
        assertEquals("s24-grok4", a.getValue("agent-s24-grok4").workerId)
        assertEquals(V + "worker-towerx-grok", a.getValue("agent-towerx-grok").workerIri)
        assertTrue(a.getValue("agent-s24-grok4").livelinessKeys.isEmpty())
    }

    @Test fun agentsAreNotCardsOrHostedServices() {
        val ids = ZorgDevicesView.sections(model, empty).flatMap { it.cards }.map { it.id }
        assertTrue(model.agents.none { it.id in ids || it.workerId in ids })
        assertEquals(listOf("box", "latitude", "nitro5", "note4c", "s24", "towerx", "towerx-power"), model.members.map { it.id })
        val agentIris = model.agents.map { it.iri }.toSet()
        assertTrue(model.members.flatMap { it.services }.none { it.iri in agentIris })
        // The worker nodes still show as hosted workers.
        assertTrue(m("towerx").services.any { it.workerId == "towerx-grok" })
    }

    @Test fun noAgentShowsAsANewOrCandidateDevice() {
        val n = ZorgDevicesView.newInZorg(
            model, DeviceRegistryJson.bundled(),
            presence = mapOf("towerx-coding-agent" to true),
            liveliness = mapOf(
                "vault/workers/towerx-coding-agent" to true,
                "vault/workers/latitude-grok" to false,
                "vault/workers/s24-grok4" to true,
                "vault/workers/pi-whisper" to true,
            ),
            capsIds = listOf("towerx-coding-agent", "towerx-coding-agent-hub", "rpi5"),
        ).map { it.id }.toSet()
        assertEquals(setOf("pi-whisper", "rpi5"), n)
        val withEntry = DeviceRegistry(1, listOf(RegDevice("towerx-coding-agent", "Coding agent", RegDevice.KIND_PC)))
        assertTrue(ZorgDevicesView.newInZorg(model, withEntry, emptyMap(), emptyMap(), emptyList()).isEmpty())
        assertFalse(ZorgDevicesView.sections(model, empty).single { it.key == "candidates" }.cards.any { it.id.contains("agent") })
    }

    @Test fun agentRowsIncludeOfflineAndColourFromLiveliness() {
        val tokens = mapOf("vault/workers/towerx-grok" to true, "vault/workers/towerx-llama" to false)
        val rows = ZorgCardExtras.agentRows(model, m("towerx")) { tokens[it] }.associateBy { it.agent.id }
        assertEquals(4, rows.size)
        assertEquals(true, rows.getValue("agent-towerx-grok").alive)
        assertEquals(StatusTone.Good, rows.getValue("agent-towerx-grok").tone)
        assertEquals(StatusTone.Bad, rows.getValue("agent-towerx-llama").tone) // assimilated and gone
        assertNull(rows.getValue("agent-towerx-coding-agent").alive)
        assertTrue(rows.getValue("agent-towerx-grok").text.contains("Intelligent agent"))
        assertTrue(rows.getValue("agent-towerx-llama").text.contains("Tool worker"))
        assertTrue(ZorgCardExtras.agentsProblem(rows.values.toList()))
        assertEquals("4 agents · 1 online · 1 offline", ZorgCardExtras.agentsSummary(ZorgCardExtras.agentRows(model, m("towerx")) { tokens[it] }))

        val lat = ZorgCardExtras.agentRows(model, m("latitude")) { false }.single()
        assertEquals(StatusTone.Neutral, lat.tone) // Candidate offline is not a problem
        assertTrue(lat.text.contains("Candidate") && lat.text.contains("offline"))
        val s24 = ZorgCardExtras.agentRows(model, m("s24")) { null }.single()
        assertTrue(s24.text, s24.text.contains("not seen (vault/workers/s24-grok4)"))
    }

    @Test fun agentTokensAreWorkerTokensTheSyncAlreadyWatches() {
        assertTrue(model.agents.flatMap { it.tokenKeys }.all { it.startsWith(ZorgDevicesView.WORKERS_PREFIX) })
        assertTrue(model.workerIds.containsAll(listOf("towerx-coding-agent", "latitude-grok", "s24-grok4")))
    }

    // ---- control -----------------------------------------------------------------

    @Test fun controlPathsFromTheInstances() {
        assertEquals(4, model.controlPaths.size)
        val p = model.controlPaths.associateBy { Z.local(it.iri) }
        val s24 = p.getValue("control-s24-towerx-ssh")
        assertEquals(V + "s24", s24.from)
        assertEquals(V + "towerx", s24.target)
        assertEquals("SSH", s24.viaLocal)
        assertEquals(listOf("Administer"), s24.grantLocals)
        assertEquals("id_ed25519_nitro", s24.credentialName)
        assertFalse(s24.planned)
        val usb = p.getValue("control-towerx-towerx-power-usbserial")
        assertTrue(usb.planned)
        assertEquals("USBSerial", usb.viaLocal)
        assertNull(usb.credentialName)
        assertEquals(listOf("Observe", "Power"), p.getValue("control-note4c-towerx-power-zenohmcp").grantLocals.sorted())
        assertEquals(listOf(V + "note4c", V + "towerx"), model.controllableBy.getValue(V + "towerx-power").sorted())
    }

    @Test fun controlLinesNeverShowCredentials() {
        val tower = ZorgCardExtras.controlLines(model, m("towerx"), ::name).map { it.text }
        assertTrue(tower.toString(), tower.any { it.startsWith("controlled by S24 Ultra · SSH · Administer · key id_ed25519_nitro") })
        assertTrue(tower.any { it.startsWith("reaches ") && it.contains("USBSerial") && it.endsWith("planned") })
        assertTrue(tower.contains("Maintenance: no agent on this host declares it"))
        assertTrue(tower.none { it.contains("~/.ssh") || it.contains("BEGIN") })
        val note = ZorgCardExtras.controlLines(model, m("note4c"), ::name).map { it.text }
        assertTrue(note.any { it.startsWith("controlled by Latitude 5300 · SSH · Administer · key id_ed25519 ·") })
        val power = ZorgCardExtras.controlLines(model, m("towerx-power"), ::name)
        assertEquals(2, power.size)
        assertTrue(power.any { it.planned })
        assertFalse(power.any { it.text.startsWith("Maintenance") }) // no agents on the board
        assertTrue(ZorgCardExtras.hasControl(model, m("box")).not())
    }

    @Test fun credentialNameAndEndpointAreSanitised() {
        val p = ZorgControlPath("x", null, "a", "b", Z.ZORG + "SSH", emptyList(), "/home/pawel/.ssh/id_rsa", "ssh://pawel:secret@host:22")
        assertEquals("id_rsa", p.credentialName)
        assertEquals("ssh://pawel@host:22", p.endpointShown)
        val fp = p.copy(credentialRef = "SHA256:4WEQWQ5mk9tt2N6IKzl9Rvv2IXwImCwysOi0T03UH5U")
        assertEquals("SHA256:4WEQWQ5mk9tt…", fp.credentialName)
    }

    @Test fun maintenanceAgentsAreListed() {
        val withCap = model.copy(agents = model.agents.map { if (it.id == "agent-towerx-grok") it.copy(capabilities = listOf("Maintenance")) else it })
        val lines = ZorgCardExtras.controlLines(withCap, withCap.member("towerx")!!, ::name).map { it.text }
        assertTrue(lines.contains("Maintenance: Grok Build on TowerX"))
        assertTrue(ZorgCardExtras.controlSummary(withCap, withCap.member("towerx")!!, ::name).contains("1 with Maintenance"))
    }

    // ---- drift -------------------------------------------------------------------

    @Test fun driftFileParsesAndResolvesWorkersToAgents() {
        assertEquals(ZorgDrift.VAULT_NAME, dm.driftSource)
        assertEquals(12, dm.drift.size)
        val f = dm.drift.associateBy { Z.local(it.iri) }
        val tv = f.getValue("drift-towerx-vault-events")
        assertEquals(V + "towerx", tv.target)
        assertEquals("vault-events", tv.subjectName)
        assertEquals("0.1.0+2340fd9", tv.observed)
        assertEquals("0.1.0+b209154", tv.expected)
        assertEquals(DriftState.Behind, tv.state)
        assertTrue(tv.stateInferred)
        assertEquals(4, tv.commitsBehind)
        assertEquals(V + "worker-towerx-grok", tv.recommendedAgent)
        assertEquals("agent-towerx-grok", dm.agentFor(tv.recommendedAgent!!)!!.id)                  // worker IRI
        assertEquals("agent-towerx-grok", dm.agentFor(V + "agent-towerx-grok")!!.id)                // agent IRI
        assertEquals(DriftState.Unknown, f.getValue("drift-towerx-grok-cli").state)
        assertEquals(DriftState.Unknown, f.getValue("drift-towerx-llama-server").state) // "Informational" wins over "behind" in the label
        assertEquals(18, f.getValue("drift-towerx-ontology").commitsBehind)
        assertTrue(dm.drift.first().stale)
    }

    @Test fun staleBadgeAndDriftRows() {
        assertTrue(dm.isStale(dm.member("towerx")!!))
        assertTrue(dm.isStale(dm.member("s24")!!))
        assertFalse(dm.isStale(dm.member("note4c")!!)) // its only finding is Unknown
        assertTrue(dm.driftFor(dm.member("note4c")!!).isNotEmpty())
        assertTrue(dm.driftFor(dm.member("towerx-power")!!).isEmpty())
        val rows = ZorgCardExtras.driftRows(dm, dm.member("towerx")!!, zurich)
        val r = rows.first { Z.local(it.finding.iri) == "drift-towerx-vault-events" }
        assertEquals("vault-events · 0.1.0+2340fd9 → 0.1.0+b209154 · behind 4 commits", r.title)
        assertEquals(StatusTone.Bad, r.tone)
        assertTrue(r.details.contains("fix by Grok Build on TowerX (towerx-grok)"))
        assertTrue(r.details.contains("detected 2026-12-14 17:45 CET"))
        assertEquals("2 behind · 4 unknown", ZorgCardExtras.driftSummary(rows))
    }

    @Test fun explicitStateAndCountWin() {
        val ttl = """
            @prefix zorg: <https://pawelkat.github.io/vault-ontology/zorg#> .
            @prefix vid:  <https://pawelkat.github.io/vault-ontology/id/> .
            @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .
            vid:drift-x a zorg:DriftFinding ; zorg:driftTarget vid:agent-towerx-coding-agent ; zorg:driftSubject vid:strands-agent ;
                zorg:driftState zorg:Diverged ; zorg:commitsBehind 7 ; zorg:recommendedAgent vid:agent-towerx-grok ;
                zorg:recommendation "Behind by 2 commits" ; zorg:detectedAt "2026-12-14T16:45:00Z"^^xsd:dateTime .
        """.trimIndent()
        val g = ZorgModel.build(KotlinZorgEngine(ZorgFixtures.files() + ZorgDrift.source(ttl).file!!))
        val f = g.drift.single()
        assertEquals(DriftState.Diverged, f.state)
        assertFalse(f.stateInferred)
        assertEquals(7, f.commitsBehind)
        // A finding on an agent shows on its host card.
        assertTrue(g.isStale(g.member("towerx")!!))
        val row = ZorgCardExtras.driftRows(g, g.member("towerx")!!, zurich).single()
        assertTrue(row.details.contains("on TowerX coding agent (Strands)"))
        assertTrue(row.details.contains("fix by Grok Build on TowerX (towerx-grok)"))
    }

    @Test fun missingOrBadDriftFileIsNoError() {
        val none = ZorgDrift.source(null)
        assertNull(none.file); assertNull(none.name); assertNull(none.problem)
        assertTrue(model.drift.isEmpty())
        assertNull(model.driftSource)
        assertTrue(model.members.all { ZorgCardExtras.driftRows(model, it).isEmpty() && !model.isStale(it) })
        val bad = ZorgDrift.source("@prefix zorg: <x> . this is ( not turtle")
        assertNull(bad.file)
        assertTrue(bad.problem!!.contains("did not parse"))
    }

    @Test fun inferStateFromText() {
        assertEquals(DriftState.Behind to 4, ZorgDrift.inferState("x", "Behind by 4 commits (doorbell)."))
        assertEquals(DriftState.Behind to 60, ZorgDrift.inferState("nitro5: vault-events is 60 commits behind VaultSearch main", null))
        assertEquals(DriftState.Unknown to null, ZorgDrift.inferState("x is behind upstream", "Informational. 315 commits ahead"))
        assertEquals(DriftState.Diverged to null, ZorgDrift.inferState("local build diverged", null))
        assertEquals(DriftState.Unknown to null, ZorgDrift.inferState(null, null))
    }
}
