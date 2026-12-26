package com.vaulthome.app.ask

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Conversational chat with a doorbell coding-agent worker (strands-agent serve, runnerKind StrandsAgent).
 * Wire formats follow pawelkat/strands-agent 116db5d (README "Doorbell worker (Phase 3)", src/doorbell.rs,
 * src/serve.rs) and vault-ontology 5e9ffcd (request schema with the optional sessionRef):
 *
 *  - request  vault/request/<worker>: DoorbellRequest, from = callback = vaulthome, approved true,
 *    body = the prompt, optional sessionRef (a session id this worker started) to continue a conversation;
 *  - progress vault/progress/<worker>/<id>: AgentProgress (state, sessionId, tool, toolStatus, answer, ...);
 *    since strands-agent PR #6 also an optional ToolCall "detail" (file, query, skill), a "Text" state with the
 *    model's interim "text", and "changedFiles" on Done/Blocked; older workers send none of these;
 *    a queryable on vault/progress/<worker>/(any id) answers the latest message per recent job;
 *  - callback vault/callback/vaulthome: DoorbellCallback (status, reason, resultRef), no answer text;
 *  - result note Agents/Results/YYYY-MM/<id>.md: flat key: "json string" frontmatter (agent_session)
 *    plus the answer as the markdown body.
 */
data class AgentWorker(
    val workerId: String,
    val device: String,
    /** Idle / Busy, null when unknown. */
    val status: String?,
    val requestKey: String,
    /** Provider label from caps (the CodingAgent node label), else null. */
    val label: String? = null,
    /** Caps resumableSessions; null when no caps were seen. */
    val resumable: Boolean? = null,
    val turnLimit: Int? = null,
) {
    val busy: Boolean get() = status == "Busy"
    val title: String get() = label ?: workerId
}

/** A caps v3 CodingAgent node (zorg:CodingAgent, an Ask provider), found through the Ask providers graph. */
data class CodingAgentCapsInfo(
    val providerId: String,
    val device: String,
    val label: String?,
    val workerId: String,
    val resumable: Boolean?,
    val turnLimit: Int?,
)

object CodingAgents {
    /** Runner kinds that are conversational coding agents (strands-agent serve). */
    val RUNNER_KINDS = setOf("StrandsAgent")
    const val SKILL = "CodingAgentSkill"

    /**
     * Every coding agent in a caps v3 document: the Ask providers graph rows of kind [Provider.TYPE_CODING]. The worker
     * id is the node's handledByWorker (`id/worker-<id>`), else the row's (`vid:agent-<workerId>`). A v2 document gives none.
     */
    fun parseCaps(json: String): List<CodingAgentCapsInfo> = runCatching {
        val root = JSONObject(json)
        if (root.optInt("schemaVersion", -1) != ProviderManifest.SCHEMA) return emptyList()
        val arr = root.optJSONArray("@graph") ?: JSONArray()
        val byIri = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.associateBy { CapsTriples.idIri(it.optString("@id")) }
        AskProviderGraph.liveRows(json).filter { it.kind == Provider.TYPE_CODING }.mapNotNull { r -> capsNode(r, byIri[r.iri] ?: JSONObject()) }
    }.getOrDefault(emptyList())

    private fun capsNode(r: AskProviderRow, o: JSONObject): CodingAgentCapsInfo? {
        val handled = ProviderManifest.localName(o.optString("handledByWorker")).removePrefix("worker-").takeIf { it.isNotBlank() }
        val worker = (handled ?: r.workerId).takeIf(WorkerSnapshot::slugOk) ?: return null
        val device = r.device.takeIf(WorkerSnapshot::slugOk) ?: return null
        return CodingAgentCapsInfo(
            providerId = ProviderManifest.localName(r.iri),
            device = device,
            label = r.label,
            workerId = worker,
            resumable = if (o.has("resumableSessions")) o.optBoolean("resumableSessions") else null,
            turnLimit = o.optInt("turnLimit", 0).takeIf { it > 0 },
        )
    }

    /**
     * Coding-agent workers: a live worker snapshot whose runnerKind is a coding agent, or one that a caps document
     * names as the handledByWorker of a CodingAgent on the same device. Sorted by worker id.
     */
    fun join(workers: Collection<WorkerSnapshot>, caps: Collection<CodingAgentCapsInfo>): List<AgentWorker> =
        workers.mapNotNull { w ->
            val c = caps.firstOrNull { it.workerId == w.workerId && it.device == w.device }
            if (w.runnerKind !in RUNNER_KINDS && c == null) return@mapNotNull null
            AgentWorker(w.workerId, w.device, w.status, w.requestKey, c?.label, c?.resumable, c?.turnLimit)
        }.sortedBy { it.workerId }
}

/** Builds agent requests (unit-tested; no transport). */
object AgentRequest {
    /** strands-agent doorbell.default_timeout_secs is 1800 and also the cap; ask for 15 minutes per turn. */
    const val TIMEOUT = "PT15M"
    const val TIMEOUT_MS = 15 * 60_000L
    const val PREFIX = "vh-agent-"
    private val ZURICH: ZoneId = ZoneId.of("Europe/Zurich")
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
    private val SESSION = Regex("^[a-z0-9_-]{1,64}$")
    private val KEY_SAFE = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}$")

    /**
     * vh-agent-<8 hex>-YYYYMMDD-HHMM (Zurich): a fresh, key-safe id per turn; the worker files the result note by
     * the date suffix, so the app knows the path without asking.
     */
    fun newId(nowMs: Long, rand: Int): String {
        val t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZURICH)
        return "%s%08x-%s".format(PREFIX, rand, STAMP.format(t))
    }

    fun idOk(id: String): Boolean = KEY_SAFE.matches(id)

    /** strands-agent session_id_ok: lowercase letters, digits, '-', '_', at most 64. */
    fun sessionRefOk(ref: String?): Boolean = ref != null && SESSION.matches(ref)

    /** strands-agent session_id_for: the session a new request starts (request id, lowercased, others as '-'). */
    fun sessionIdFor(requestId: String): String {
        val id = requestId.map { ch ->
            val c = ch.lowercaseChar()
            if (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-') c else '-'
        }.joinToString("").take(64)
        return id.ifEmpty { "session" }
    }

    /** The DoorbellRequest JSON. Always approved true; [sessionRef] only when it is a valid session id. */
    fun build(id: String, workerId: String, prompt: String, sessionRef: String?): String {
        require(idOk(id)) { "unsafe request id" }
        require(WorkerSnapshot.slugOk(workerId)) { "unsafe worker id" }
        val body = prompt.trim()
        require(body.isNotEmpty()) { "empty prompt" }
        val o = JSONObject()
            .put("@context", Doorbell.CONTEXT)
            .put("schemaVersion", 1)
            .put("@id", Doorbell.ID_BASE + id)
            .put("@type", "DoorbellRequest")
            .put("id", id)
            .put("from", Doorbell.SENDER)
            .put("to", workerId)
            .put("mode", "Now")
            .put("timeout", TIMEOUT)
            .put("callback", Doorbell.SENDER)
            .put("approved", true)
        if (sessionRefOk(sessionRef)) o.put("sessionRef", sessionRef)
        o.put("body", body)
        return o.toString()
    }

    fun progressKey(workerId: String, id: String) = "vault/progress/$workerId/$id"
    const val PROGRESS_WILDCARD = "vault/progress/**"

    /** (workerId, requestId) of a progress key, or null. */
    fun progressKeyParts(key: String): Pair<String, String>? {
        val parts = key.split('/')
        if (parts.size != 4 || parts[0] != "vault" || parts[1] != "progress") return null
        return parts[2] to parts[3]
    }
}

/** One AgentProgress message (strands-agent serve). */
data class AgentProgress(
    val id: String,
    val worker: String?,
    val seq: Long,
    val state: String,
    val sessionId: String? = null,
    val resumed: Boolean? = null,
    val tool: String? = null,
    val toolStatus: String? = null,
    val turn: Int? = null,
    val answer: String? = null,
    val answerTruncated: Boolean = false,
    val reason: String? = null,
    val resultRef: String? = null,
    /** ToolCall: short safe description (file path, search query, skill name); null from older workers. */
    val detail: String? = null,
    /** Text state: what the model wrote alongside its tool calls. */
    val text: String? = null,
    /** Done / Blocked: files the run wrote or edited (vault-relative paths). */
    val changedFiles: List<String> = emptyList(),
) {
    val terminal: Boolean get() = state in TERMINAL

    /** One line for the live step list; null for states that add nothing. */
    fun stepLine(): String? = when (state) {
        "Accepted" -> "Accepted" + (if (resumed == true) " · continuing the session" else "")
        "Running" -> "Running"
        "Turn" -> turn?.let { "Turn $it" }
        "ToolCall" -> tool?.let { t -> detail?.let { describeTool(t, it) } ?: "→ $t" }
        "ToolResult" -> tool?.let { "✓ $it" + (toolStatus?.takeIf { s -> s != "success" }?.let { s -> " ($s)" } ?: "") }
        "Text" -> text?.trim()?.ifBlank { null }?.let { "💬 $it" }
        "Done" -> if (changedFiles.isEmpty()) "Done" else "Done · changed " + changedFiles.joinToString(", ") { fileName(it) }
        "Blocked" -> "Stopped: " + (reason ?: "turn limit reached")
        else -> state + (reason?.let { ": $it" } ?: "")
    }

    companion object {
        val TERMINAL = setOf("Done", "Blocked", "Error", "Timeout", "Rejected", "Offline", "Expired")

        private fun fileName(path: String) = path.substringAfterLast('/').ifBlank { path }

        /** "Reading Ski boots.md", "Searching “gripwalk”", "Using skill vault-edit", ... */
        fun describeTool(tool: String, detail: String): String = when (tool) {
            "read" -> "Reading ${fileName(detail)}"
            "write" -> "Writing ${fileName(detail)}"
            "edit" -> "Editing ${fileName(detail)}"
            "skills" -> "Using skill $detail"
            "shell" -> "Running $detail"
            else -> "Searching “$detail”"
        }

        fun parse(json: String): AgentProgress? = runCatching {
            val o = JSONObject(json)
            if (ProviderManifest.localName(o.optString("@type")) != "AgentProgress") return null
            val id = o.optString("id").ifBlank { return null }
            val state = o.optString("state").ifBlank { return null }
            fun s(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k).ifBlank { null } else null
            AgentProgress(
                id = id, worker = s("worker"), seq = o.optLong("seq", 0), state = state,
                sessionId = s("sessionId"), resumed = if (o.has("resumed")) o.optBoolean("resumed") else null,
                tool = s("tool"), toolStatus = s("toolStatus"), turn = if (o.has("turn")) o.optInt("turn") else null,
                answer = if (o.has("answer") && !o.isNull("answer")) o.optString("answer") else null,
                answerTruncated = o.optBoolean("answerTruncated", false), reason = s("reason"), resultRef = s("resultRef"),
                detail = s("detail"), text = s("text"),
                changedFiles = o.optJSONArray("changedFiles")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).ifBlank { null } } }.orEmpty(),
            )
        }.getOrNull()
    }
}

/** A result note Agents/Results/YYYY-MM/<id>.md written by strands-agent serve. */
data class AgentResultNote(
    val id: String?,
    val status: String?,
    val agentSession: String?,
    val reason: String?,
    val answer: String,
) {
    companion object {
        private val ZURICH: ZoneId = ZoneId.of("Europe/Zurich")
        private val ID_DATE = Regex("-(\\d{4})(\\d{2})(\\d{2})-(\\d{4})$")

        /** strands-agent result_rel: month from an id ending in -YYYYMMDD-HHMM, else the current Zurich month. */
        fun path(id: String, nowMs: Long): String {
            val m = ID_DATE.find(id)
            val ym = m?.let { r ->
                val (y, mo, d) = r.destructured
                runCatching { java.time.LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull()?.let { "%04d-%02d".format(it.year, it.monthValue) }
            } ?: ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZURICH).let { "%04d-%02d".format(it.year, it.monthValue) }
            return "Agents/Results/$ym/$id.md"
        }

        /** Flat key: "json string" frontmatter (strands-agent render_result_note), then the answer. Null if not one. */
        fun parse(text: String): AgentResultNote? {
            val t = text.replace("\r\n", "\n")
            if (!t.startsWith("---\n")) return null
            val rest = t.removePrefix("---\n")
            val end = rest.indexOf("\n---\n").takeIf { it >= 0 } ?: return null
            val fields = HashMap<String, String>()
            for (line in rest.substring(0, end).lines()) {
                val i = line.indexOf(": ")
                if (i <= 0) continue
                val raw = line.substring(i + 2).trim()
                val v = if (raw.startsWith("\"")) runCatching { JSONArray("[$raw]").getString(0) }.getOrNull() else raw
                if (v != null) fields[line.substring(0, i).trim()] = v
            }
            val answer = rest.substring(end + "\n---\n".length).trim('\n')
            val session = fields["sessionRef"] ?: fields["agent_session"] ?: fields["grok_session"]
            return AgentResultNote(fields["id"], fields["status"], session, fields["reason"], answer)
        }
    }
}

/** One agent turn this phone sent. */
data class AgentJob(
    val id: String,
    val workerId: String,
    val device: String,
    val prompt: String,
    val sessionRef: String?,
    val startedMs: Long,
    val phase: Phase = Phase.Waiting,
    val steps: List<String> = emptyList(),
    /** True once the worker sent a ToolCall with a detail (strands-agent PR #6+): Turn and ✓ lines are then hidden. */
    val detailedSteps: Boolean = false,
    val lastSeq: Long = 0,
    val sessionId: String? = null,
    val answer: String? = null,
    val answerTruncated: Boolean = false,
    val status: String? = null,
    val reason: String? = null,
    val resultRef: String? = null,
    val updatedMs: Long = startedMs,
) {
    enum class Phase(val terminal: Boolean) {
        Waiting(false), Running(false),
        /** Callback arrived but the answer is still being fetched (progress query, then the result note). */
        Fetching(false),
        Done(true), Failed(true), NotSent(true),
    }

    val pending: Boolean get() = !phase.terminal

    /**
     * Session to send on the next turn: what the worker reported, else the one it resumed, else (after Done) the one
     * this request started by the worker's naming rule. Null after a failure with nothing known.
     */
    val nextSessionRef: String? get() = sessionId?.takeIf(AgentRequest::sessionRefOk)
        ?: sessionRef?.takeIf(AgentRequest::sessionRefOk)
        ?: AgentRequest.sessionIdFor(id).takeIf { phase == Phase.Done }
}

/** Pure state transitions for [AgentJob] (unit-tested). */
object AgentJobs {
    const val MAX_STEPS = 40
    private val TURN_LINE = Regex("^Turn \\d+$")
    private val REPEAT = Regex("^(.*) ×(\\d+)$")

    /** Appends [line], or turns a run of the same line into one "line ×n". */
    fun appendCollapsed(steps: List<String>, line: String): List<String> {
        val last = steps.lastOrNull() ?: return listOf(line)
        val m = REPEAT.find(last)
        val (lastBase, n) = if (m != null) m.groupValues[1] to m.groupValues[2].toInt() else last to 1
        return if (lastBase == line) steps.dropLast(1) + "$line ×${n + 1}" else steps + line
    }

    fun applyProgress(job: AgentJob, p: AgentProgress, now: Long): AgentJob {
        if (p.id != job.id || !job.pending) return job
        if (p.seq != 0L && p.seq <= job.lastSeq) return job
        val detailed = job.detailedSteps || (p.state == "ToolCall" && p.detail != null)
        val line = when {
            detailed && p.state == "Turn" -> null
            detailed && p.state == "ToolResult" ->
                p.toolStatus?.takeIf { it != "success" }?.let { "✗ ${p.tool ?: "tool"} failed ($it)" }
            else -> p.stepLine()
        }
        // The first detailed step: drop the "Turn n" lines shown before we knew.
        val base = if (detailed && !job.detailedSteps) job.steps.filterNot { TURN_LINE.matches(it) } else job.steps
        val steps = line?.let { appendCollapsed(base, it).takeLast(MAX_STEPS) } ?: base
        var next = job.copy(
            steps = steps, detailedSteps = detailed, lastSeq = maxOf(job.lastSeq, p.seq), updatedMs = now,
            sessionId = p.sessionId?.takeIf(AgentRequest::sessionRefOk) ?: job.sessionId,
            resultRef = p.resultRef ?: job.resultRef,
            phase = if (job.phase == AgentJob.Phase.Waiting) AgentJob.Phase.Running else job.phase,
        )
        if (p.terminal) {
            next = next.copy(
                phase = if (p.state == "Done") AgentJob.Phase.Done else AgentJob.Phase.Failed,
                status = p.state,
                answer = p.answer ?: next.answer,
                answerTruncated = p.answerTruncated,
                reason = p.reason ?: if (p.state == "Blocked") "turn limit reached" else next.reason,
            )
        }
        return next
    }

    /**
     * The terminal callback. With the answer already in hand (progress Done came first, as serve sends it) the job ends;
     * otherwise a Done callback, or an Error callback with a resultRef, moves to [AgentJob.Phase.Fetching] so the caller
     * reads the progress queryable and then the result note.
     */
    fun applyCallback(job: AgentJob, cb: Doorbell.Callback, now: Long): AgentJob {
        if (cb.id != job.id) return job
        if (job.phase.terminal) return job
        val withRef = job.copy(
            resultRef = cb.resultRef ?: job.resultRef,
            sessionId = cb.sessionRef?.takeIf(AgentRequest::sessionRefOk) ?: job.sessionId,
            updatedMs = now,
        )
        return when {
            cb.status == "Done" && withRef.answer != null -> withRef.copy(phase = AgentJob.Phase.Done, status = withRef.status ?: "Done")
            cb.status == "Done" || (cb.status == "Error" && withRef.resultRef != null) ->
                withRef.copy(phase = AgentJob.Phase.Fetching, status = cb.status, reason = cb.reason ?: withRef.reason)
            else -> withRef.copy(phase = AgentJob.Phase.Failed, status = cb.status, reason = cb.reason ?: cb.status)
        }
    }

    /** Answer from the synced result note (fallback when the live messages were missed). InProgress notes are ignored. */
    fun applyResultNote(job: AgentJob, note: AgentResultNote, now: Long): AgentJob {
        if (note.id != null && note.id != job.id) return job
        if (job.phase.terminal && job.answer != null) return job
        val status = note.status ?: return job
        if (status == "InProgress") return job
        return job.copy(
            phase = if (status == "Done") AgentJob.Phase.Done else AgentJob.Phase.Failed,
            status = status,
            answer = note.answer.ifBlank { null } ?: job.answer,
            sessionId = note.agentSession?.takeIf(AgentRequest::sessionRefOk) ?: job.sessionId,
            reason = note.reason ?: if (status == "Blocked") "turn limit reached" else job.reason,
            updatedMs = now,
        )
    }

    fun timedOut(job: AgentJob, now: Long): AgentJob =
        if (!job.pending) job else job.copy(phase = AgentJob.Phase.Failed, status = "Timeout", reason = job.reason ?: "no answer from ${job.workerId}", updatedMs = now)
}

/**
 * Routes vault/callback/vaulthome callbacks by request id: the agent chat owns the ids it sent, the model switch
 * owns its own; an id neither knows goes by prefix (vh-agent- / vh-llama-), else is dropped.
 */
object DoorbellRouter {
    enum class Target { Agent, Llama, None }

    fun route(id: String, agentOwns: (String) -> Boolean, llamaOwns: (String) -> Boolean): Target = when {
        agentOwns(id) -> Target.Agent
        llamaOwns(id) -> Target.Llama
        id.startsWith(AgentRequest.PREFIX) -> Target.Agent
        id.startsWith("vh-llama-") -> Target.Llama
        else -> Target.None
    }
}
