package com.vaulthome.app.graph

/**
 * Class-diagram (UML) view of the vault ontology schema for the Graph page.
 *
 * The canvas shows only the ontology structure: classes (owl:Class / rdfs:Class), inheritance
 * (rdfs:subClassOf), datatype attributes (rdfs:domain / rdfs:range) and object relations
 * (object properties drawn domain -> range). Instances are never placed on the canvas; they are only
 * listed in the inspector of one selected class.
 *
 * Pure Kotlin over [DiagramTriple]s, unit-tested without the native library. [ClassDiagramLoader]
 * fetches the triples from the in-memory vault graph through SPARQL.
 */

enum class TermKind { IRI, BLANK, LITERAL }

/** One triple; [oKind] tells IRIs, blank nodes and literals apart (vault-graph's query drops datatypes). */
data class DiagramTriple(val s: String, val p: String, val o: String, val oKind: TermKind = TermKind.IRI) {
    val sBlank: Boolean get() = s.startsWith("_:")
}

/** Colour / filter axis, same rules as zMonitor's graph. */
enum class DiagramAxis(val label: String) {
    HARDWARE("Hardware"),
    AGENT("Agents"),
    SOFTWARE("Software"),
    PROJECT("Projects"),
    SYNC("Sync"),
    DRIFT("Drift"),
    OTHER("Other"),
}

/** Namespace badge shown in a class header. */
enum class DiagramNamespace(val prefix: String, val ns: String) {
    VAULT("vault", "https://pawelkat.github.io/vault-ontology/ns#"),
    ZORG("zorg", "https://pawelkat.github.io/vault-ontology/zorg#"),
    SAREF("saref", "https://saref.etsi.org/core/"),
    OTHER("ext", "");

    companion object {
        fun of(iri: String): DiagramNamespace = entries.firstOrNull { it.ns.isNotEmpty() && iri.startsWith(it.ns) } ?: OTHER
    }
}

data class DiagramAttribute(
    val property: String,
    val name: String,
    /** Range as a short name: `string`, `boolean`, `WorkStatus`, ... */
    val range: String,
    /** Declaring class, when inherited from a superclass. */
    val inheritedFrom: String? = null,
)

data class DiagramClass(
    val iri: String,
    val name: String,
    val label: String,
    val comment: String?,
    val namespace: DiagramNamespace,
    val axis: DiagramAxis,
    val superClasses: List<String>,
    val subClasses: List<String>,
    val attributes: List<DiagramAttribute>,
    /** Instances typed as this class or any subclass (only shown in the selected class inspector). */
    val instanceCount: Int,
)

enum class DiagramEdgeKind { SUBCLASS, RELATION }

/** [SUBCLASS]: [from] is the subclass, [to] the superclass (the hollow triangle sits at [to]). */
data class DiagramEdge(
    val from: String,
    val to: String,
    val kind: DiagramEdgeKind,
    val label: String = "",
    val property: String? = null,
)

data class DiagramInstance(
    val iri: String,
    val label: String,
    val types: List<String>,
    val notePath: String?,
)

data class ClassDiagram(
    val classes: List<DiagramClass>,
    val edges: List<DiagramEdge>,
    /** class IRI -> its instances (direct and through subclasses), sorted by label. */
    val instancesByClass: Map<String, List<DiagramInstance>>,
) {
    val byIri: Map<String, DiagramClass> = classes.associateBy { it.iri }

    fun instancesOf(iri: String): List<DiagramInstance> = instancesByClass[iri].orEmpty()

    /** Classes one connector away from [iri], plus [iri] itself. */
    fun neighborhood(iri: String): Set<String> {
        val out = linkedSetOf(iri)
        for (e in edges) {
            if (e.from == iri) out += e.to
            if (e.to == iri) out += e.from
        }
        return out
    }

    companion object {
        val EMPTY = ClassDiagram(emptyList(), emptyList(), emptyMap())
    }
}

object ClassDiagramExtractor {
    const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    const val RDFS = "http://www.w3.org/2000/01/rdf-schema#"
    const val OWL = "http://www.w3.org/2002/07/owl#"
    const val XSD = "http://www.w3.org/2001/XMLSchema#"
    const val SKOS = "http://www.w3.org/2004/02/skos/core#"
    const val VAULT = "https://pawelkat.github.io/vault-ontology/ns#"

    const val TYPE = RDF + "type"
    const val SUBCLASS = RDFS + "subClassOf"
    const val LABEL = RDFS + "label"
    const val COMMENT = RDFS + "comment"
    const val DOMAIN = RDFS + "domain"
    const val RANGE = RDFS + "range"
    const val UNION = OWL + "unionOf"
    const val FIRST = RDF + "first"
    const val REST = RDF + "rest"
    val NIL = RDF + "nil"

    private val SCHEMA_TYPES = setOf(
        OWL + "Class", RDFS + "Class", OWL + "ObjectProperty", OWL + "DatatypeProperty", OWL + "AnnotationProperty",
        OWL + "Ontology", RDF + "Property", OWL + "Restriction",
    )

    fun localName(iri: String): String {
        if (iri.startsWith("_:")) return iri
        val cut = maxOf(iri.lastIndexOf('#'), iri.lastIndexOf('/'))
        return if (cut >= 0 && cut < iri.length - 1) iri.substring(cut + 1) else iri
    }

    private fun rangeName(iri: String): String = when {
        iri.startsWith(XSD) -> localName(iri)
        iri == RDFS + "Literal" -> "literal"
        iri == RDF + "langString" -> "string"
        else -> localName(iri)
    }

    /** Expand a domain / range node: a named class, or the members of an owl:unionOf list. */
    private fun expand(node: String, bySubject: Map<String, List<DiagramTriple>>, depth: Int = 0): List<String> {
        if (!node.startsWith("_:")) return listOf(node)
        if (depth > 8) return emptyList()
        val result = mutableListOf<String>()
        for (u in bySubject[node].orEmpty().filter { it.p == UNION }) {
            var cur = u.o
            var guard = 0
            while (cur != NIL && guard++ < 200) {
                val items = bySubject[cur].orEmpty()
                items.filter { it.p == FIRST }.forEach { result += expand(it.o, bySubject, depth + 1) }
                cur = items.firstOrNull { it.p == REST }?.o ?: break
            }
        }
        return result
    }

    private fun axisOf(closure: Set<String>, asserted: List<String>): DiagramAxis {
        val names = closure.map { localName(it) }.toSet()
        fun has(vararg n: String) = n.any { it in names }
        if (has("DriftFinding")) return DiagramAxis.DRIFT
        if (has("ZorgAgent", "IntelligentAgent", "AutonomousAgent", "ToolWorker", "ChatProvider", "AskProvider")) return DiagramAxis.AGENT
        if (has("ZenohRouter", "RouterLink", "VaultEventsHub", "VaultEventsAgent", "SyncPeer") ||
            asserted.any { localName(it).endsWith("Router") }
        ) return DiagramAxis.SYNC
        if (has("Project", "Task", "Issue", "WorkItem", "Decision", "Requirement", "Artifact", "TestRun", "Baseline", "Milestone")) return DiagramAxis.PROJECT
        val softwareAsserted = asserted.any { localName(it) in setOf("Software", "SoftwareRelease") }
        if (has("Device", "InventoryItem", "Hardware", "HardwareComponent") && !softwareAsserted) return DiagramAxis.HARDWARE
        if (has("Software", "SoftwareRelease", "HostedService", "Service", "Worker", "Model", "Skill", "Tool", "SearchIndex")) return DiagramAxis.SOFTWARE
        return DiagramAxis.OTHER
    }

    fun extract(triples: List<DiagramTriple>): ClassDiagram {
        val bySubject: Map<String, List<DiagramTriple>> = triples.groupBy { it.s }
        val types = HashMap<String, MutableSet<String>>()
        for (t in triples) if (t.p == TYPE) types.getOrPut(t.s) { linkedSetOf() } += t.o

        val classIris = linkedSetOf<String>()
        for ((s, ts) in types) if (!s.startsWith("_:") && ts.any { it == OWL + "Class" || it == RDFS + "Class" }) classIris += s
        val supers = HashMap<String, MutableSet<String>>()
        for (t in triples) if (t.p == SUBCLASS && !t.sBlank && t.oKind == TermKind.IRI) {
            supers.getOrPut(t.s) { linkedSetOf() } += t.o
            classIris += t.s
            classIris += t.o
        }

        data class Prop(val iri: String, val datatype: Boolean, val domains: List<String>, val ranges: List<String>)
        val props = mutableListOf<Prop>()
        for ((s, ts) in types) {
            if (s.startsWith("_:")) continue
            val isData = OWL + "DatatypeProperty" in ts
            val isObj = OWL + "ObjectProperty" in ts
            if (!isData && !isObj) continue
            val domains = bySubject[s].orEmpty().filter { it.p == DOMAIN }.flatMap { expand(it.o, bySubject) }.distinct()
            val ranges = bySubject[s].orEmpty().filter { it.p == RANGE }.flatMap { expand(it.o, bySubject) }.distinct()
            props += Prop(s, isData && !isObj, domains, ranges)
        }
        for (p in props) {
            for (d in p.domains) classIris += d
            if (!p.datatype) for (r in p.ranges) if (!r.startsWith(XSD) && r != RDFS + "Literal") classIris += r
        }

        fun literals(iri: String, p: String) =
            bySubject[iri].orEmpty().filter { it.p == p && it.oKind == TermKind.LITERAL }.map { it.o.trim() }.filter { it.isNotEmpty() }
        fun labelOf(iri: String): String =
            literals(iri, LABEL).minOrNull() ?: literals(iri, SKOS + "prefLabel").minOrNull() ?: localName(iri)

        val closureCache = HashMap<String, Set<String>>()
        fun closure(c: String): Set<String> = closureCache.getOrPut(c) {
            val seen = linkedSetOf(c)
            val stack = ArrayDeque(listOf(c))
            while (stack.isNotEmpty()) {
                val x = stack.removeLast()
                for (sup in supers[x].orEmpty()) if (seen.add(sup)) stack.addLast(sup)
            }
            seen
        }

        val ownAttrs = HashMap<String, MutableList<DiagramAttribute>>()
        val edges = mutableListOf<DiagramEdge>()
        for (p in props.sortedBy { localName(it.iri) }) {
            if (p.datatype) {
                val range = p.ranges.firstOrNull()?.let { rangeName(it) } ?: "literal"
                for (d in p.domains) ownAttrs.getOrPut(d) { mutableListOf() } += DiagramAttribute(p.iri, localName(p.iri), range)
            } else {
                for (d in p.domains) for (r in p.ranges) {
                    if (d in classIris && r in classIris) edges += DiagramEdge(d, r, DiagramEdgeKind.RELATION, localName(p.iri), p.iri)
                }
            }
        }
        for ((sub, sups) in supers) for (sup in sups) if (sub in classIris && sup in classIris) edges += DiagramEdge(sub, sup, DiagramEdgeKind.SUBCLASS)

        val subs = HashMap<String, MutableSet<String>>()
        for ((sub, sups) in supers) for (sup in sups) subs.getOrPut(sup) { linkedSetOf() } += sub

        // Instances: typed subjects that are not schema terms.
        val instances = mutableListOf<DiagramInstance>()
        for ((s, ts) in types) {
            if (s.startsWith("_:") || s in classIris) continue
            if (ts.any { it in SCHEMA_TYPES }) continue
            val asserted = ts.filter { !it.startsWith(OWL) && !it.startsWith(RDFS) && !it.startsWith(RDF) }.sorted()
            if (asserted.isEmpty()) continue
            val note = TripleInspector.notePathOf(s)
            val label = literals(s, LABEL).minOrNull()
                ?: literals(s, VAULT + "title").minOrNull()
                ?: literals(s, VAULT + "name").minOrNull()
                ?: literals(s, SKOS + "prefLabel").minOrNull()
                ?: note?.substringAfterLast('/')?.removeSuffix(".md")
                ?: localName(s)
            val notePath = note ?: literals(s, VAULT + "vaultNote").firstOrNull { it.endsWith(".md") }
            instances += DiagramInstance(s, label, asserted, notePath)
        }

        val instancesByClass = HashMap<String, List<DiagramInstance>>()
        val instClosure = instances.associateWith { inst -> inst.types.flatMap { closure(it) }.toSet() }
        for (c in classIris) {
            val list = instances.filter { c in instClosure.getValue(it) }.sortedWith(compareBy({ it.label.lowercase() }, { it.iri }))
            if (list.isNotEmpty()) instancesByClass[c] = list
        }

        val classes = classIris.map { c ->
            val own = ownAttrs[c].orEmpty().distinctBy { it.property }.sortedBy { it.name }
            val inherited = closure(c).filter { it != c }.sorted().flatMap { sup ->
                ownAttrs[sup].orEmpty().distinctBy { it.property }.sortedBy { it.name }.map { it.copy(inheritedFrom = sup) }
            }.filter { inh -> own.none { it.property == inh.property } }.distinctBy { it.property }
            DiagramClass(
                iri = c,
                name = localName(c),
                label = labelOf(c),
                comment = literals(c, COMMENT).firstOrNull(),
                namespace = DiagramNamespace.of(c),
                axis = axisOf(closure(c), listOf(c)),
                superClasses = supers[c].orEmpty().filter { it in classIris }.sorted(),
                subClasses = subs[c].orEmpty().filter { it in classIris }.sorted(),
                attributes = own + inherited,
                instanceCount = instancesByClass[c]?.size ?: 0,
            )
        }.sortedWith(compareBy({ it.name.lowercase() }, { it.iri }))

        return ClassDiagram(
            classes,
            edges.distinct().sortedWith(compareBy({ it.kind.ordinal }, { it.from }, { it.to }, { it.label })),
            instancesByClass,
        )
    }
}
