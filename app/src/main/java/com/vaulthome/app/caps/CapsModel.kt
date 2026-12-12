package com.vaulthome.app.caps

import org.json.JSONArray
import org.json.JSONObject

/** One rendered value of a caps field. */
sealed interface CapsValue {
    val text: String
    data class Text(override val text: String) : CapsValue
    data class Num(val value: Double, override val text: String) : CapsValue
    data class Flag(val value: Boolean) : CapsValue { override val text: String get() = if (value) "yes" else "no" }
    /** xsd:dateTime. [raw] is the lexical value as published. */
    data class Time(val epochMs: Long, val raw: String) : CapsValue { override val text: String get() = raw }
    /** A reference to another node in the same document ([nodeId]) or to an outside resource. */
    data class Link(val iri: String, override val text: String, val nodeId: String?) : CapsValue
    /** A wire string naming an ontology individual or class, shown with its label. */
    data class Term(val wire: String, override val text: String, val iri: String?) : CapsValue
    /** An object embedded in the node, e.g. `hostedOn`. [props] are its plain string/number members. */
    data class Embedded(override val text: String, val props: Map<String, String>) : CapsValue
}

data class CapsField(
    /** Compact JSON key as published, e.g. `zenohRole`. */
    val key: String,
    val iri: String?,
    /** rdfs:label of the property, or the compact IRI when the ontology does not know it. */
    val label: String,
    /** rdfs:comment of the property, shown as help text. */
    val help: String?,
    val known: Boolean,
    val values: List<CapsValue>,
    /** The published value was an array (an empty array is a meaningful "none"). */
    val isList: Boolean,
)

/** A done/total pair of count fields (e.g. catch-up progress). */
data class CapsProgress(val label: String, val help: String?, val done: Double, val total: Double, val doneKey: String, val totalKey: String) {
    val fraction: Float get() = if (total <= 0.0) 0f else (done / total).coerceIn(0.0, 1.0).toFloat()
}

data class CapsTypeInfo(val wire: String, val iri: String?, val label: String, val help: String?, val known: Boolean)

data class CapsNode(
    val id: String?,
    val shortId: String,
    val types: List<CapsTypeInfo>,
    /** The node's own rdfs:label (JSON `label`), else its first type's label, else its short id. */
    val title: String,
    val comment: String?,
    val fields: List<CapsField>,
    val progress: List<CapsProgress>,
    /** Nodes of this document that this node points at (models of a provider, ...), with the referencing field label. */
    val children: List<CapsChild>,
    /** Plain wire values by compact key, for the mismatch rules. Links hold the target @id, flags "true"/"false". */
    val wire: Map<String, List<String>>,
) {
    fun values(key: String): List<String> = wire[key].orEmpty()
    fun hasType(wireOrLocal: String): Boolean = types.any { it.wire == wireOrLocal || (it.iri?.let(OntologyTerms::localName) == wireOrLocal) }
}

data class CapsChild(val via: List<String>, val node: CapsNode)

data class CapsDoc(
    val schemaVersion: String?,
    val nodes: List<CapsNode>,
    /** False for documents without a JSON-LD graph (e.g. a devices.json entry rendered as one node). */
    val isGraph: Boolean,
)

/**
 * Turns a caps JSON-LD document into a [CapsDoc], using labels from [ontology] and compact-key resolution from
 * [baseContext]. Generic on purpose: a term the ontology gains later renders with its label with no code change;
 * an unknown one renders under its compact IRI.
 */
class CapsParser(
    private val ontology: OntologyTerms,
    private val baseContext: JsonLdContext,
) {
    fun parse(raw: String): CapsDoc? {
        val root: Any = runCatching { JSONObject(raw.trim()) }.getOrNull()
            ?: runCatching { JSONArray(raw.trim()) }.getOrNull()
            ?: return null
        val ctx = JsonLdContext.forPayload(baseContext, (root as? JSONObject)?.opt("@context"))
        val objs: List<JSONObject>
        var isGraph = true
        when {
            root is JSONArray -> objs = (0 until root.length()).mapNotNull { root.optJSONObject(it) }
            (root as JSONObject).optJSONArray("@graph") != null -> {
                val g = root.getJSONArray("@graph")
                objs = (0 until g.length()).mapNotNull { g.optJSONObject(it) }
            }
            else -> { objs = listOf(root); isGraph = false }
        }
        val version = (root as? JSONObject)?.opt("schemaVersion")?.toString()
        val byId = objs.mapNotNull { o -> o.optString("@id").takeIf { it.isNotEmpty() }?.let { it to o } }.toMap()
        val titles = byId.mapValues { (id, o) -> nodeTitle(o, ctx, id) }

        // Build flat nodes first, remembering which nodes reference which.
        val refs = LinkedHashMap<String, MutableList<Pair<String, String>>>() // target id -> (source id, field label)
        val flat = LinkedHashMap<String, CapsNode>()
        val order = ArrayList<String>()
        for ((idx, o) in objs.withIndex()) {
            val key = o.optString("@id").ifEmpty { "_:n$idx" }
            val node = buildNode(o, ctx, byId, titles) { target, label -> refs.getOrPut(target) { mutableListOf() }.add(key to label) }
            flat[key] = node
            order += key
        }
        // Nest referenced nodes under their first referrer; the rest stay top level.
        val nestedUnder = HashMap<String, String>()
        for (id in order) {
            val incoming = refs[id].orEmpty().filter { it.first != id }
            if (incoming.isNotEmpty() && id in byId) nestedUnder[id] = incoming.first().first
        }
        // Break cycles: a node never nests under its own descendant.
        fun ancestors(id: String): Set<String> { val s = LinkedHashSet<String>(); var c = nestedUnder[id]; while (c != null && s.add(c)) c = nestedUnder[c]; return s }
        for (id in order.toList()) if (id in ancestors(id) || id in ancestors(nestedUnder[id] ?: "")) nestedUnder.remove(id)
        fun withChildren(id: String): CapsNode {
            val base = flat.getValue(id)
            val kids = order.filter { nestedUnder[it] == id }.map { kid ->
                val vias = refs[kid].orEmpty().filter { it.first == id }.map { it.second }.distinct()
                CapsChild(vias, withChildren(kid))
            }
            val hidden = kids.flatMap { it.via }.toSet()
            // The referencing field is replaced by the nested section, unless it points at something else too.
            val fields = base.fields.filterNot { f -> f.label in hidden && f.values.all { it is CapsValue.Link && it.nodeId != null && nestedUnder[it.nodeId] == id } && f.values.isNotEmpty() && f.isList }
            return base.copy(children = kids, fields = fields)
        }
        val top = order.filter { it !in nestedUnder }.map { withChildren(it) }
        return CapsDoc(version, top, isGraph)
    }

    private fun nodeTitle(o: JSONObject, ctx: JsonLdContext, id: String): String =
        o.optString("label").takeIf { it.isNotEmpty() } ?: shortId(id)

    private fun shortId(id: String) = id.removePrefix(VAULT_ID_NS).substringAfterLast('#').ifEmpty { id }

    private fun typeInfo(wire: String, ctx: JsonLdContext): CapsTypeInfo {
        val iri = ontology.termForJsonValue(wire) ?: ctx.expand(wire)
        val term = iri?.let(ontology::term)
        return CapsTypeInfo(wire, iri, term?.label ?: iri?.let(OntologyTerms::compact) ?: wire, term?.comment, term != null)
    }

    private fun buildNode(
        o: JSONObject,
        ctx: JsonLdContext,
        byId: Map<String, JSONObject>,
        titles: Map<String, String>,
        onRef: (target: String, fieldLabel: String) -> Unit,
    ): CapsNode {
        val id = o.optString("@id").takeIf { it.isNotEmpty() }
        val types = when (val t = o.opt("@type")) {
            is String -> listOf(t)
            is JSONArray -> (0 until t.length()).mapNotNull { t.optString(it).takeIf { s -> s.isNotEmpty() } }
            else -> emptyList()
        }.map { typeInfo(it, ctx) }
        val fields = ArrayList<CapsField>()
        val wire = LinkedHashMap<String, List<String>>()
        for (key in o.keys().asSequence().toList()) {
            if (key.startsWith("@") || key == "label" || key == "comment" || ctx.isIgnored(key)) continue
            val v = o.opt(key)
            val def = ctx.def(key)
            val iri = ctx.expand(key) ?: ontology.propertyForJsonField(key)
            // The vault ontology's jsonField wins over a bare @vocab guess: it names the real property.
            val resolved = if (def?.iri != null) def.iri else ontology.propertyForJsonField(key) ?: iri
            val term = resolved?.let(ontology::term)
            val label = term?.label ?: resolved?.let(OntologyTerms::compact) ?: key
            val isList = v is JSONArray
            val elems = if (v is JSONArray) (0 until v.length()).map { v.opt(it) } else listOf(v)
            val unit = term?.unit
            val values = elems.mapNotNull { classify(it, key, def, term, byId, titles) }
                .map { if (unit != null && it is CapsValue.Num) it.copy(text = it.text + " " + unit) else it }
            values.forEach { if (it is CapsValue.Link && it.nodeId != null) onRef(it.nodeId, label) }
            wire[key] = values.map { wireOf(it) }
            fields += CapsField(key, resolved, label, term?.comment, term != null, values, isList)
        }
        val (plain, progress) = pairProgress(fields)
        val title = o.optString("label").takeIf { it.isNotEmpty() } ?: types.firstOrNull()?.label ?: id?.let(::shortId) ?: "node"
        return CapsNode(
            id = id,
            shortId = id?.let(::shortId) ?: "",
            types = types,
            title = title,
            comment = o.optString("comment").takeIf { it.isNotEmpty() },
            fields = plain,
            progress = progress,
            children = emptyList(),
            wire = wire,
        )
    }

    private fun wireOf(v: CapsValue): String = when (v) {
        is CapsValue.Link -> v.iri
        is CapsValue.Term -> v.wire
        is CapsValue.Flag -> v.value.toString()
        is CapsValue.Num -> CapsNumbers.plain(v.value)
        is CapsValue.Time -> v.raw
        else -> v.text
    }

    private fun classify(
        v: Any?,
        key: String,
        def: JsonLdContext.Def?,
        term: OntologyTerm?,
        byId: Map<String, JSONObject>,
        titles: Map<String, String>,
    ): CapsValue? {
        val rangeType = def?.type ?: term?.range
        return when (v) {
            null, JSONObject.NULL -> null
            is Boolean -> CapsValue.Flag(v)
            is Number -> number(v.toDouble(), key)
            is String -> classifyString(v, key, def, term, rangeType, byId, titles)
            is JSONObject -> {
                if (v.has("@value")) {
                    val inner = v.opt("@value")
                    val t = v.optString("@type").takeIf { it.isNotEmpty() }?.let { ctxExpandType(it) }
                    if (inner is String && (t?.endsWith("dateTime") == true)) CapsTime.parse(inner)?.let { CapsValue.Time(it, inner) } ?: CapsValue.Text(inner)
                    else classify(inner, key, def, term, byId, titles)
                } else if (v.optString("@id").isNotEmpty() && v.length() <= 2 && !v.has("deviceId")) {
                    link(v.getString("@id"), byId, titles)
                } else {
                    embedded(v)
                }
            }
            else -> CapsValue.Text(v.toString())
        }
    }

    private fun ctxExpandType(t: String) = baseContext.expandType(t) ?: t

    private fun classifyString(
        s: String,
        key: String,
        def: JsonLdContext.Def?,
        term: OntologyTerm?,
        rangeType: String?,
        byId: Map<String, JSONObject>,
        titles: Map<String, String>,
    ): CapsValue {
        val xsdDateTime = rangeType?.endsWith("dateTime") == true
        if (xsdDateTime || CapsTime.looksLikeDateTime(s)) CapsTime.parse(s)?.let { return CapsValue.Time(it, s) }
        if (rangeType?.endsWith("Integer") == true || rangeType?.endsWith("integer") == true || rangeType?.endsWith("decimal") == true) {
            s.toDoubleOrNull()?.let { return number(it, key) }
        }
        if (rangeType?.endsWith("boolean") == true && (s == "true" || s == "false")) return CapsValue.Flag(s == "true")
        if (def?.type == "@id" || s in byId) return link(s, byId, titles)
        if (def?.type == "@vocab") {
            val iri = ontology.termForJsonValue(s) ?: (VAULT_NS + s)
            val t = ontology.term(iri)
            return CapsValue.Term(s, t?.label ?: s, t?.let { iri })
        }
        return CapsValue.Text(s)
    }

    private fun number(d: Double, key: String): CapsValue {
        val text = if (key.endsWith("Bytes") && d >= 0) CapsNumbers.bytes(d.toLong()) else CapsNumbers.plain(d)
        return CapsValue.Num(d, text)
    }

    private fun link(id: String, byId: Map<String, JSONObject>, titles: Map<String, String>): CapsValue.Link {
        val inDoc = id in byId
        // Outside the document the ontology may still name it (a SoftwareRelease from software.ttl).
        val text = titles[id] ?: ontology.label(id) ?: id.removePrefix(VAULT_ID_NS)
        return CapsValue.Link(id, text, if (inDoc) id else null)
    }

    private fun embedded(o: JSONObject): CapsValue.Embedded {
        val props = LinkedHashMap<String, String>()
        for (k in o.keys().asSequence()) {
            val x = o.opt(k)
            if (x is String || x is Number || x is Boolean) props[k] = x.toString()
        }
        val type = (o.opt("@type") as? String)
        val name = o.optString("label").takeIf { it.isNotEmpty() }
            ?: props.entries.firstOrNull { !it.key.startsWith("@") }?.value
            ?: o.optString("@id").let(::shortId)
        return CapsValue.Embedded(if (type != null) "$type $name" else name, props)
    }

    /** Pulls out count pairs named like `xDone`/`xTotal`, `done`/`total` (also Processed/Completed) into progress rows. */
    private fun pairProgress(fields: List<CapsField>): Pair<List<CapsField>, List<CapsProgress>> {
        val nums = fields.filter { f -> f.values.size == 1 && f.values[0] is CapsValue.Num }
        val byLocal = nums.associateBy { OntologyTerms.localName(it.iri ?: it.key) }
        val used = HashSet<String>()
        val out = ArrayList<CapsProgress>()
        val doneRe = Regex("^(.*?)(Done|Processed|Completed|done|processed|completed)$")
        for (f in nums) {
            val local = OntologyTerms.localName(f.iri ?: f.key)
            val m = doneRe.find(local) ?: continue
            val base = m.groupValues[1]
            val total = byLocal[base + "Total"] ?: byLocal[base + "total"] ?: byLocal[if (base.isEmpty()) "total" else base.replaceFirstChar { it.lowercase() } + "Total"] ?: continue
            if (total.key == f.key) continue
            val d = (f.values[0] as CapsValue.Num).value
            val t = (total.values[0] as CapsValue.Num).value
            out += CapsProgress(f.label, f.help ?: total.help, d, t, f.key, total.key)
            used += f.key; used += total.key
        }
        return fields.filter { it.key !in used } to out
    }
}
