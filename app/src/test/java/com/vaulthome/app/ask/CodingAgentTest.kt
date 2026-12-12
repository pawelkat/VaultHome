package com.vaulthome.app.ask

import com.vaulthome.events.QueryReply
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Agent chat: request building, callback routing by id, sessionRef handling and result-note parsing. */
class CodingAgentTest {
    // 2026-12-12 23:40 CET
    private val now = 1_797_115_200_000L

    private fun workerJson(id: String = "towerx-coding-agent", kind: String = "StrandsAgent", status: String = "Idle") = """
        {"@context":"https://pawelkat.github.io/vault-ontology/context/doorbell-v1.jsonld","schemaVersion":1,
         "@id":"https://pawelkat.github.io/vault-ontology/id/worker-$id","@type":"Worker","workerId":"$id",
         "hostedOn":{"@id":"https://pawelkat.github.io/vault-ontology/id/towerx","@type":"Device","deviceId":"towerx"},
         "runnerKind":"$kind","status":"$status","requestKey":"vault/request/$id"}
    """.trimIndent()

    private val capsFragment = """
        {"@context":"https://pawelkat.github.io/vault-ontology/context/caps-v2.jsonld","schemaVersion":2,"@graph":[
          {"@id":"https://pawelkat.github.io/vault-ontology/id/towerx-strands-agent","@type":"CodingAgentProvider",
           "label":"Strands coding agent","hostedOn":{"@id":"https://pawelkat.github.io/vault-ontology/id/towerx","@type":"Device","deviceId":"towerx"},
           "providesSkill":["CodingAgentSkill"],"transport":"Doorbell",
           "handledByWorker":"https://pawelkat.github.io/vault-ontology/id/worker-towerx-coding-agent",
           "resumableSessions":true,"turnLimit":30,"activeSessions":0},
          {"@id":"https://pawelkat.github.io/vault-ontology/id/worker-towerx-coding-agent-runtime","@type":"WorkerSnapshot","workerId":"towerx-coding-agent"}
        ]}
    """.trimIndent()

    private val agent = AgentWorker("towerx-coding-agent", "towerx", "Idle", "vault/request/towerx-coding-agent")

    @Before fun setUp() {
        AgentChatMonitor.resetForTests()
        LlamaSwitchMonitor.resetForTests()
    }

    @After fun tearDown() {
        AgentChatMonitor.resetForTests()
        LlamaSwitchMonitor.resetForTests()
    }

    // ---- discovery ----------------------------------------------------------------------------------

    @Test fun strandsWorkerIsACodingAgentWithCapsDetails() {
        val w = WorkerSnapshot.parse(workerJson())!!
        val caps = CodingAgents.parseCaps(capsFragment)
        assertEquals(1, caps.size)
        assertEquals("towerx-coding-agent", caps[0].workerId)
        val joined = CodingAgents.join(listOf(w), caps).single()
        assertEquals("Strands coding agent", joined.title)
        assertEquals(true, joined.resumable)
        assertEquals(30, joined.turnLimit)
        assertEquals("Idle", joined.status)
    }

    @Test fun otherRunnerKindsAreNotAgentsUnlessCapsSaySo() {
        val llama = WorkerSnapshot.parse(workerJson("towerx-llama", "LlamaSwitch"))!!
        assertTrue(CodingAgents.join(listOf(llama), emptyList()).isEmpty())
        // A new runner kind is found through caps (handledByWorker), not by name.
        val other = WorkerSnapshot.parse(workerJson("towerx-coding-agent", "SomeFutureAgent", "Busy"))!!
        val j = CodingAgents.join(listOf(other), CodingAgents.parseCaps(capsFragment)).single()
        assertTrue(j.busy)
        // No caps and an unknown kind: not offered.
        assertTrue(CodingAgents.join(listOf(other), emptyList()).isEmpty())
    }

    // ---- request building -------------------------------------------------------------------------

    @Test fun requestIsApprovedFromVaulthomeWithPromptBody() {
        val id = AgentRequest.newId(now, 0x0badcafe)
        assertTrue(id, Regex("^vh-agent-0badcafe-\\d{8}-\\d{4}$").matches(id))
        val o = JSONObject(AgentRequest.build(id, "towerx-coding-agent", "  write primes.py  ", null))
        assertEquals("DoorbellRequest", o.getString("@type"))
        assertEquals(Doorbell.CONTEXT, o.getString("@context"))
        assertEquals(1, o.getInt("schemaVersion"))
        assertEquals(Doorbell.ID_BASE + id, o.getString("@id"))
        assertEquals(id, o.getString("id"))
        assertEquals("vaulthome", o.getString("from"))
        assertEquals("vaulthome", o.getString("callback"))
        assertEquals("towerx-coding-agent", o.getString("to"))
        assertEquals("Now", o.getString("mode"))
        assertEquals("PT15M", o.getString("timeout"))
        assertEquals(true, o.getBoolean("approved"))
        assertEquals("write primes.py", o.getString("body"))
        assertFalse(o.has("sessionRef"))
        // Only keys of the doorbell request schema (additionalProperties: false).
        val allowed = setOf("@context", "schemaVersion", "@id", "@type", "id", "from", "to", "mode", "timeout", "callback", "approved", "body", "sessionRef")
        assertTrue(o.keys().asSequence().all { it in allowed })
    }

    @Test fun sessionRefIsSentOnlyWhenValid() {
        val id = AgentRequest.newId(now, 1)
        assertEquals("vh-agent-00000001-20261212-2340", id)
        assertEquals("s-1", JSONObject(AgentRequest.build(id, "w", "go on", "s-1")).getString("sessionRef"))
        assertFalse(JSONObject(AgentRequest.build(id, "w", "go on", "Bad Ref")).has("sessionRef"))
        assertFalse(JSONObject(AgentRequest.build(id, "w", "go on", "")).has("sessionRef"))
    }

    @Test fun sessionIdForMatchesTheWorkerRule() {
        assertEquals("vh-agent-0badcafe-20261212-2340", AgentRequest.sessionIdFor("vh-agent-0badcafe-20261212-2340"))
        assertEquals("koder-code-test-1", AgentRequest.sessionIdFor("Koder.Code test-1"))
        assertEquals(64, AgentRequest.sessionIdFor("a".repeat(100)).length)
    }

    @Test fun sendPutsOnTheWorkerRequestKeyAndRefusesASecondTurn() {
        val puts = mutableListOf<Pair<String, String>>()
        AgentChatMonitor.putter = { k, v -> puts += k to v; true }
        AgentChatMonitor.clock = { now }
        val job = AgentChatMonitor.send(agent, "hello", "s-1")
        assertTrue(job.pending)
        assertEquals("vault/request/towerx-coding-agent", puts.single().first)
        assertEquals("s-1", JSONObject(puts.single().second).getString("sessionRef"))
        val second = AgentChatMonitor.send(agent, "again", null)
        assertEquals(AgentJob.Phase.NotSent, second.phase)
        assertEquals(1, puts.size)
    }

    @Test fun sendWithoutSessionIsNotSent() {
        val job = AgentChatMonitor.send(agent, "hello", null)
        assertEquals(AgentJob.Phase.NotSent, job.phase)
        assertEquals("Event sync is off", job.reason)
    }

    // ---- progress and callbacks -----------------------------------------------------------------------

    private fun progress(id: String, seq: Int, state: String, extra: String = "") =
        """{"@type":"AgentProgress","schemaVersion":1,"id":"$id","worker":"towerx-coding-agent","seq":$seq,"state":"$state","ts":"2026-12-12T22:40:05Z","sessionId":"${AgentRequest.sessionIdFor(id)}","resumed":false$extra}"""

    @Test fun progressStepsAndAnswerThenCallbackEndTheTurn() {
        AgentChatMonitor.putter = { _, _ -> true }
        AgentChatMonitor.clock = { now }
        val job = AgentChatMonitor.send(agent, "write primes.py", null)
        val key = AgentRequest.progressKey("towerx-coding-agent", job.id)
        DoorbellSamples.onSample(key, progress(job.id, 1, "Accepted", ""","from":"vaulthome","waiting":0"""))
        DoorbellSamples.onSample(key, progress(job.id, 2, "ToolCall", ""","tool":"write""""))
        DoorbellSamples.onSample(key, progress(job.id, 3, "ToolResult", ""","tool":"write","toolStatus":"success""""))
        DoorbellSamples.onSample(key, progress(job.id, 3, "ToolResult", ""","tool":"write","toolStatus":"success"""")) // duplicate seq
        DoorbellSamples.onSample(key, progress(job.id, 4, "ToolCall", ""","tool":"shell""""))
        val mid = AgentChatMonitor.job(job.id)!!
        assertEquals(listOf("Accepted", "→ write", "✓ write", "→ shell"), mid.steps)
        assertEquals(AgentJob.Phase.Running, mid.phase)
        DoorbellSamples.onSample(key, progress(job.id, 5, "Done", ""","answer":"639","stopReason":"end_turn","turns":3,"resultRef":"Agents/Results/2026-12/${job.id}.md""""))
        DoorbellSamples.onSample(Doorbell.CALLBACK_KEY, callback(job.id, "Done", resultRef = "Agents/Results/2026-12/${job.id}.md"))
        val done = AgentChatMonitor.job(job.id)!!
        assertEquals(AgentJob.Phase.Done, done.phase)
        assertEquals("639", done.answer)
        assertEquals(job.id, done.nextSessionRef)
    }

    private fun callback(id: String, status: String, reason: String? = null, resultRef: String? = null) = JSONObject()
        .put("@context", Doorbell.CONTEXT).put("schemaVersion", 1).put("@id", Doorbell.ID_BASE + "callback-" + id)
        .put("@type", "DoorbellCallback").put("id", id).put("from", "towerx-coding-agent").put("status", status)
        .apply { reason?.let { put("reason", it) }; resultRef?.let { put("resultRef", it) } }
        .put("ts", "2026-12-12T22:41:00Z").toString()

    @Test fun callbacksAreRoutedByRequestId() {
        assertEquals(DoorbellRouter.Target.Agent, DoorbellRouter.route("x", { it == "x" }, { false }))
        assertEquals(DoorbellRouter.Target.Llama, DoorbellRouter.route("y", { false }, { it == "y" }))
        assertEquals(DoorbellRouter.Target.Agent, DoorbellRouter.route("vh-agent-1-20261212-2340", { false }, { false }))
        assertEquals(DoorbellRouter.Target.Llama, DoorbellRouter.route("vh-llama-1234-20261212-2340", { false }, { false }))
        assertEquals(DoorbellRouter.Target.None, DoorbellRouter.route("koder-x", { false }, { false }))
    }

    @Test fun aModelSwitchCallbackDoesNotTouchTheAgentChat() {
        AgentChatMonitor.putter = { _, _ -> true }
        val job = AgentChatMonitor.send(agent, "q", null)
        DoorbellSamples.onSample(Doorbell.CALLBACK_KEY, callback("vh-llama-1234-20261212-2340", "Done"))
        assertEquals(AgentJob.Phase.Waiting, AgentChatMonitor.job(job.id)!!.phase)
        DoorbellSamples.onSample(Doorbell.CALLBACK_KEY, callback(job.id, "Rejected", reason = "worker is busy"))
        val j = AgentChatMonitor.job(job.id)!!
        assertEquals(AgentJob.Phase.Failed, j.phase)
        assertEquals("worker is busy", j.reason)
        assertNull(j.nextSessionRef)
        // Progress for a request this phone did not send is ignored.
        DoorbellSamples.onSample(AgentRequest.progressKey("towerx-coding-agent", "other"), progress("other", 1, "Accepted"))
        assertNull(AgentChatMonitor.job("other"))
    }

    @Test fun missedProgressIsFetchedFromTheQueryableThenTheResultNote() {
        AgentChatMonitor.putter = { _, _ -> true }
        AgentChatMonitor.clock = { now }
        val job = AgentChatMonitor.send(agent, "q", null)
        // The progress queryable no longer has the job; the synced result note does.
        var asked: String? = null
        AgentChatMonitor.querier = { sel, _, _ -> asked = sel; emptyList() }
        val rel = AgentResultNote.path(job.id, now)
        assertEquals("Agents/Results/2026-12/${job.id}.md", rel)
        AgentChatMonitor.resultReader = { path -> if (path == rel) note(job.id, "Done", "the answer") else null }
        DoorbellSamples.onSample(Doorbell.CALLBACK_KEY, callback(job.id, "Done", resultRef = rel))
        assertEquals("vault/progress/towerx-coding-agent/${job.id}", asked)
        val j = AgentChatMonitor.job(job.id)!!
        assertEquals(AgentJob.Phase.Done, j.phase)
        assertEquals("the answer", j.answer)
        assertEquals("sess-1", j.nextSessionRef)
    }

    @Test fun queryableCatchUpGivesTheAnswer() {
        AgentChatMonitor.putter = { _, _ -> true }
        val job = AgentChatMonitor.send(agent, "q", null)
        val key = AgentRequest.progressKey("towerx-coding-agent", job.id)
        AgentChatMonitor.querier = { _, _, _ -> listOf(QueryReply(key, progress(job.id, 9, "Done", ""","answer":"from the queryable""""))) }
        DoorbellSamples.onSample(Doorbell.CALLBACK_KEY, callback(job.id, "Done"))
        assertEquals("from the queryable", AgentChatMonitor.job(job.id)!!.answer)
        assertEquals(AgentJob.Phase.Done, AgentChatMonitor.job(job.id)!!.phase)
    }

    @Test fun restartRecoveryReadsTheResultNote() {
        val sent = AgentJob(AgentRequest.newId(now, 7), "towerx-coding-agent", "towerx", "q", "s-1", now)
        AgentChatMonitor.resultReader = { note(sent.id, "Blocked", "partial", reason = "turn limit reached") }
        AgentChatMonitor.recover(sent)
        val j = AgentChatMonitor.job(sent.id)!!
        assertEquals(AgentJob.Phase.Failed, j.phase)
        assertEquals("Blocked", j.status)
        assertEquals("partial", j.answer)
        assertEquals("sess-1", j.nextSessionRef)
    }

    @Test fun inProgressNoteKeepsWaitingAndTimeoutEnds() {
        var t = now
        AgentChatMonitor.clock = { t }
        AgentChatMonitor.putter = { _, _ -> true }
        AgentChatMonitor.resultReader = { _ -> note("x", "InProgress", "") }
        val job = AgentChatMonitor.send(agent, "q", null)
        AgentChatMonitor.tick()
        assertTrue(AgentChatMonitor.job(job.id)!!.pending)
        t = now + AgentRequest.TIMEOUT_MS + 61_000
        AgentChatMonitor.tick()
        val j = AgentChatMonitor.job(job.id)!!
        assertEquals(AgentJob.Phase.Failed, j.phase)
        assertEquals("Timeout", j.status)
    }

    // ---- result notes ------------------------------------------------------------------------------------

    /** Same layout as strands-agent render_result_note. */
    private fun note(id: String, status: String, answer: String, reason: String? = null) = buildString {
        append("---\n")
        append("id: \"").append(id).append("\"\n")
        append("from: \"vaulthome\"\nto: \"towerx-coding-agent\"\nworker: \"towerx-coding-agent\"\n")
        append("status: \"").append(status).append("\"\n")
        append("ts: \"2026-12-12T22:41:00Z\"\nagent_session: \"sess-1\"\n")
        reason?.let { append("reason: \"").append(it).append("\"\n") }
        append("body: \"line one\\nline \\\"two\\\"\"\n")
        append("---\n\n").append(answer).append('\n')
    }

    @Test fun resultNoteParsing() {
        val n = AgentResultNote.parse(note("vh-agent-1", "Done", "## Result\n\n2 3 5 7\n639"))!!
        assertEquals("vh-agent-1", n.id)
        assertEquals("Done", n.status)
        assertEquals("sess-1", n.agentSession)
        assertEquals("## Result\n\n2 3 5 7\n639", n.answer)
        assertNull(AgentResultNote.parse("# no frontmatter"))
        // A month from the id suffix, else the Zurich month of now.
        assertEquals("Agents/Results/2026-11/a-20261130-2359.md", AgentResultNote.path("a-20261130-2359", now))
        assertEquals("Agents/Results/2026-12/plain.md", AgentResultNote.path("plain", now))
    }

    @Test fun resultNoteForAnotherIdIsIgnored() {
        val job = AgentJob("mine", "w", "d", "q", null, now)
        val other = AgentResultNote.parse(note("theirs", "Done", "x"))!!
        assertEquals(job, AgentJobs.applyResultNote(job, other, now))
    }

    // ---- sessionRef in the Ask thread ---------------------------------------------------------------------

    @Test fun sessionRefFollowsTheThreadAndTheWorker() {
        val turn = AskTurn("q", AskOutcome.Agent("a", "towerx-coding-agent", "towerx", "Done", "r1"))
        var doc = AskSessions.append(AskSessionsDoc(), turn, now) { "s1" }
        assertNull(AskSessions.agentRef(doc, "towerx-coding-agent"))
        doc = AskSessions.setAgent(doc, "s1", "towerx-coding-agent", "sess-1")
        assertEquals("sess-1", AskSessions.agentRef(doc, "towerx-coding-agent"))
        // Another worker never gets this worker's session.
        assertNull(AskSessions.agentRef(doc, "nitro5-coding-agent"))
        // A failed turn (null ref) keeps it; a rejected unknown session clears it.
        doc = AskSessions.setAgent(doc, "s1", "towerx-coding-agent", null)
        assertEquals("sess-1", AskSessions.agentRef(doc, "towerx-coding-agent"))
        doc = AskSessions.setAgent(doc, "s1", "towerx-coding-agent", null, clear = true)
        assertNull(AskSessions.agentRef(doc, "towerx-coding-agent"))
        // New chat: nothing active, so no sessionRef.
        doc = AskSessions.setAgent(doc, "s1", "towerx-coding-agent", "sess-2")
        assertNull(AskSessions.agentRef(AskSessions.startNew(doc), "towerx-coding-agent"))
        // Survives the JSON store.
        val back = AskSessionCodec.decode(AskSessionCodec.encode(doc))
        assertEquals("sess-2", AskSessions.agentRef(back, "towerx-coding-agent"))
        assertEquals(turn.outcome, back.active!!.turns.single().outcome)
    }

    @Test fun sessionUpdateRules() {
        val base = AgentJob("vh-agent-1-20261212-2340", "w", "d", "q", null, now)
        assertEquals("vh-agent-1-20261212-2340" to false, AgentOutcomes.sessionUpdate(base.copy(phase = AgentJob.Phase.Done)))
        assertEquals("s-9" to false, AgentOutcomes.sessionUpdate(base.copy(phase = AgentJob.Phase.Done, sessionId = "s-9")))
        assertEquals(null to true, AgentOutcomes.sessionUpdate(base.copy(phase = AgentJob.Phase.Failed, status = "Rejected", reason = "unknown session")))
        assertEquals(null to false, AgentOutcomes.sessionUpdate(base.copy(phase = AgentJob.Phase.Failed, status = "Error", reason = "agent run failed")))
        val o = AgentOutcomes.of(base.copy(phase = AgentJob.Phase.Failed, status = "Rejected", reason = "worker is busy"))
        assertEquals("Rejected", o.status)
        assertFalse(o.ok)
    }

    @Test fun pendingTurnSurvivesARestart() {
        val j = AgentJob("vh-agent-1-20261212-2340", "towerx-coding-agent", "towerx", "q", "s-1", now)
        val p = AgentPendingCodec.decode(AgentPendingCodec.encode(j, "s1"))!!
        assertEquals(j, p.job)
        assertEquals("s1", p.askSessionId)
        assertNull(AgentPendingCodec.decode("{}"))
        assertNull(AgentPendingCodec.decode(null))
    }

    // ---- labels ------------------------------------------------------------------------------------------

    @Test fun agentLabelsComeFromTheWorker() {
        val ok = AskOutcome.Agent("**done**", "towerx-coding-agent", "towerx", "Done", "r1")
        assertEquals("towerx-coding-agent", AskMarkdown.sourceLabel(ok))
        assertTrue(AskMarkdown.format("q", ok).contains("**done**"))
        val bad = AskOutcome.Agent("", "towerx-coding-agent", "towerx", "Rejected", "r2", reason = "worker is busy")
        assertEquals("towerx-coding-agent · Rejected", AskMarkdown.sourceLabel(bad))
        assertTrue(AskMarkdown.format("q", bad).contains("Rejected: worker is busy"))
        assertEquals("Agent · Strands coding agent · Idle", AskBadge.agentLabel("towerx-coding-agent", agent.copy(label = "Strands coding agent")))
        assertEquals("Agent · towerx-coding-agent · offline", AskBadge.agentLabel("towerx-coding-agent", null))
        val pending = AgentJob("r3", "towerx-coding-agent", "towerx", "do it", null, now, steps = listOf("→ write"))
        assertEquals("Asking towerx-coding-agent…", AskMarkdown.agentPhaseText(pending))
        assertTrue(AskMarkdown.agentPending(pending, now + 5_000).contains("→ write"))
    }

    @Test fun phaseTextNamesTheProviderOrStaysGeneric() {
        assertEquals("Checking TowerX…", AskMarkdown.phaseText(AskPhase.CheckingNitro, "TowerX"))
        assertEquals("Asking Nitro 5… can take a minute", AskMarkdown.phaseText(AskPhase.AskingNitro, "Nitro 5"))
        assertEquals("Checking providers…", AskMarkdown.phaseText(AskPhase.CheckingNitro))
        assertEquals("Asking… can take a minute", AskMarkdown.phaseText(AskPhase.AskingNitro, null))
    }

    @Test fun hostLabelComesFromTheDeviceRegistry() {
        val raw = javaClass.classLoader!!.getResource("caps/towerx-live-20261201.json")!!.readText()
        val manifest = ProviderManifest.parse(raw).getOrThrow()
        assertEquals("towerx", manifest.first { it.isChat }.hostLabel)
        val all = ProviderRouting.all(mapOf("towerx" to manifest))
        assertEquals("TowerX", all.first { it.device == "towerx" && it.isChat }.hostLabel)
        assertEquals("Nitro 5", all.first { it.device == "nitro5" && it.isChat }.hostLabel)
    }
}
