package com.vaulthome.app.ask

import com.vaulthome.events.QueryReply
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LlamaSwitchTest {
    private val id = "https://pawelkat.github.io/vault-ontology/id/"

    /** Caps as an agent with ontology #10 advertises them, on a made-up host (nothing here may name TowerX). */
    private fun caps(device: String = "boxa", launch: Boolean = true, modelIds: Boolean = true, serves: String = "small-q4") = """
        {"@context":"https://pawelkat.github.io/vault-ontology/context/caps-v2.jsonld","schemaVersion":2,"@graph":[
          {"@id":"$id$device-qwen","@type":"LlmChatProvider","label":"$device chat proxy",
           "comment":"Chat proxy. Live model: Small Q4. Command: llama-server -ngl 99 -c 8192 --parallel 1.",
           "hostedOn":{"@id":"$id$device","@type":"Device","deviceId":"$device"},
           "providesSkill":["VaultSkill"],
           "servesModel":"$id$device-$serves",
           "availableModel":["$id$device-small-q4","$id$device-big-27b-q2_0"],
           "endpointUrl":"https://$device.example.ts.net/v1/chat/completions","transport":"ChatProxy","scope":"Tailnet",
           "accessMode":"ReadOnly","requiresService":["LlamaServer"],"ready":true,"nCtx":8192
           ${if (launch) ""","launchCommand":"llama-server -ngl 99 -c 8192 --parallel 1 --reasoning off"""" else ""}},
          {"@id":"$id$device-small-q4","@type":"ChatModel","label":"Small Q4",${if (modelIds) "\"modelId\":\"small-q4\"," else ""}
           "hostedOn":{"@id":"$id$device","@type":"Device","deviceId":"$device"},"fileName":"Small-Q4.gguf","configuredContext":8192},
          {"@id":"$id$device-big-27b-q2_0","@type":"ChatModel","label":"Big 27B Q2_0",${if (modelIds) "\"modelId\":\"big-27b-q2_0\"," else ""}
           "hostedOn":{"@id":"$id$device","@type":"Device","deviceId":"$device"},"fileName":"Big-27B-Q2_0.gguf","configuredContext":32768}
        ]}
    """.trimIndent()

    private fun worker(workerId: String = "boxa-llama", device: String = "boxa", kind: String = "LlamaSwitch", status: String = "Idle", key: String? = null) = """
        {"@context":"https://pawelkat.github.io/vault-ontology/context/doorbell-v1.jsonld","schemaVersion":1,
         "@id":"${id}worker-$workerId","@type":"Worker","workerId":"$workerId",
         "hostedOn":{"@id":"$id$device","@type":"Device","deviceId":"$device"},
         "runnerKind":"$kind","status":"$status","requestKey":"${key ?: "vault/request/$workerId"}"}
    """.trimIndent()

    private fun target(json: String = caps(), w: String = worker()): SwitchTarget {
        val p = ProviderManifest.parse(json).getOrThrow().single()
        return LlamaSwitchJoin.forProvider(p, listOfNotNull(WorkerSnapshot.parse(w)))!!
    }

    @Before fun setUp() = LlamaSwitchMonitor.resetForTests()
    @After fun tearDown() = LlamaSwitchMonitor.resetForTests()

    // ---- caps parsing ----

    @Test fun chatModelNodesAreNotProviders() {
        val list = ProviderManifest.parse(caps()).getOrThrow()
        assertEquals(listOf("boxa-qwen"), list.map { it.id })
    }

    @Test fun parsesLiveModelAllowlistAndStructuredCommand() {
        val p = ProviderManifest.parse(caps()).getOrThrow().single()
        assertEquals("boxa-small-q4", p.servesModel)
        assertEquals(listOf("small-q4", "big-27b-q2_0"), p.availableModels.map { it.modelId })
        assertEquals("Small Q4", p.liveModel?.label)
        assertEquals(32768, p.availableModels[1].configuredContext)
        assertEquals("Big-27B-Q2_0.gguf", p.availableModels[1].fileName)
        assertEquals("llama-server -ngl 99 -c 8192 --parallel 1 --reasoning off", p.launchCommand)
    }

    @Test fun olderAgentFallsBackToCommentCommandAndIriModelIds() {
        val p = ProviderManifest.parse(caps(launch = false, modelIds = false)).getOrThrow().single()
        assertEquals("llama-server -ngl 99 -c 8192 --parallel 1", p.launchCommand)
        assertEquals(listOf("small-q4", "big-27b-q2_0"), p.availableModels.map { it.modelId })
    }

    @Test fun commandWithAPathIsNotShown() {
        assertNull(CapsModels.command("llama-server -m /home/x/m.gguf", "no command here"))
        assertNull(CapsModels.commandFromComment("Command: /usr/bin/llama-server -ngl 99."))
        assertEquals("llama-server -c 1", CapsModels.command(null, "A. Command: llama-server -c 1."))
    }

    @Test fun liveLabelFromCommentWhenNoModelNode() {
        assertEquals("Qwen3.5-9B Q5_K_M", CapsModels.liveLabelFromComment("x. Live model: Qwen3.5-9B Q5_K_M. Command: llama-server -c 1."))
        assertEquals("Qwen", CapsModels.liveLabelFromComment("Live model: Qwen."))
        assertNull(CapsModels.liveLabelFromComment("plain"))
        val doc = JSONObject(caps())
        doc.getJSONArray("@graph").remove(1)
        val p = ProviderManifest.parse(doc.toString()).getOrThrow().single()
        assertEquals("Small Q4", p.liveModel?.label)
        assertEquals("small-q4", p.liveModel?.modelId)
    }

    @Test fun unsafeModelIdsAreNotPickable() {
        assertFalse(CapsModels.modelIdOk("../x"))
        assertFalse(CapsModels.modelIdOk("Big"))
        assertFalse(CapsModels.modelIdOk("a b"))
        assertTrue(CapsModels.modelIdOk("qwen3.5-9b-q5_k_m"))
        val bad = caps().replace("\"modelId\":\"big-27b-q2_0\"", "\"modelId\":\"Big/../x\"")
        val p = ProviderManifest.parse(bad).getOrThrow().single()
        assertNull(p.availableModels[1].modelId)
    }

    @Test fun modelOnAnotherDeviceIsNotResolvedAsThisProvidersNode() {
        val doc = caps().replace("\"deviceId\":\"boxa\"},\"fileName\":\"Big", "\"deviceId\":\"other\"},\"fileName\":\"Big")
        val p = ProviderManifest.parse(doc).getOrThrow().single()
        assertEquals("boxa-big-27b-q2_0", p.availableModels[1].key)
        assertEquals("boxa", p.availableModels[1].device)
        assertNull(p.availableModels[1].fileName)
    }

    // ---- workers and join ----

    @Test fun parsesWorkerSnapshot() {
        val w = WorkerSnapshot.parse(worker())!!
        assertEquals("boxa-llama", w.workerId)
        assertEquals("boxa", w.device)
        assertTrue(w.isLlamaSwitch)
        assertEquals("Idle", w.status)
        assertEquals("vault/request/boxa-llama", w.requestKey)
    }

    @Test fun rejectsWorkerWithForeignOrWildcardRequestKey() {
        assertNull(WorkerSnapshot.parse(worker(key = "vault/request/other")))
        assertNull(WorkerSnapshot.parse(worker(key = "vault/request/**")))
        assertNull(WorkerSnapshot.parse("{\"@type\":\"DoorbellRequest\"}"))
        assertEquals("boxa-llama", WorkerSnapshot.idOfKey("vault/workers/boxa-llama"))
        assertNull(WorkerSnapshot.idOfKey("vault/workers/a/b"))
    }

    @Test fun joinsWorkerToProviderByHostedOnDevice() {
        val p = ProviderManifest.parse(caps()).getOrThrow().single()
        val ws = listOf(
            WorkerSnapshot.parse(worker("other-llama", "other"))!!,
            WorkerSnapshot.parse(worker("boxa-grok", "boxa", kind = "GrokCli"))!!,
            WorkerSnapshot.parse(worker())!!,
        )
        val t = LlamaSwitchJoin.forProvider(p, ws)!!
        assertEquals("boxa-llama", t.worker?.workerId)
        assertTrue(t.canSwitch)
        val none = LlamaSwitchJoin.forProvider(p, ws.take(2))!!
        assertNull(none.worker)
        assertFalse(none.canSwitch)
        assertEquals("llama-server -ngl 99 -c 8192 --parallel 1 --reasoning off", none.command)
    }

    @Test fun providerWithoutModelFactsHasNoPanel() {
        val p = Provider("x-qwen", "x", Provider.KIND_CHAT, "x", "", listOf(Skills.VAULT), "https://x/v1/chat/completions",
            Provider.TRANSPORT_PROXY, Provider.SCOPE_TAILNET, Provider.ACCESS_READ_ONLY, true, null, null)
        assertNull(LlamaSwitchJoin.forProvider(p, emptyList()))
    }

    // ---- doorbell request / callback ----

    @Test fun buildsApprovedSwitchRequest() {
        val w = WorkerSnapshot.parse(worker())!!
        val rid = Doorbell.requestId(1764592920000L, 0xbeef) // 2025-12-01 13:42 Zurich
        assertEquals("vh-llama-beef-20251201-1342", rid)
        val o = JSONObject(Doorbell.request(rid, w, Doorbell.switchBody("big-27b-q2_0"), approved = true))
        assertEquals("DoorbellRequest", o.getString("@type"))
        assertEquals(Doorbell.ID_BASE + rid, o.getString("@id"))
        assertEquals("vaulthome", o.getString("from"))
        assertEquals("vaulthome", o.getString("callback"))
        assertEquals("boxa-llama", o.getString("to"))
        assertEquals("Now", o.getString("mode"))
        assertEquals("PT12M", o.getString("timeout"))
        assertEquals(1, o.getInt("schemaVersion"))
        assertTrue(o.getBoolean("approved"))
        assertEquals("switch big-27b-q2_0", o.getString("body"))
    }

    @Test fun listNeverCarriesApproved() {
        val w = WorkerSnapshot.parse(worker())!!
        val o = JSONObject(Doorbell.request("r1-20261201-1200", w, "list", approved = true))
        assertFalse(o.has("approved"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun switchBodyRefusesUnsafeId() { Doorbell.switchBody("x; rm") }

    @Test fun parsesCallback() {
        val cb = Doorbell.parseCallback("""{"@type":"DoorbellCallback","id":"r1","from":"boxa-llama","status":"Rejected","reason":"quiet hours","ts":"2026-12-01T23:10:00+01:00"}""")!!
        assertEquals("Rejected", cb.status)
        assertEquals("quiet hours", cb.reason)
        assertNull(Doorbell.parseCallback("{\"@type\":\"Worker\"}"))
    }

    // ---- monitor ----

    private class Wire {
        val puts = mutableListOf<Pair<String, String>>()
        val refreshed = mutableListOf<String>()
    }

    private fun wired(sent: Boolean = true): Wire {
        val wire = Wire()
        LlamaSwitchMonitor.putter = { k, v -> wire.puts += k to v; sent }
        LlamaSwitchMonitor.querier = { _, _, _ -> listOf(QueryReply("vault/workers/boxa-llama", worker())) }
        LlamaSwitchMonitor.refreshCaps = { wire.refreshed += it }
        LlamaSwitchMonitor.clock = { 1_000_000L }
        return wire
    }

    @Test fun switchPutsOnAdvertisedKeyAndDoneRefreshesCaps() {
        val wire = wired()
        val t = target()
        val job = LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        assertEquals(SwitchJob.Phase.Waiting, job.phase)
        assertEquals("vault/request/boxa-llama", wire.puts.single().first)
        val sent = JSONObject(wire.puts.single().second)
        assertEquals("switch big-27b-q2_0", sent.getString("body"))
        assertEquals(job.id, sent.getString("id"))
        assertEquals("a switch is running", LlamaSwitchMonitor.blockedReason(t))
        LlamaSwitchMonitor.onSample(Doorbell.CALLBACK_KEY,
            """{"@type":"DoorbellCallback","id":"${job.id}","from":"boxa-llama","status":"Done","resultRef":"Agents/Results/2026-12/${job.id}.md"}""")
        val done = LlamaSwitchMonitor.state.value.jobs["boxa-llama"]!!
        assertEquals(SwitchJob.Phase.Done, done.phase)
        assertEquals(listOf("boxa"), wire.refreshed)
        assertNull(LlamaSwitchMonitor.blockedReason(t))
    }

    @Test fun callbackForAnotherRequestIsIgnored() {
        wired()
        val t = target()
        LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        LlamaSwitchMonitor.onSample(Doorbell.CALLBACK_KEY, """{"@type":"DoorbellCallback","id":"someone-else","status":"Done"}""")
        assertTrue(LlamaSwitchMonitor.state.value.jobs["boxa-llama"]!!.pending)
    }

    @Test fun quietHoursRejectionDisablesSwitchingForAWhile() {
        val wire = wired()
        val t = target()
        val job = LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        LlamaSwitchMonitor.onSample(Doorbell.CALLBACK_KEY, """{"@type":"DoorbellCallback","id":"${job.id}","status":"Rejected","reason":"quiet hours"}""")
        val j = LlamaSwitchMonitor.state.value.jobs["boxa-llama"]!!
        assertEquals(SwitchJob.Phase.Rejected, j.phase)
        assertTrue(j.line(1_000_000L, "Idle").contains("quiet hours"))
        assertNotNull(LlamaSwitchMonitor.blockedReason(t))
        val again = LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        assertEquals(SwitchJob.Phase.NotSent, again.phase)
        assertEquals(1, wire.puts.size)
        LlamaSwitchMonitor.clock = { 1_000_000L + LlamaSwitchMonitor.QUIET_COOLDOWN_MS + 1 }
        assertNull(LlamaSwitchMonitor.blockedReason(t))
    }

    @Test fun busyOrQuietWorkerStatusBlocks() {
        wired()
        val busy = target(w = worker(status = "Busy"))
        assertEquals("worker boxa-llama is busy", LlamaSwitchMonitor.blockedReason(busy))
        val quiet = target(w = worker(status = "QuietHours"))
        assertTrue(LlamaSwitchMonitor.blockedReason(quiet)!!.startsWith("quiet hours"))
    }

    @Test fun noSessionMeansNotSent() {
        val t = target()
        val job = LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        assertEquals(SwitchJob.Phase.NotSent, job.phase)
        assertEquals("Event sync is off", job.reason)
    }

    @Test fun failedPutIsReported() {
        wired(sent = false)
        val t = target()
        val job = LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        assertEquals(SwitchJob.Phase.NotSent, job.phase)
        assertTrue(job.reason!!.contains("vault/request/boxa-llama"))
    }

    @Test fun modelOutsideAdvertisedListIsNotSent() {
        val wire = wired()
        val t = target()
        val job = LlamaSwitchMonitor.requestSwitch(t, ChatModelInfo("boxa-evil", "boxa", "Evil", "evil"))
        assertEquals(SwitchJob.Phase.NotSent, job.phase)
        assertTrue(wire.puts.isEmpty())
    }

    @Test fun noCallbackTimesOutAndRefreshesCaps() {
        val wire = wired()
        val t = target()
        LlamaSwitchMonitor.requestSwitch(t, t.models[1])
        LlamaSwitchMonitor.clock = { 1_000_000L + Doorbell.TIMEOUT_MS + 61_000L }
        LlamaSwitchMonitor.tick()
        assertEquals(SwitchJob.Phase.TimedOut, LlamaSwitchMonitor.state.value.jobs["boxa-llama"]!!.phase)
        assertEquals(listOf("boxa"), wire.refreshed)
    }

    @Test fun workerTokensAndSnapshotsTrackStatus() {
        wired()
        LlamaSwitchMonitor.onToken("vault/workers/boxa-llama", true)
        assertEquals("Idle", LlamaSwitchMonitor.state.value.workers["boxa-llama"]?.status)
        LlamaSwitchMonitor.onSample("vault/workers/boxa-llama", worker(status = "Busy"))
        assertEquals("Busy", LlamaSwitchMonitor.state.value.workers["boxa-llama"]?.status)
        // A snapshot on another worker's key is not trusted.
        LlamaSwitchMonitor.onSample("vault/workers/evil", worker(status = "Idle"))
        assertEquals("Busy", LlamaSwitchMonitor.state.value.workers["boxa-llama"]?.status)
        LlamaSwitchMonitor.onToken("vault/workers/boxa-llama", false)
        assertTrue(LlamaSwitchMonitor.state.value.workers.isEmpty())
        LlamaSwitchMonitor.onToken("vault/workers/boxa-llama", true)
        LlamaSwitchMonitor.onToken(WorkerSnapshot.WILDCARD, false)
        assertTrue(LlamaSwitchMonitor.state.value.workers.isEmpty())
    }

    @Test fun confirmTextNamesHostModelAndWorker() {
        val t = target()
        assertEquals("Switch Boxa to Big 27B Q2_0?", com.vaulthome.app.ui.ModelSwitchText.title(t, t.models[1]))
        val body = com.vaulthome.app.ui.ModelSwitchText.body(t, t.models[1])
        assertTrue(body.contains("previous model is restored"))
        assertTrue(body.contains("switch big-27b-q2_0"))
        assertTrue(com.vaulthome.app.ui.ModelSwitchText.body(t, t.models[0]).contains("already loaded"))
    }
}
