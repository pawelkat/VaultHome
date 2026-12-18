package com.vaulthome.app.graph

/** One triple of a file's named graph, as vault-graph's `query` returns the terms. */
data class GraphTriple(val subject: String, val predicate: String, val obj: String)

data class TripleInspectResult(
    val path: String,
    val graphIri: String,
    val triples: List<GraphTriple>,
    val elapsedMs: Double,
    val error: String? = null,
) {
    /** True when the query hit vault-graph's 10,000-row cap, so the list may be incomplete. */
    val truncated: Boolean get() = triples.size >= TripleInspector.MAX_ROWS
}

/**
 * Triple inspector: the triples of one file's named graph `urn:vault:file:<encoded path>`.
 * The path encoding mirrors vault-graph's `encode_path`: UTF-8 bytes outside `[A-Za-z0-9-._~/:]\` are
 * percent-encoded (`%XX`, upper-case hex), so spaces, umlauts, `#`, `?` etc. give the exact graph IRI.
 */
object TripleInspector {
    const val MAX_ROWS = 10_000
    private const val PREFIX = "urn:vault:file:"

    fun encodePath(path: String): String {
        val sb = StringBuilder()
        for (b in path.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (c < 128 && (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-._~/:")) sb.append(ch)
            else sb.append('%').append("%02X".format(c))
        }
        return sb.toString()
    }

    fun fileGraphIri(path: String): String = PREFIX + encodePath(path)

    fun sparql(path: String): String =
        "SELECT ?s ?p ?o WHERE { GRAPH <${fileGraphIri(path)}> { ?s ?p ?o } } ORDER BY ?s ?p ?o"

    fun inspect(backend: VaultGraphBackend?, path: String): TripleInspectResult {
        val iri = fileGraphIri(path)
        if (backend == null) return TripleInspectResult(path, iri, emptyList(), 0.0, "The graph is not loaded yet.")
        val t0 = System.nanoTime()
        return try {
            val rows = backend.query(sparql(path))
            TripleInspectResult(path, iri, rows.map { GraphTriple(it.getOrElse(0) { "" }, it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }, (System.nanoTime() - t0) / 1e6)
        } catch (e: Exception) {
            TripleInspectResult(path, iri, emptyList(), (System.nanoTime() - t0) / 1e6, TtlGraphLoader.errorText(e))
        }
    }

    /**
     * Prefixes shortened in the Turtle output. The namespaces are the ones declared with `@prefix` in the
     * vault-ontology files (VaultHome assets and test resources), plus `tag:` from vault-graph's fixed CURIE
     * prefix map (`resolve.rs`).
     */
    val PREFIXES: List<Pair<String, String>> = listOf(
        "vault" to "https://pawelkat.github.io/vault-ontology/ns#",
        "vid" to "https://pawelkat.github.io/vault-ontology/id/",
        "tag" to "https://pawelkat.github.io/vault-ontology/tag/",
        "zorg" to "https://pawelkat.github.io/vault-ontology/zorg#",
        "vshape" to "https://pawelkat.github.io/vault-ontology/shapes#",
        "rdf" to "http://www.w3.org/1999/02/22-rdf-syntax-ns#",
        "rdfs" to "http://www.w3.org/2000/01/rdf-schema#",
        "owl" to "http://www.w3.org/2002/07/owl#",
        "skos" to "http://www.w3.org/2004/02/skos/core#",
        "xsd" to "http://www.w3.org/2001/XMLSchema#",
        "sh" to "http://www.w3.org/ns/shacl#",
        "dcterms" to "http://purl.org/dc/terms/",
        "saref" to "https://saref.etsi.org/core/",
    )

    const val RDF_TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type"

    /** A prefixed-name local part that needs no escaping: letters, digits, `_`, `-`, inner `.`. */
    private val SIMPLE_LOCAL = Regex("^[A-Za-z0-9_](?:[A-Za-z0-9_.\\-]*[A-Za-z0-9_\\-])?$")

    private fun isBlank(t: String) = t.startsWith("_:")
    private fun looksLikeIri(t: String) = !isBlank(t) && Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:").containsMatchIn(t)

    /** `prefix:local` if [iri] is in a known namespace with a simple local part, else null. */
    fun prefixed(iri: String): Pair<String, String>? {
        for ((p, ns) in PREFIXES) {
            if (!iri.startsWith(ns) || iri.length == ns.length) continue
            val local = iri.substring(ns.length)
            if (SIMPLE_LOCAL.matches(local)) return p to "$p:$local"
        }
        return null
    }

    private fun iriTerm(iri: String, used: MutableSet<String>): String {
        val p = prefixed(iri) ?: return "<$iri>"
        used += p.first
        return p.second
    }

    private fun escapeLiteral(s: String): String = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
    }

    private fun subjectTerm(t: String, used: MutableSet<String>): String = when {
        isBlank(t) -> t
        looksLikeIri(t) -> iriTerm(t, used)
        else -> "<$t>"
    }

    private fun predicateTerm(t: String, used: MutableSet<String>): String =
        if (t == RDF_TYPE) "a" else subjectTerm(t, used)

    private fun objectTerm(t: String, used: MutableSet<String>): String = when {
        isBlank(t) -> t
        looksLikeIri(t) -> iriTerm(t, used)
        else -> "\"" + escapeLiteral(t) + "\""
    }

    /**
     * Turtle-like text: `@prefix` lines for the prefixes actually used, then one block per subject (subjects in
     * order), with `a` (rdf:type) first, predicates grouped with `;` and their objects with `,`.
     *
     * vault-graph returns literal values without datatype or language tag, and returns IRIs without brackets, so an
     * object that looks like an IRI (`scheme:...`) is written as an IRI and anything else as a quoted literal.
     */
    fun turtle(triples: List<GraphTriple>): String {
        if (triples.isEmpty()) return ""
        val used = sortedSetOf<String>()
        val bySubject = LinkedHashMap<String, LinkedHashMap<String, MutableList<String>>>()
        for (t in triples.sortedWith(compareBy({ it.subject }, { it.predicate != RDF_TYPE }, { it.predicate }, { it.obj }))) {
            val preds = bySubject.getOrPut(t.subject) { LinkedHashMap() }
            val objs = preds.getOrPut(t.predicate) { mutableListOf() }
            if (t.obj !in objs) objs += t.obj
        }
        val body = StringBuilder()
        for ((subject, preds) in bySubject) {
            body.append(subjectTerm(subject, used)).append('\n')
            val lines = preds.map { (p, objs) ->
                "    " + predicateTerm(p, used) + " " + objs.joinToString(", ") { objectTerm(it, used) }
            }
            body.append(lines.joinToString(" ;\n")).append(" .\n")
        }
        val head = PREFIXES.filter { it.first in used }.joinToString("") { "@prefix ${it.first}: <${it.second}> .\n" }
        return (if (head.isEmpty()) "" else head + "\n") + body.toString().trimEnd('\n')
    }

    /** Kept for callers of the old line format; same Turtle-like text as [turtle]. */
    fun lines(triples: List<GraphTriple>): String = turtle(triples)

    /** What the Copy button puts on the clipboard: comments with the path and graph, then the Turtle-like text. */
    fun copyText(r: TripleInspectResult): String =
        "# ${r.path}\n# ${r.graphIri}\n" + turtle(r.triples) + "\n"

    const val NOTE_IRI_PREFIX = "urn:vault:note:"

    /**
     * Vault-relative path of a note IRI `urn:vault:note:<encoded path>` (vault-graph's path-based note IRI,
     * percent-encoded like [encodePath]); null for any other IRI.
     */
    fun notePathOf(iri: String): String? {
        if (!iri.startsWith(NOTE_IRI_PREFIX) || iri.length == NOTE_IRI_PREFIX.length) return null
        val enc = iri.substring(NOTE_IRI_PREFIX.length)
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < enc.length) {
            val c = enc[i]
            if (c == '%' && i + 2 < enc.length) {
                val v = enc.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) { bytes.write(v); i += 3; continue }
            }
            val cp = enc.substring(i, enc.offsetByCodePoints(i, 1))
            bytes.write(cp.toByteArray(Charsets.UTF_8))
            i += cp.length
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }
}
