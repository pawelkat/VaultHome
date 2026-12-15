package com.vaulthome.app.ask

import com.vaulthome.app.caps.CapsOntologyLoader
import com.vaulthome.app.caps.JsonLdContext
import com.vaulthome.app.caps.OntologyTerms
import com.vaulthome.app.zorg.OntologySourceFile
import com.vaulthome.app.zorg.Z
import com.vaulthome.app.zorg.ZTriple
import com.vaulthome.app.zorg.ZorgQuery
import com.vaulthome.app.zorg.ZorgQueryEngine
import com.vaulthome.app.zorg.ZorgRows
import com.vaulthome.app.zorg.ZorgTriples
import org.json.JSONArray
import org.json.JSONObject

/** A caps document that is not caps v3 (vault-ontology PR #25 made v3 a breaking change): no providers, only this marker. */
class CapsOutdatedException(val version: String) : IllegalArgumentException("caps outdated (v$version) — update needed")

/**
 * One row of `ask-providers.rq`, folded per provider: an Ask provider (`zorg:AskProvider`: a `ChatProvider` or a
 * `CodingAgent`) with live values over static ones. [skills], [servesModel] and [availableModels] are IRIs.
 */
data class AskProviderRow(
    val iri: String,
    /** The provider class's `vault:jsonValue`, e.g. `ChatProvider`, `CodingAgent`. */
    val kind: String,
    val workerId: String,
    val device: String,
    val label: String?,
    val endpoint: String?,
    /** IRI of the transport individual, e.g. `vault:ChatProxy`. */
    val transport: String?,
    val skills: List<String>,
    /** `zorg:askPriority` (internal, static only); lower is tried first. */
    val askPriority: Int?,
    val servesModel: String?,
    val availableModels: List<String>,
    /** The provider has a node in the live caps graph (not only in the bundled ontology). */
    val live: Boolean,
)

/**
 * Turns one caps v3 JSON-LD document into triples: keys and values through the bundled caps-v3 context, and `@type`
 * (and `@vocab` values) through the ontology's `vault:jsonValue`, so `ChatProvider` becomes `zorg:ChatProvider` without a
 * list of type names here. Embedded objects without an `@id` get a `urn:vaulthome:node:` IRI (no blank nodes, so the
 * same text loads in Oxigraph and the Kotlin parser alike).
 */
object CapsTriples {
    const val BASE = "https://pawelkat.github.io/vault-ontology/"
    /** IRIs minted for embedded objects without an `@id`; never an Ask provider. */
    const val NODE_PREFIX = "urn:vaulthome:node:"
    private val BAD_IRI = Regex("[\\s<>\"{}|^\\\\]")

    fun fromJson(
        json: String,
        tag: String = "doc",
        ctx: JsonLdContext = CapsOntologyLoader.bundledContext,
        terms: OntologyTerms = CapsOntologyLoader.bundledTerms,
    ): List<ZTriple> {
        val root = JSONObject(json)
        val c = JsonLdContext.forPayload(ctx, root.opt("@context"))
        val out = ArrayList<ZTriple>()
        var n = 0
        fun iri(v: String): String = when {
            v.startsWith("http://") || v.startsWith("https://") || v.startsWith("urn:") -> v
            else -> c.expandType(v).takeIf { it != v } ?: (BASE + v.removePrefix("/"))
        }
        fun termIri(v: String): String =
            terms.termForJsonValue(v) ?: c.def(v)?.iri ?: if (':' in v) iri(v) else (c.expand(v) ?: v)
        fun values(v: Any?): List<Any> = when (v) {
            null, JSONObject.NULL -> emptyList()
            is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.takeIf { x -> x != JSONObject.NULL } }
            else -> listOf(v)
        }
        fun node(o: JSONObject): String {
            val s = o.optString("@id").takeIf { it.isNotBlank() }?.let(::iri) ?: "$NODE_PREFIX$tag-${n++}"
            for (k in o.keys()) {
                if (k == "@type") {
                    values(o.opt(k)).filterIsInstance<String>().forEach { out += ZTriple(s, Z.TYPE, termIri(it), false) }
                    continue
                }
                if (k.startsWith("@")) continue
                val p = c.expand(k) ?: continue
                val type = c.def(k)?.type
                for (v in values(o.opt(k))) when (v) {
                    is JSONObject -> out += ZTriple(s, p, node(v), false)
                    is String -> out += when (type) {
                        "@id" -> ZTriple(s, p, iri(v), false)
                        "@vocab" -> ZTriple(s, p, termIri(v), false)
                        else -> ZTriple(s, p, v, true)
                    }
                    is Boolean, is Number -> out += ZTriple(s, p, v.toString(), true)
                    else -> {}
                }
            }
            return s
        }
        values(root.opt("@graph")).filterIsInstance<JSONObject>().forEach { node(it) }
        return out.filter { t -> !BAD_IRI.containsMatchIn(t.s) && !BAD_IRI.containsMatchIn(t.p) && (t.objectIsLiteral || !BAD_IRI.containsMatchIn(t.o)) }.distinct()
    }

    /** The full IRI an `@id` names (relative `id/x` against the vault-ontology base). */
    fun idIri(raw: String): String = raw.trim().let { v ->
        when {
            v.isEmpty() -> ""
            v.startsWith("http://") || v.startsWith("https://") || v.startsWith("urn:") -> v
            v.startsWith("vid:") -> Z.VID + v.removePrefix("vid:")
            else -> BASE + v.removePrefix("/")
        }
    }

    /** N-Triples (a Turtle subset both the app's parser and Oxigraph read). */
    fun nTriples(ts: Collection<ZTriple>): String = ts.joinToString("\n", postfix = "\n") { t ->
        "<${t.s}> <${t.p}> " + (if (t.objectIsLiteral) literal(t.o) else "<${t.o}>") + " ."
    }

    private fun literal(v: String): String = buildString {
        append('"')
        for (ch in v) when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
        append('"')
    }
}

/** Materialises the rdfs:subClassOf closure of every rdf:type, so a query for `zorg:AskProvider` finds its subclasses' instances. */
object TypeClosure {
    fun infer(all: Collection<ZTriple>): List<ZTriple> {
        val up = HashMap<String, MutableSet<String>>()
        for (t in all) if (t.p == Z.SUBCLASS && !t.objectIsLiteral && t.o.startsWith("http")) up.getOrPut(t.s) { LinkedHashSet() } += t.o
        val memo = HashMap<String, Set<String>>()
        fun ancestors(c: String): Set<String> = memo.getOrPut(c) {
            val seen = LinkedHashSet<String>()
            val todo = ArrayDeque(up[c].orEmpty())
            while (todo.isNotEmpty()) {
                val x = todo.removeFirst()
                if (x != c && seen.add(x)) up[x]?.let(todo::addAll)
            }
            seen
        }
        val typed = all.filter { it.p == Z.TYPE && !it.objectIsLiteral }
        val asserted = typed.mapTo(HashSet()) { it.s to it.o }
        val out = LinkedHashSet<ZTriple>()
        for (t in typed) for (a in ancestors(t.o)) if ((t.s to a) !in asserted) out += ZTriple(t.s, Z.TYPE, a, false)
        return out.toList()
    }
}

/** `ask-providers.rq` and the same query in Kotlin (release builds and JVM tests); the debug parity test compares them. */
object AskProviderQuery {
    const val RESOURCE = "ask/ask-providers.rq"
    const val ASK_PROVIDER = Z.ZORG + "AskProvider"
    const val ASK_PRIORITY = Z.ZORG + "askPriority"
    const val JSON_VALUE = Z.VAULT + "jsonValue"
    const val ENDPOINT = Z.VAULT + "endpointUrl"
    const val TRANSPORT = Z.VAULT + "transport"
    const val SERVES = Z.VAULT + "servesModel"
    const val AVAILABLE = Z.VAULT + "availableModel"
    const val SKILL = Z.VAULT + "providesSkill"
    val VARS = listOf("p", "kind", "workerId", "device", "label", "endpoint", "transport", "serves", "priority", "skill", "available", "live")
    private val AGENT_PREFIX = Regex("^.*[/#](agent-)?")
    private val PATH_PREFIX = Regex("^.*/")

    val SPARQL: String by lazy {
        CapsOntologyLoader.resourceText(RESOURCE) ?: error("missing resource $RESOURCE")
    }

    val QUERY: ZorgQuery by lazy { ZorgQuery("ask providers", VARS, SPARQL, ::kotlin) }

    fun kotlin(g: ZorgTriples): List<List<String>> {
        val below = g.subClassesOf(ASK_PROVIDER) - ASK_PROVIDER
        val out = ArrayList<List<String>>()
        fun live(p: String, prop: String) = g.live.filter { it.s == p && it.p == prop }.map { it.o }.distinct()
        fun static(p: String, prop: String) = g.static.filter { it.s == p && it.p == prop }.map { it.o }.distinct()
        fun coalesce(p: String, prop: String): List<String> = live(p, prop).ifEmpty { static(p, prop) }.ifEmpty { listOf("") }
        for (p in g.subjects(Z.TYPE, ASK_PROVIDER)) {
            val kinds = g.objects(p, Z.TYPE).filter { it in below }.flatMap { g.objects(it, JSON_VALUE) }
            if (kinds.isEmpty()) continue
            val wids = g.objects(p, Z.RUNS_AS_WORKER).flatMap { g.objects(it, Z.WORKER_ID) }.ifEmpty { listOf(AGENT_PREFIX.replace(p, "")) }
            val devices = g.objects(p, Z.HOSTED_ON).flatMap { d -> g.objects(d, Z.DEVICE_ID).ifEmpty { listOf(PATH_PREFIX.replace(d, "")) } }.ifEmpty { listOf("") }
            val isLive = g.live.any { it.s == p && it.p == Z.TYPE }.toString()
            val priority = g.objects(p, ASK_PRIORITY).ifEmpty { listOf("") }
            for (kind in kinds) for (w in wids) for (d in devices) for (label in coalesce(p, Z.LABEL)) for (e in coalesce(p, ENDPOINT))
                for (t in coalesce(p, TRANSPORT)) for (s in coalesce(p, SERVES)) for (pr in priority) for (sk in coalesce(p, SKILL))
                    for (a in coalesce(p, AVAILABLE)) out += listOf(p, kind, w, d, label, e, t, s, pr, sk, a, isLive)
        }
        return out
    }

    /** Folds the per-value rows into one [AskProviderRow] per provider and kind, sorted by IRI. */
    fun fold(rows: ZorgRows): List<AskProviderRow> =
        rows.maps().groupBy { it["p"].orEmpty() to it["kind"].orEmpty() }.map { (key, rs) ->
            fun first(v: String) = rs.mapNotNull { it[v]?.takeIf(String::isNotBlank) }.minOrNull()
            fun all(v: String) = rs.mapNotNull { it[v]?.takeIf(String::isNotBlank) }.distinct().sorted()
            AskProviderRow(
                iri = key.first,
                kind = key.second,
                workerId = first("workerId").orEmpty(),
                device = first("device").orEmpty(),
                label = first("label"),
                endpoint = first("endpoint"),
                transport = first("transport"),
                skills = all("skill"),
                askPriority = first("priority")?.toIntOrNull(),
                servesModel = first("serves"),
                availableModels = all("available"),
                live = rs.any { it["live"] == "true" },
            )
        }.filter { it.iri.isNotBlank() && !it.iri.startsWith(CapsTriples.NODE_PREFIX) && it.workerId.isNotBlank() }.sortedBy { it.iri }
}

/**
 * The Ask providers graph: the bundled ontology (static, one named graph per file), one live caps document (named
 * graph `live/caps/<tag>.nt`) and the inferred types (`inferred/types.nt`), queried with [AskProviderQuery]. Debug builds
 * set [oxigraph] so the query runs on in-memory Oxigraph; elsewhere (and when Oxigraph fails) the Kotlin evaluator runs.
 */
object AskProviderGraph {
    const val LIVE_PREFIX = ZorgTriples.LIVE_PREFIX
    private val TBOX = listOf("caps/core.ttl", "caps/zorg.ttl", "caps/doorbell.ttl")

    private val tbox: List<OntologySourceFile> by lazy {
        TBOX.mapNotNull { n -> CapsOntologyLoader.resourceText(n)?.let { OntologySourceFile(n, it) } }
    }

    /** Bundled instance files (the `instances/` Turtle files of the app's ontology assets); set at app start and by tests. */
    @Volatile var instances: List<OntologySourceFile> = emptyList()
        set(value) { field = value; staticCache = null }

    /** In-memory Oxigraph (debug builds); null = Kotlin evaluator. */
    @Volatile var oxigraph: ((List<OntologySourceFile>) -> ZorgQueryEngine)? = null
        set(value) { field = value; staticCache = null }

    private class Static(val files: List<OntologySourceFile>, val triples: ZorgTriples, val rows: List<AskProviderRow>)

    @Volatile private var staticCache: Static? = null

    private fun static(): Static = staticCache ?: run {
        val files = tbox + instances
        val parsed = ZorgTriples.parse(files)
        val inferred = TypeClosure.infer(parsed.triples)
        val rows = select(files, parsed, emptyList(), inferred)
        Static(files, parsed, rows).also { staticCache = it }
    }

    /** Ask providers the bundled ontology alone declares (no live caps). */
    fun staticRows(): List<AskProviderRow> = static().rows

    /** Worker ids of the static chat providers hosted on [device]. */
    fun staticChatWorkerIds(device: String): List<String> =
        staticRows().filter { it.device == device && it.kind == Provider.TYPE_CHAT }.map { it.workerId }

    /** Ask providers with a node in the live caps document [json] (joined with the static ontology). */
    fun liveRows(json: String, tag: String = "doc"): List<AskProviderRow> {
        val s = static()
        val live = CapsTriples.fromJson(json, tag)
        if (live.isEmpty()) return emptyList()
        val inferred = TypeClosure.infer(s.triples.triples + live)
        return select(s.files, s.triples, live, inferred, tag).filter { it.live }
    }

    /** The files (named graphs) one live document is queried over: static ontology, live caps, inferred types. */
    fun filesFor(json: String, tag: String = "doc"): List<OntologySourceFile> {
        val s = static()
        val live = CapsTriples.fromJson(json, tag)
        return s.files + extraFiles(live, TypeClosure.infer(s.triples.triples + live), tag)
    }

    private fun extraFiles(live: List<ZTriple>, inferred: List<ZTriple>, tag: String): List<OntologySourceFile> = listOfNotNull(
        live.takeIf { it.isNotEmpty() }?.let { OntologySourceFile(LIVE_PREFIX + "caps/$tag.nt", CapsTriples.nTriples(it)) },
        OntologySourceFile("inferred/types.nt", CapsTriples.nTriples(inferred)),
    )

    private fun select(
        files: List<OntologySourceFile>,
        parsed: ZorgTriples,
        live: List<ZTriple>,
        inferred: List<ZTriple>,
        tag: String = "doc",
    ): List<AskProviderRow> {
        val q = AskProviderQuery.QUERY
        val ox = oxigraph?.let { make -> runCatching { make(files + extraFiles(live, inferred, tag)).select(q) }.getOrNull() }
        val rows = ox ?: q.evalKotlin(
            ZorgTriples(
                (parsed.triples + live + inferred).distinct(),
                live = live.toSet(),
                static = parsed.triples.toSet() + inferred,
            ),
        )
        return AskProviderQuery.fold(rows)
    }
}
