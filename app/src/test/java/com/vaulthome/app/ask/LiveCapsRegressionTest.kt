package com.vaulthome.app.ask

import com.vaulthome.events.QueryReply
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Caps captured live from the Zenoh caps wildcard on 2026-12-01 13:58 CET (TowerX agent 47e8262, Nitro). */
class LiveCapsRegressionTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("caps/$name")!!.readText()
    private val towerx by lazy { res("towerx-live-20261201.json") }
    private val nitro by lazy { res("nitro5-live-20261201.json") }

    @Before fun setUp() = ProviderMonitor.resetForTests()
    @After fun tearDown() = ProviderMonitor.resetForTests()

    @Test fun liveTowerXCapsGiveExactlyOneChatProvider() {
        val list = ProviderManifest.parse(towerx).getOrThrow()
        assertEquals(listOf("towerx-qwen"), list.map { it.id })
        val p = list.single()
        assertTrue(p.isChat)
        assertEquals("towerx-qwen3.5-9b-q5_k_m", p.servesModel)
        assertEquals(listOf("qwen3.5-9b-q5_k_m", "bonsai-2.5-27b-q2_0"), p.availableModels.map { it.modelId })
        assertEquals("Qwen3.5-9B Q5_K_M", p.liveModel?.label)
        assertEquals("llama-server -ngl 99 -c 16384 --parallel 1 --reasoning off", p.launchCommand)
    }

    @Test fun liveCapsInTheProviderListHaveNoModelRows() {
        val manifests = mapOf(
            "towerx" to ProviderManifest.forDevice(towerx, "towerx")!!,
            "nitro5" to ProviderManifest.forDevice(nitro, "nitro5")!!,
        )
        val all = ProviderRouting.all(manifests, registry = emptyList())
        assertEquals(listOf("nitro5-qwen", "s24-gemma", "towerx-qwen"), all.map { it.id }.sorted())
        assertTrue(all.none { it.kind == "ChatModel" })
        assertEquals(2, all.count { it.isChat })
    }

    @Test fun olderShapeWithoutModelFieldsStillParses() {
        val p = ProviderManifest.parse(nitro).getOrThrow().single()
        assertEquals("nitro5-qwen", p.id)
        assertEquals(null, p.servesModel)
        assertTrue(p.availableModels.isEmpty())
        // Older TowerX agent: no ChatModel nodes, no launchCommand, only the comment.
        val doc = JSONObject(towerx)
        val g = doc.getJSONArray("@graph")
        while (g.length() > 1) g.remove(1)
        g.getJSONObject(0).remove("availableModel")
        g.getJSONObject(0).remove("launchCommand")
        val old = ProviderManifest.parse(doc.toString()).getOrThrow().single()
        assertEquals("Qwen3.5-9B Q5_K_M", old.liveModel?.label)
        assertEquals("llama-server -ngl 99 -c 16384 --parallel 1 --reasoning off", old.launchCommand)
    }

    @Test fun unknownAndBrokenNodesAreIgnored() {
        val doc = JSONObject(towerx)
        val g = doc.getJSONArray("@graph")
        g.put(JSONObject().put("@id", "x").put("@type", "SomethingNew").put("hostedOn", JSONObject().put("deviceId", "towerx")))
        g.put(JSONObject().put("@type", "LlmChatProvider"))
        g.put(JSONObject().put("@id", "y").put("@type", "ChatModel"))
        g.put("not an object")
        g.put(JSONObject().put("@id", "z").put("@type", JSONObject.NULL))
        val list = ProviderManifest.parse(doc.toString()).getOrThrow()
        assertEquals(listOf("towerx-qwen"), list.map { it.id })
    }

    @Test fun malformedShapesAreErrorsNotProviders() {
        assertTrue(ProviderManifest.parse("{not json").isFailure)
        assertTrue(ProviderManifest.parse("""{"schemaVersion":1,"providers":[]}""").isFailure)
        assertTrue(ProviderManifest.parse("[]").isFailure)
        assertEquals(emptyList<Provider>(), ProviderManifest.parse("""{"schemaVersion":2}""").getOrThrow())
        assertEquals(null, ProviderManifest.forDevice(towerx.replace("\"schemaVersion\": 2", "\"schemaVersion\": 3"), "towerx"))
    }

    @Test fun malformedLiveReplyBecomesAnInlineErrorAndKeepsGoodCaps() {
        ProviderMonitor.querier = { sel, _, _ ->
            if (sel == ProviderManifest.key("towerx")) listOf(QueryReply(sel, towerx)) else emptyList()
        }
        ProviderMonitor.refresh("towerx", now = 1_000L)
        val good = ProviderMonitor.state.value
        assertEquals(listOf("towerx-qwen"), good.manifests["towerx"]!!.map { it.id })
        assertFalse(good.errors.containsKey("towerx"))

        ProviderMonitor.querier = { sel, _, _ -> listOf(QueryReply(sel, "{\"@graph\": [garbage")) }
        ProviderMonitor.refresh("towerx", now = 2_000L)
        val after = ProviderMonitor.state.value
        assertNotNull(after.errors["towerx"])
        assertFalse(after.errors["towerx"]!!.contains("@graph"))
        assertEquals(listOf("towerx-qwen"), after.manifests["towerx"]!!.map { it.id })
    }
}
