package com.vaulthome.app.ask

import com.vaulthome.app.zorg.KotlinZorgEngine
import com.vaulthome.app.zorg.Z
import com.vaulthome.app.zorg.ZTriple
import com.vaulthome.app.zorg.ZorgFixtures
import com.vaulthome.app.zorg.ZorgOntologyAssets
import com.vaulthome.events.QueryReply
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The caps v3 Ask providers graph: `ask-providers.rq` (Kotlin evaluator here; Oxigraph in the debug parity test). */
class AskProviderGraphTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("caps/$name")!!.readText()
    private val towerx by lazy { res("towerx-live-20261201.json") }
    private val towerxV2 by lazy { res("towerx-live-20261201-v2.json") }
    private val nitro by lazy { res("nitro5-live-20261201.json") }
    private val coding by lazy { res("caps-v3-towerx-coding-agent.json") }

    @Before fun setUp() {
        ProviderMonitor.resetForTests()
        AskProviderGraph.instances = ZorgOntologyAssets.askInstances(ZorgFixtures::open)
    }

    @After fun tearDown() {
        ProviderMonitor.resetForTests()
        AskProviderGraph.instances = emptyList()
    }

    @Test fun capsTypesMapThroughJsonValueAndClosureIsMaterialised() {
        val ts = CapsTriples.fromJson(towerx)
        val p = Z.VID + "agent-towerx-qwen"
        assertTrue(ZTriple(p, Z.TYPE, Z.ZORG + "ChatProvider", false) in ts)
        assertTrue(ZTriple(p, Z.VAULT + "providesSkill", Z.VAULT + "VaultSkill", false) in ts)
        val inferred = TypeClosure.infer(ts + com.vaulthome.app.zorg.ZorgTriples.parse(ZorgFixtures.files()).triples)
        val types = inferred.filter { it.s == p }.map { it.o }.toSet()
        assertTrue(types.containsAll(listOf(Z.ZORG + "AskProvider", Z.INTELLIGENT_AGENT, Z.AGENT)))
        assertFalse(Z.ZORG + "ChatProvider" in types) // asserted, not re-inferred
    }

    @Test fun staticRowsComeFromTheBundledOntologyWithPriorities() {
        val rows = AskProviderGraph.staticRows().associateBy { it.workerId }
        assertEquals(setOf("nitro5-qwen", "towerx-qwen"), rows.keys)
        assertEquals(0, rows.getValue("nitro5-qwen").askPriority)
        assertEquals(10, rows.getValue("towerx-qwen").askPriority)
        assertTrue(rows.values.all { it.kind == Provider.TYPE_CHAT && !it.live })
        assertEquals("towerx", rows.getValue("towerx-qwen").device)
        assertEquals(3, rows.getValue("towerx-qwen").availableModels.size)
        assertEquals(listOf("nitro5-qwen"), AskProviderGraph.staticChatWorkerIds("nitro5"))
    }

    @Test fun liveValuesWinAndPriorityJoinsFromStatic() {
        val row = AskProviderGraph.liveRows(towerx).single()
        assertEquals(Z.VID + "agent-towerx-qwen", row.iri)
        assertEquals("towerx-qwen", row.workerId)
        assertEquals(10, row.askPriority)
        assertTrue(row.live)
        // Live advertises two models; the static entry lists three: the live set wins.
        assertEquals(2, row.availableModels.size)
        val swapped = towerx.replace(
            "\"servesModel\": \"https://pawelkat.github.io/vault-ontology/id/towerx-qwen3.5-9b-q5_k_m\"",
            "\"servesModel\": \"https://pawelkat.github.io/vault-ontology/id/towerx-bonsai-2.5-27b-q2_0\"",
        )
        assertTrue(swapped != towerx)
        assertEquals(Z.VID + "towerx-bonsai-2.5-27b-q2_0", AskProviderGraph.liveRows(swapped).single().servesModel)
        val p = ProviderManifest.forDevice(swapped, "towerx")!!.single()
        assertEquals("towerx-bonsai-2.5-27b-q2_0", p.servesModel)
        assertEquals(10, p.askPriority)
    }

    @Test fun routingOrderIsAskPriorityThenIdAndAPinStillWins() {
        val manifests = mapOf(
            "towerx" to ProviderManifest.forDevice(towerx, "towerx")!!,
            "nitro5" to ProviderManifest.forDevice(nitro, "nitro5")!!,
        )
        val all = ProviderRouting.all(manifests, registry = emptyList())
        assertEquals(listOf("nitro5-qwen", "towerx-qwen"), ProviderRouting.route(all, null).order.map { it.id })
        assertEquals(listOf("towerx-qwen", "nitro5-qwen"), ProviderRouting.route(all, "towerx-qwen").order.map { it.id })
        // Priority, not the id or a device name, decides: swap the priorities and the order follows.
        val swapped = all.map { if (it.id == "towerx-qwen") it.copy(askPriority = -1) else it }
        assertEquals(listOf("towerx-qwen", "nitro5-qwen"), ProviderRouting.route(swapped, null).order.map { it.id })
    }

    @Test fun storedExclusionsAndPinsCarryOverToWorkerIds() {
        // Values stored before caps v3 (Settings "excluded_providers" / "pinned_provider").
        val stored = AskSettings(excludedProviderIds = AskSettings.parseIds("nitro5-qwen"), pinnedProviderId = "towerx-qwen")
        val manifests = mapOf(
            "towerx" to ProviderManifest.forDevice(towerx, "towerx")!!,
            "nitro5" to ProviderManifest.forDevice(nitro, "nitro5")!!,
        )
        val all = ProviderRouting.all(manifests, stored, registry = emptyList())
        val sources = ProviderAvailability.chain(stored)
        val state = all.associate { it.id to ProviderAvailability.of(it, stored.skills, sources) }
        assertEquals(Availability.Disabled, state["nitro5-qwen"])
        val routing = ProviderRouting.route(all, stored.pinnedProviderId, stored.skills) { state[it.id] ?: Availability.Unknown }
        assertEquals(listOf("towerx-qwen"), routing.order.map { it.id })
        assertEquals(AskTarget.Remote, stored.target(ProviderRouting.remoteChatIds(all)))
        val both = AskSettings(excludedProviderIds = AskSettings.parseIds("nitro5-qwen,towerx-qwen"))
        assertEquals(AskTarget.Local, both.target(ProviderRouting.remoteChatIds(all)))
        // Without caps the bundled ontology gives the same ids.
        val offline = ProviderRouting.all(emptyMap(), both, registry = emptyList())
        assertEquals(setOf("nitro5-qwen", "towerx-qwen"), ProviderRouting.remoteChatIds(offline))
        assertEquals(setOf("nitro5-qwen"), AskSettings.migrateExcluded(null, nitroEnabled = false, towerxEnabled = true))
    }

    @Test fun v2CapsMarkTheDeviceOutdatedWithNoProviders() {
        assertNull(ProviderManifest.forDevice(towerxV2, "towerx"))
        assertEquals("caps outdated (v2) — update needed", ProviderManifest.parse(towerxV2).exceptionOrNull()!!.message)
        ProviderMonitor.querier = { sel, _, _ ->
            if (sel == ProviderManifest.key("towerx")) listOf(QueryReply(sel, towerxV2)) else emptyList()
        }
        ProviderMonitor.refresh("towerx", now = 1_000L)
        val s = ProviderMonitor.state.value
        assertEquals(mapOf("towerx" to "2"), s.outdated)
        assertFalse(s.manifests.containsKey("towerx"))
        // Not even the bundled-ontology fallback: an outdated host has no providers until it updates.
        val all = ProviderRouting.all(s.manifests, registry = emptyList(), outdated = s.outdated.keys)
        assertTrue(all.none { it.device == "towerx" })
        assertTrue(all.any { it.id == "nitro5-qwen" })
        // The host updates: v3 caps clear the marker.
        ProviderMonitor.querier = { sel, _, _ -> if (sel == ProviderManifest.key("towerx")) listOf(QueryReply(sel, towerx)) else emptyList() }
        ProviderMonitor.refresh("towerx", now = 2_000L)
        assertTrue(ProviderMonitor.state.value.outdated.isEmpty())
        assertEquals(listOf("towerx-qwen"), ProviderMonitor.state.value.manifests["towerx"]!!.map { it.id })
    }

    @Test fun codingAgentIsAnAskProviderButNotAChatBackend() {
        val list = ProviderManifest.parse(coding).getOrThrow()
        val agent = list.single { it.kind == Provider.TYPE_CODING }
        assertEquals("towerx-coding-agent", agent.id)
        assertFalse(agent.isChat)
        assertTrue(agent.isAskProvider)
        val caps = CodingAgents.parseCaps(coding).single()
        assertEquals("towerx-coding-agent", caps.workerId)
        assertEquals("towerx", caps.device)
        assertEquals(emptyList<CodingAgentCapsInfo>(), CodingAgents.parseCaps(towerxV2))
    }

    @Test fun syntheticHealthCapsUseTheOntologysWorkerId() {
        val json = CapsFromProbe.syntheticV3("nitro5", "https://nitro5.example", 4096, ready = true)
        val p = ProviderManifest.forDevice(json, "nitro5")!!.single()
        assertEquals("nitro5-qwen", p.id)
        assertEquals(0, p.askPriority)
        assertTrue(p.isChat)
    }

    @Test fun kotlinEvaluatorAgreesWithTheEngineInterface() {
        val files = AskProviderGraph.filesFor(towerx)
        val rows = KotlinZorgEngine(files).select(AskProviderQuery.QUERY)
        assertEquals(AskProviderGraph.liveRows(towerx), AskProviderQuery.fold(rows).filter { it.live })
    }

    /** No Kotlin file in the app names the removed provider classes or a host's provider id. */
    @Test fun mainSourcesHaveNoRemovedTermsOrHardcodedProviderIds() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val banned = listOf("LlmChatProvider", "EmbeddingIndexProvider", "CodingAgentProvider", "vault#Provider", "nitro5-qwen", "towerx-qwen")
        val hits = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> banned.any { it in l } }.map { (i, l) -> "${f.name}:${i + 1}: ${l.trim()}" }
        }.toList()
        assertEquals(emptyList<String>(), hits)
    }
}
