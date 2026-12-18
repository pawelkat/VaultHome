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
 * The path encoding mirrors vault-graph's `encode_path`: UTF-8 bytes outside `[A-Za-z0-9-._~/:]` are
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

    private fun isBlank(t: String) = t.startsWith("_:")
    private fun looksLikeIri(t: String) = !isBlank(t) && Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:").containsMatchIn(t)

    private fun term(t: String, allowLiteral: Boolean): String = when {
        isBlank(t) -> t
        looksLikeIri(t) -> "<$t>"
        allowLiteral -> "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
        else -> t
    }

    /**
     * One line per triple: `<s> <p> "o" .` Objects that are not IRIs or blank nodes are written as quoted
     * literals. vault-graph returns literal values without their datatype or language tag, so these lines are
     * N-Triples-like, not always exact N-Triples.
     */
    fun lines(triples: List<GraphTriple>): String =
        triples.joinToString("\n") { "${term(it.subject, false)} ${term(it.predicate, false)} ${term(it.obj, true)} ." }

    fun copyText(r: TripleInspectResult): String =
        "# ${r.path}\n# ${r.graphIri}\n" + lines(r.triples)
}
