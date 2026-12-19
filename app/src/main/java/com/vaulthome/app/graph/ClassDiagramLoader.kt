package com.vaulthome.app.graph

/** Result of building the class diagram from the vault graph. */
data class ClassDiagramLoad(
    val diagram: ClassDiagram,
    val triples: Int,
    val elapsedMs: Double,
    val error: String? = null,
)

/**
 * Reads every triple of the in-memory vault graph (union of the per-file named graphs, which vault-graph
 * exposes as the default graph) through SPARQL, paged so vault-graph's 10,000-row cap never truncates it,
 * with the object kind (IRI / blank node / literal) kept.
 */
object ClassDiagramLoader {
    const val PAGE = 5000

    fun pageQuery(offset: Int, limit: Int = PAGE): String =
        "SELECT ?s ?p ?o ?k WHERE { ?s ?p ?o . " +
            "BIND(IF(isLiteral(?o), \"L\", IF(isBlank(?o), \"B\", \"I\")) AS ?k) " +
            "BIND(IF(isBlank(?s), \"b\", \"n\") AS ?sk) } ORDER BY ?sk ?s ?p ?o ?k LIMIT $limit OFFSET $offset"

    fun triplesOfInstance(iri: String): String {
        val term = if (iri.startsWith("_:")) iri else "<${iri.replace(">", "%3E")}>"
        return "SELECT ?p ?o WHERE { $term ?p ?o } ORDER BY ?p ?o"
    }

    fun loadAll(query: (String) -> List<List<String>>): List<DiagramTriple> {
        val out = ArrayList<DiagramTriple>()
        var offset = 0
        while (true) {
            val rows = query(pageQuery(offset))
            for (r in rows) {
                if (r.size < 3) continue
                val kind = when (r.getOrNull(3)) {
                    "L" -> TermKind.LITERAL
                    "B" -> TermKind.BLANK
                    else -> TermKind.IRI
                }
                val s = r[0]
                out += DiagramTriple(if (s.startsWith("_:")) s else s, r[1], r[2], kind)
            }
            if (rows.size < PAGE) break
            offset += PAGE
            if (offset > 2_000_000) break
        }
        return out
    }

    fun load(backend: VaultGraphBackend?): ClassDiagramLoad {
        if (backend == null) return ClassDiagramLoad(ClassDiagram.EMPTY, 0, 0.0, "The graph is not loaded yet.")
        val t0 = System.nanoTime()
        return try {
            val triples = loadAll { backend.query(it) }
            ClassDiagramLoad(ClassDiagramExtractor.extract(triples), triples.size, (System.nanoTime() - t0) / 1e6)
        } catch (e: Exception) {
            ClassDiagramLoad(ClassDiagram.EMPTY, 0, (System.nanoTime() - t0) / 1e6, TtlGraphLoader.errorText(e))
        }
    }

    /** Outgoing triples of one instance, for the inspector's instance detail. */
    fun instanceTriples(backend: VaultGraphBackend?, iri: String): List<Pair<String, String>> {
        if (backend == null) return emptyList()
        return runCatching { backend.query(triplesOfInstance(iri)).map { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } } }
            .getOrDefault(emptyList())
    }
}
