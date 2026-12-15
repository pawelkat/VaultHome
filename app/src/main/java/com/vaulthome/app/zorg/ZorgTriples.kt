package com.vaulthome.app.zorg

import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.ttl.TurtleTermKind

/** One RDF statement with strings as Oxigraph's `QueryRows` gives them: an IRI as is, a literal as its lexical value. */
data class ZTriple(val s: String, val p: String, val o: String, val objectIsLiteral: Boolean)

/**
 * The Zorg graph as plain triples, for the Kotlin evaluator ([KotlinZorgEngine]) that runs where Oxigraph is not
 * shipped (release builds, JVM unit tests). Built from the app's own Turtle parser; RDF collections are dropped
 * (no query here reads them) and blank nodes keep the parser's labels.
 */
class ZorgTriples(
    val triples: List<ZTriple>,
    /** Statements from files whose name starts with [LIVE_PREFIX] (live caps documents). */
    val live: Set<ZTriple> = emptySet(),
    /** Statements from every other file; a statement can be in both. Defaults to everything not live. */
    static: Set<ZTriple>? = null,
) {
    val static: Set<ZTriple> = static ?: (triples.toSet() - live)
    private val bySubject: Map<String, List<ZTriple>> = triples.groupBy { it.s }
    private val byPredicate: Map<String, List<ZTriple>> = triples.groupBy { it.p }

    val size: Int get() = triples.size

    fun objects(s: String, p: String): List<String> = bySubject[s].orEmpty().filter { it.p == p }.map { it.o }.distinct()

    fun about(s: String): List<ZTriple> = bySubject[s].orEmpty()

    fun withPredicate(p: String): List<ZTriple> = byPredicate[p].orEmpty()

    fun subjects(p: String, o: String): List<String> = byPredicate[p].orEmpty().filter { it.o == o }.map { it.s }.distinct()

    /** [cls] and every class below it through rdfs:subClassOf (reflexive, transitive), like `rdfs:subClassOf*`. */
    fun subClassesOf(cls: String): Set<String> {
        val down = HashMap<String, MutableList<String>>()
        for (t in withPredicate(Z.SUBCLASS)) if (!t.objectIsLiteral) down.getOrPut(t.o) { ArrayList() } += t.s
        val out = LinkedHashSet<String>()
        val todo = ArrayDeque(listOf(cls))
        while (todo.isNotEmpty()) {
            val c = todo.removeFirst()
            if (out.add(c)) down[c]?.let(todo::addAll)
        }
        return out
    }

    /** Subjects with an asserted rdf:type in [classes]. */
    fun instancesOf(classes: Set<String>): Set<String> =
        withPredicate(Turtle.RDF_TYPE).filter { it.o in classes }.mapTo(LinkedHashSet()) { it.s }

    companion object {
        /** File names (named graphs) of live caps documents; the Ask providers query lets their values win. */
        const val LIVE_PREFIX = "live/"

        fun parse(files: List<OntologySourceFile>): ZorgTriples {
            val out = ArrayList<ZTriple>()
            val live = HashSet<ZTriple>()
            val static = HashSet<ZTriple>()
            for (f in files) {
                val into = if (f.name.startsWith(LIVE_PREFIX)) live else static
                val doc = Turtle.parse(f.text)
                for (t in doc.triples) {
                    val s = t.subject.resolvedIri ?: continue
                    val p = t.predicate.resolvedIri ?: continue
                    val o = t.obj
                    when (o.kind) {
                        TurtleTermKind.Literal -> ZTriple(s, p, lexical(o.display), true).let { out += it; into += it }
                        TurtleTermKind.Collection -> Unit
                        else -> ZTriple(s, p, o.resolvedIri ?: o.display, false).let { out += it; into += it }
                    }
                }
            }
            return ZorgTriples(out.distinct(), live, static)
        }

        /** `"2026-12-14"^^xsd:date` -> `2026-12-14`, `"S24 Ultra"@en` -> `S24 Ultra`, `true` -> `true`. */
        fun lexical(display: String): String {
            val q = when {
                display.startsWith("\"\"\"") -> "\"\"\""
                display.startsWith("'''") -> "'''"
                display.startsWith("\"") -> "\""
                display.startsWith("'") -> "'"
                else -> return display
            }
            val sb = StringBuilder()
            var i = q.length
            while (i < display.length) {
                if (display.startsWith(q, i)) break
                val c = display[i]
                if (c == '\\' && i + 1 < display.length) {
                    when (val n = display[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> if (i + 6 <= display.length) { sb.append(display.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                        else -> sb.append(n)
                    }
                    i += 2
                } else {
                    sb.append(c); i++
                }
            }
            return sb.toString()
        }
    }
}
