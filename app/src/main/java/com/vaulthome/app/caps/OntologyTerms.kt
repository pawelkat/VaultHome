package com.vaulthome.app.caps

import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.ttl.TurtleDocument
import org.json.JSONArray
import org.json.JSONObject

const val VAULT_NS = "https://pawelkat.github.io/vault-ontology/ns#"
const val VAULT_ID_NS = "https://pawelkat.github.io/vault-ontology/id/"
private const val RDFS = "http://www.w3.org/2000/01/rdf-schema#"
private const val XSD = "http://www.w3.org/2001/XMLSchema#"
private const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
private const val SKOS = "http://www.w3.org/2004/02/skos/core#"

/** One ontology term (class, property or individual) with the annotations the caps view needs. */
data class OntologyTerm(
    val iri: String,
    val label: String?,
    val comment: String?,
    /** rdfs:range IRI, e.g. xsd:dateTime. */
    val range: String?,
    val superClasses: List<String>,
    /** vault:displayUnit, printed after a number ("340 notes"). */
    val unit: String? = null,
)

/**
 * Label, comment and range lookup built from Turtle (the vault's Ontology files, or the bundled copy).
 * Also indexes `vault:jsonField` (caps wire name -> property) and `vault:jsonValue` (wire string -> individual or
 * class), so a term the bundled JSON-LD context does not know yet can still be resolved from the vault ontology.
 */
class OntologyTerms(
    private val terms: Map<String, OntologyTerm>,
    private val jsonFields: Map<String, String>,
    private val jsonValues: Map<String, String>,
) {
    val size: Int get() = terms.size

    fun term(iri: String): OntologyTerm? = terms[iri]

    fun label(iri: String): String? = terms[iri]?.label

    /** Property IRI for a caps JSON field name (`vault:jsonField`), or null. */
    fun propertyForJsonField(name: String): String? = jsonFields[name]

    /** Class or individual IRI for a caps wire string (`vault:jsonValue`), or null. */
    fun termForJsonValue(value: String): String? = jsonValues[value]

    /** True when [iri] is [ancestor] or a (transitive) rdfs:subClassOf descendant of it. */
    fun isSubClassOf(iri: String, ancestor: String): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(iri))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur == ancestor) return true
            if (!seen.add(cur)) continue
            terms[cur]?.superClasses?.let { queue.addAll(it) }
        }
        return false
    }

    /** [other] wins where both define a term (vault copy over the bundled one); everything else is the union. */
    fun overriddenBy(other: OntologyTerms): OntologyTerms = OntologyTerms(
        terms + other.terms,
        jsonFields + other.jsonFields,
        jsonValues + other.jsonValues,
    )

    companion object {
        val EMPTY = OntologyTerms(emptyMap(), emptyMap(), emptyMap())

        fun parse(vararg turtle: String): OntologyTerms = fromDocuments(turtle.map { Turtle.parse(it) })

        fun fromDocuments(docs: List<TurtleDocument>): OntologyTerms {
            class Acc(
                var label: String? = null,
                var prefLabel: String? = null,
                var comment: String? = null,
                var range: String? = null,
                var unit: String? = null,
                val supers: MutableList<String> = mutableListOf(),
            )
            val acc = LinkedHashMap<String, Acc>()
            val fields = LinkedHashMap<String, String>()
            val values = LinkedHashMap<String, String>()
            for (doc in docs) {
                for (t in doc.triples) {
                    val s = t.subject.resolvedIri ?: continue
                    val p = t.predicate.resolvedIri ?: continue
                    when (p) {
                        RDFS + "label" -> { val a = acc.getOrPut(s) { Acc() }; if (a.label == null) a.label = literalText(t.obj.display) }
                        SKOS + "prefLabel" -> { val a = acc.getOrPut(s) { Acc() }; if (a.prefLabel == null) a.prefLabel = literalText(t.obj.display) }
                        VAULT_NS + "displayUnit" -> { val a = acc.getOrPut(s) { Acc() }; if (a.unit == null) a.unit = literalText(t.obj.display) }
                        RDFS + "comment" -> { val a = acc.getOrPut(s) { Acc() }; if (a.comment == null) a.comment = literalText(t.obj.display) }
                        RDFS + "range" -> t.obj.resolvedIri?.let { r -> val a = acc.getOrPut(s) { Acc() }; if (a.range == null) a.range = r }
                        RDFS + "subClassOf" -> t.obj.resolvedIri?.let { acc.getOrPut(s) { Acc() }.supers += it }
                        VAULT_NS + "jsonField" -> fields.putIfAbsent(literalText(t.obj.display), s)
                        VAULT_NS + "jsonValue" -> values.putIfAbsent(literalText(t.obj.display), s)
                    }
                }
            }
            // The caption is skos:prefLabel (written for end users), falling back to rdfs:label.
            val terms = acc.mapValues { (iri, a) -> OntologyTerm(iri, a.prefLabel ?: a.label, a.comment, a.range, a.supers.toList(), a.unit) }
            return OntologyTerms(terms, fields, values)
        }

        /** `vault:zenohRole`, `vid:towerx`, or the full IRI when no known namespace matches. */
        fun compact(iri: String): String = when {
            iri.startsWith(VAULT_NS) -> "vault:" + iri.removePrefix(VAULT_NS)
            iri.startsWith(VAULT_ID_NS) -> "vid:" + iri.removePrefix(VAULT_ID_NS)
            iri.startsWith(RDFS) -> "rdfs:" + iri.removePrefix(RDFS)
            iri.startsWith(XSD) -> "xsd:" + iri.removePrefix(XSD)
            iri.startsWith(RDF) -> "rdf:" + iri.removePrefix(RDF)
            else -> iri
        }

        fun localName(iri: String): String = iri.substringAfterLast('#').substringAfterLast('/')

        /** Lexical value of a Turtle literal token as the parser displays it (quotes, long quotes, @lang, ^^type). */
        fun literalText(display: String): String {
            val q = display.firstOrNull() ?: return display
            if (q != '"' && q != '\'') return display
            val quote = q.toString()
            val triple = display.startsWith(quote.repeat(3)) && display.length >= 6
            val n = if (triple) 3 else 1
            val end = display.lastIndexOf(quote.repeat(n))
            if (end < n) return display
            return unescape(display.substring(n, end))
        }

        private fun unescape(s: String): String {
            if (!s.contains('\\')) return s
            val sb = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '\\' || i + 1 >= s.length) { sb.append(c); i++; continue }
                when (val e = s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    'u' -> if (i + 6 <= s.length && s.substring(i + 2, i + 6).all { it.isLetterOrDigit() }) {
                        sb.append(s.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: '?'); i += 6
                    } else { sb.append(e); i += 2 }
                    else -> { sb.append(e); i += 2 }
                }
            }
            return sb.toString()
        }
    }
}

/**
 * The part of a JSON-LD `@context` the caps view needs: term -> IRI, per-term value type, prefixes and `@vocab`.
 * The caps payload names its context by URL only, so the app ships the published copy and resolves against that.
 */
class JsonLdContext(
    val vocab: String?,
    private val prefixes: Map<String, String>,
    private val terms: Map<String, Def>,
) {
    /** [ignored] is a term mapped to null in the context (`schemaVersion`, `@graph`). */
    data class Def(val iri: String?, val type: String?, val container: String?, val ignored: Boolean = false)

    fun def(key: String): Def? = terms[key]

    fun isIgnored(key: String): Boolean = terms[key]?.ignored == true

    /** Expanded IRI for a compact JSON key; null for keywords and ignored terms. */
    fun expand(key: String): String? {
        if (key.startsWith("@")) return null
        terms[key]?.let { return if (it.ignored) null else (it.iri ?: vocab?.plus(key)) }
        val colon = key.indexOf(':')
        if (colon > 0) prefixes[key.substring(0, colon)]?.let { return it + key.substring(colon + 1) }
        return vocab?.plus(key)
    }

    fun expandType(type: String?): String? {
        if (type == null) return null
        if (type.startsWith("@")) return type
        val colon = type.indexOf(':')
        if (colon > 0) prefixes[type.substring(0, colon)]?.let { return it + type.substring(colon + 1) }
        return type
    }

    /** [other] (an embedded context) wins over this one. */
    fun plus(other: JsonLdContext) = JsonLdContext(other.vocab ?: vocab, prefixes + other.prefixes, terms + other.terms)

    companion object {
        val EMPTY = JsonLdContext(null, emptyMap(), emptyMap())

        /** Parses a context document (`{"@context": {...}}`) or a bare context object. */
        fun parse(json: String): JsonLdContext {
            val root = JSONObject(json)
            return fromObject(root.optJSONObject("@context") ?: root)
        }

        fun fromObject(ctx: JSONObject): JsonLdContext {
            val prefixes = HashMap<String, String>()
            val raw = ctx.keys().asSequence().toList()
            for (k in raw) {
                if (k.startsWith("@")) continue
                val v = ctx.opt(k)
                if (v is String && (v.endsWith("#") || v.endsWith("/"))) prefixes[k] = v
            }
            val shell = JsonLdContext(ctx.optString("@vocab").takeIf { it.isNotEmpty() }, prefixes, emptyMap())
            val terms = HashMap<String, Def>()
            for (k in raw) {
                if (k.startsWith("@")) continue
                when (val v = ctx.opt(k)) {
                    null, JSONObject.NULL -> terms[k] = Def(null, null, null, ignored = true)
                    is String -> terms[k] = Def(shell.expandAlias(v), null, null)
                    is JSONObject -> terms[k] = Def(
                        v.optString("@id").takeIf { it.isNotEmpty() }?.let { shell.expandAlias(it) },
                        v.optString("@type").takeIf { it.isNotEmpty() }?.let { shell.expandType(it) },
                        v.optString("@container").takeIf { it.isNotEmpty() },
                    )
                    else -> {}
                }
            }
            return JsonLdContext(shell.vocab, prefixes, terms)
        }

        /** Context of one payload: [base] (bundled) plus an embedded `@context` object or array of them. URL entries are skipped. */
        fun forPayload(base: JsonLdContext, payloadContext: Any?): JsonLdContext = when (payloadContext) {
            is JSONObject -> base.plus(fromObject(payloadContext))
            is JSONArray -> (0 until payloadContext.length()).fold(base) { acc, i -> forPayload(acc, payloadContext.opt(i)) }
            else -> base
        }
    }

    private fun expandAlias(v: String): String {
        val colon = v.indexOf(':')
        if (colon > 0) prefixes[v.substring(0, colon)]?.let { return it + v.substring(colon + 1) }
        return v
    }
}
