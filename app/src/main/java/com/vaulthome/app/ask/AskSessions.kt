package com.vaulthome.app.ask

import android.content.Context
import com.vaulthome.app.search.HistoryCache
import com.vaulthome.app.search.HistoryEntry
import com.vaulthome.app.search.QueryMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Lifecycle status of a resumable session, aligned with vault:SessionStatus individuals in vault-ontology. */
enum class AgentSessionStatus(val ontologyValue: String, val label: String) {
    Active("SessionActive", "Active"),
    Paused("SessionPaused", "Paused"),
    Completed("SessionCompleted", "Completed"),
    Failed("SessionFailed", "Failed");

    companion object {
        fun fromOntology(raw: String?): AgentSessionStatus? = entries.firstOrNull { it.ontologyValue == raw }
    }
}

/** One Ask chat thread: questions and answers in order. [title] is the first question, trimmed. */
data class AskSession(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val turns: List<AskTurn>,
    /** Coding-agent worker this thread talks to and the agent session to continue (sessionRef); null = none yet. */
    val agentWorker: String? = null,
    val agentSessionRef: String? = null,
    /** Ontology-aligned session status (vault:SessionStatus). */
    val status: AgentSessionStatus = AgentSessionStatus.Paused,
) {
    val title: String get() = AskSessions.title(turns.firstOrNull()?.question.orEmpty())
    val turnCount: Int get() = turns.size

    fun displayStatus(active: Boolean): AgentSessionStatus = when {
        active -> AgentSessionStatus.Active
        status == AgentSessionStatus.Active -> AgentSessionStatus.Paused
        else -> status
    }

    /** Target worker or model/host label from the latest turn, if any. */
    val modelOrWorker: String?
        get() = agentWorker ?: when (val o = turns.lastOrNull()?.outcome) {
            is AskOutcome.Nitro -> o.host.ifBlank { null } ?: o.model?.ifBlank { null }
            is AskOutcome.Local -> "Local"
            is AskOutcome.Agent -> o.worker
            is AskOutcome.SearchOnly -> "Search only"
            null -> null
        }

    /** Compact preview of the latest answer or question for the session list. */
    val lastSnippet: String?
        get() {
            val last = turns.lastOrNull() ?: return null
            val raw = when (val o = last.outcome) {
                is AskOutcome.Nitro -> o.answer
                is AskOutcome.Local -> o.answer
                is AskOutcome.Agent -> o.answer.ifBlank { o.reason.orEmpty() }
                is AskOutcome.SearchOnly -> o.nitroDetail
                null -> last.question
            }
            val one = raw.replace(Regex("\\s+"), " ").trim()
            if (one.isEmpty()) return null
            return if (one.length <= 90) one else one.take(89).trimEnd() + "…"
        }

    /** Compact display form of the ontology sessionRef (e.g. first 8 chars of a UUID). */
    val shortSessionRef: String?
        get() = agentSessionRef?.let { if (it.length <= 14) it else it.take(8) + "…" }
}

/** All sessions plus the active one (the thread new questions append to). */
data class AskSessionsDoc(val sessions: List<AskSession> = emptyList(), val activeId: String? = null, val migrated: Boolean = false) {
    val active: AskSession? get() = sessions.firstOrNull { it.id == activeId }
}

/** Pure session rules (unit-tested). Newest-updated first; capped at [CAP]. */
object AskSessions {
    const val CAP = 50
    const val TITLE_MAX = 80

    fun title(q: String): String {
        val one = q.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= TITLE_MAX) one else one.take(TITLE_MAX - 1).trimEnd() + "…"
    }

    private fun sorted(list: List<AskSession>) = list.sortedByDescending { it.updatedAt }.take(CAP)

    private fun statusForTurn(turn: AskTurn): AgentSessionStatus = when (val o = turn.outcome) {
        is AskOutcome.Agent -> if (o.ok) AgentSessionStatus.Active else AgentSessionStatus.Failed
        is AskOutcome.SearchOnly -> AgentSessionStatus.Failed
        is AskOutcome.Local -> if (o.searchError != null && o.answer.isBlank()) AgentSessionStatus.Failed else AgentSessionStatus.Active
        else -> AgentSessionStatus.Active
    }

    private fun pauseOthers(sessions: List<AskSession>, activeId: String?): List<AskSession> =
        sessions.map { s ->
            if (s.id != activeId && s.status == AgentSessionStatus.Active) s.copy(status = AgentSessionStatus.Paused) else s
        }

    /** Append a turn to the active session, or start one when none is active. */
    fun append(doc: AskSessionsDoc, turn: AskTurn, now: Long, newId: () -> String): AskSessionsDoc {
        val cur = doc.active
        val st = statusForTurn(turn)
        val next = when {
            cur == null -> AskSession(newId(), now, now, listOf(turn), status = st)
            // A migrated single-turn session (no stored answer) re-asked: fill that turn instead of duplicating it.
            cur.turns.last().outcome == null && cur.turns.last().question == turn.question ->
                cur.copy(updatedAt = now, turns = cur.turns.dropLast(1) + turn, status = st)
            else -> cur.copy(updatedAt = now, turns = cur.turns + turn, status = st)
        }
        val others = pauseOthers(doc.sessions.filter { it.id != next.id }, next.id)
        return doc.copy(sessions = sorted(others + next), activeId = next.id)
    }

    /** "New session": pauses the current session so nothing is active; the next question creates a session. */
    fun startNew(doc: AskSessionsDoc) = doc.copy(sessions = pauseOthers(doc.sessions, null), activeId = null)

    /** Reopen a session from history; pauses the previous active one and marks this one active. Unknown ids leave the doc unchanged. */
    fun reopen(doc: AskSessionsDoc, id: String): AskSessionsDoc {
        if (doc.sessions.none { it.id == id }) return doc
        val updated = doc.sessions.map { s ->
            when {
                s.id == id -> s.copy(status = AgentSessionStatus.Active)
                s.status == AgentSessionStatus.Active -> s.copy(status = AgentSessionStatus.Paused)
                else -> s
            }
        }
        return doc.copy(sessions = updated, activeId = id)
    }

    fun delete(doc: AskSessionsDoc, id: String) =
        doc.copy(sessions = doc.sessions.filter { it.id != id }, activeId = doc.activeId.takeIf { it != id })

    fun clear(doc: AskSessionsDoc) = doc.copy(sessions = emptyList(), activeId = null)

    /** The sessionRef to send to [worker] from the active thread: only when that thread last talked to the same worker. */
    fun agentRef(doc: AskSessionsDoc, worker: String): String? =
        doc.active?.takeIf { it.agentWorker == worker }?.agentSessionRef?.takeIf(AgentRequest::sessionRefOk)

    /** Remember the agent session of thread [id] (after an agent turn). A null [ref] keeps the previous one for that worker. */
    fun setAgent(doc: AskSessionsDoc, id: String?, worker: String, ref: String?, clear: Boolean = false): AskSessionsDoc {
        val s = doc.sessions.firstOrNull { it.id == id } ?: return doc
        val keep = if (s.agentWorker == worker && !clear) s.agentSessionRef else null
        val next = s.copy(agentWorker = worker, agentSessionRef = ref?.takeIf(AgentRequest::sessionRefOk) ?: keep)
        return doc.copy(sessions = doc.sessions.map { if (it.id == id) next else it })
    }

    /**
     * Old history kept one entry per ask. Each old Ask entry becomes a single-turn session whose answer is unknown
     * (outcome null): reopening it asks that question again in that session. Runs once ([AskSessionsDoc.migrated]).
     */
    fun migrate(doc: AskSessionsDoc, legacy: List<HistoryEntry>): AskSessionsDoc {
        if (doc.migrated) return doc
        val existing = doc.sessions.map { it.title.lowercase() }.toSet()
        val added = legacy.filter { it.mode == QueryMode.Ask && it.text.isNotBlank() }
            .filter { title(it.text).lowercase() !in existing }
            .map { AskSession("legacy-${it.atMs}-${it.text.hashCode()}", it.atMs, it.atMs, listOf(AskTurn(it.text.trim(), null))) }
        return doc.copy(sessions = sorted(doc.sessions + added), migrated = true)
    }
}

/** JSON for sessions and outcomes. Unknown or broken entries are skipped, never thrown. */
object AskSessionCodec {
    const val VERSION = 1

    fun encode(doc: AskSessionsDoc): String = JSONObject()
        .put("version", VERSION).put("active", doc.activeId ?: JSONObject.NULL).put("migrated", doc.migrated)
        .put("sessions", JSONArray().apply { doc.sessions.forEach { put(session(it)) } }).toString()

    fun decode(raw: String?): AskSessionsDoc {
        if (raw.isNullOrBlank()) return AskSessionsDoc()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return AskSessionsDoc()
        val arr = o.optJSONArray("sessions") ?: JSONArray()
        val sessions = (0 until arr.length()).mapNotNull { i -> runCatching { session(arr.getJSONObject(i)) }.getOrNull() }
        val active = if (o.isNull("active")) null else o.optString("active").ifEmpty { null }
        return AskSessionsDoc(sessions, active?.takeIf { id -> sessions.any { it.id == id } }, o.optBoolean("migrated", false))
    }

    private fun session(s: AskSession) = JSONObject().put("id", s.id).put("created", s.createdAt).put("updated", s.updatedAt)
        .put("aw", s.agentWorker ?: JSONObject.NULL).put("ar", s.agentSessionRef ?: JSONObject.NULL).put("st", s.status.ontologyValue)
        .put("turns", JSONArray().apply { s.turns.forEach { t -> put(JSONObject().put("q", t.question).put("out", t.outcome?.let(::outcome) ?: JSONObject.NULL)) } })

    private fun session(o: JSONObject): AskSession? {
        val id = o.optString("id").ifEmpty { return null }
        val arr = o.optJSONArray("turns") ?: return null
        val turns = (0 until arr.length()).mapNotNull { i ->
            val t = arr.optJSONObject(i) ?: return@mapNotNull null
            val q = t.optString("q").trim().ifEmpty { return@mapNotNull null }
            AskTurn(q, if (t.isNull("out")) null else t.optJSONObject("out")?.let { runCatching { outcome(it) }.getOrNull() })
        }
        if (turns.isEmpty()) return null
        val st = AgentSessionStatus.fromOntology(o.str("st")) ?: AgentSessionStatus.Paused
        return AskSession(id, o.optLong("created"), o.optLong("updated"), turns, o.str("aw"), o.str("ar"), st)
    }

    private fun cites(c: List<Citation>) = JSONArray().apply { c.forEach { put(JSONObject().put("p", it.path).put("h", it.heading).put("s", it.snippet)) } }
    private fun cites(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
        a.optJSONObject(i)?.let { Citation(it.optString("p"), it.optString("h"), it.optString("s")) }
    }
    private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k)

    fun outcome(out: AskOutcome): JSONObject = when (out) {
        is AskOutcome.Nitro -> JSONObject().put("t", "nitro").put("a", out.answer).put("m", out.model ?: JSONObject.NULL)
            .put("host", out.host).put("size", out.sizingNote ?: JSONObject.NULL)
        is AskOutcome.Local -> JSONObject().put("t", "local").put("a", out.answer).put("skip", out.nitro.name).put("d", out.nitroDetail)
        is AskOutcome.SearchOnly -> JSONObject().put("t", "search").put("skip", out.nitro.name).put("d", out.nitroDetail).put("ld", out.localDetail)
        is AskOutcome.Agent -> JSONObject().put("t", "agent").put("a", out.answer).put("w", out.worker).put("dev", out.device)
            .put("st", out.status).put("rid", out.requestId).put("sid", out.sessionId ?: JSONObject.NULL)
            .put("steps", JSONArray().apply { out.steps.forEach { put(it) } }).put("r", out.reason ?: JSONObject.NULL).put("tr", out.truncated)
    }.put("c", cites(out.citations)).put("e", out.searchError ?: JSONObject.NULL)

    fun outcome(o: JSONObject): AskOutcome {
        val c = cites(o.optJSONArray("c"))
        val e = o.str("e")
        val skip = runCatching { NitroSkip.valueOf(o.optString("skip")) }.getOrDefault(NitroSkip.Disabled)
        return when (o.optString("t")) {
            "nitro" -> AskOutcome.Nitro(o.optString("a"), o.str("m"), c, e, host = o.optString("host", "Remote"), sizingNote = o.str("size"))
            "local" -> AskOutcome.Local(o.optString("a"), skip, o.optString("d"), c, e)
            "search" -> AskOutcome.SearchOnly(skip, o.optString("d"), o.optString("ld"), c, e)
            "agent" -> AskOutcome.Agent(
                o.optString("a"), o.optString("w"), o.optString("dev"), o.optString("st", "Done"), o.optString("rid"),
                sessionId = o.str("sid"),
                steps = o.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
                reason = o.str("r"), truncated = o.optBoolean("tr", false), citations = c, searchError = e,
            )
            else -> error("unknown outcome type")
        }
    }
}

/** Sessions with a local cache (SharedPreferences on the phone). Every change is saved at once. */
class AskSessionRepo(
    private val cache: HistoryCache,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    private val flow = MutableStateFlow(AskSessionCodec.decode(cache.load()))
    val state: StateFlow<AskSessionsDoc> = flow

    @Synchronized private fun update(f: (AskSessionsDoc) -> AskSessionsDoc): AskSessionsDoc {
        val next = f(flow.value)
        if (next != flow.value) { flow.value = next; cache.save(AskSessionCodec.encode(next)) }
        return next
    }

    fun append(turn: AskTurn) = update { AskSessions.append(it, turn, clock(), newId) }
    fun startNew() = update(AskSessions::startNew)
    fun reopen(id: String) = update { AskSessions.reopen(it, id) }
    fun delete(id: String) = update { AskSessions.delete(it, id) }
    fun clear() = update(AskSessions::clear)
    fun setAgent(id: String?, worker: String, ref: String?, clear: Boolean = false) = update { AskSessions.setAgent(it, id, worker, ref, clear) }
    fun migrate(legacy: List<HistoryEntry>) = update { AskSessions.migrate(it, legacy) }
}

fun askSessionStore(context: Context) = AskSessionRepo(object : HistoryCache {
    private val prefs = context.getSharedPreferences("vaulthome_ask_sessions", Context.MODE_PRIVATE)
    override fun load() = prefs.getString("doc", null)
    override fun save(raw: String) { prefs.edit().putString("doc", raw).apply() }
})
