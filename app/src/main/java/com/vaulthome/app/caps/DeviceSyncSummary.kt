package com.vaulthome.app.caps

/**
 * Compact device summary of the sync status and software inventory in a caps document (vault-ontology #20),
 * for the Devices page cards. Every caption comes from the ontology (skos:prefLabel, else rdfs:label); the
 * bundled SHACL shapes give the field order (sh:order). Missing fields are left out, never shown as errors,
 * so documents from older publishers simply produce fewer lines.
 */
data class SyncLine(val key: String, val label: String, val value: String, val timeMs: Long? = null, val help: String? = null, val warn: Boolean = false)

data class SoftwareRow(
    val name: String,
    /** Release label from the ontology ("vault-searchd f10d3a4"), or null when the publisher named no release. */
    val version: String?,
    /** "Running" / not, with the ontology label; null when the publisher left running out. */
    val running: Boolean?,
    val runningLabel: String,
    val startedAtMs: Long?,
    val startedLabel: String,
)

data class DeviceSyncSummary(
    /** Ontology label of the status class ("Agent sync status" / "Hub sync status"). */
    val statusTitle: String?,
    val status: List<SyncLine>,
    /** Catch-up progress while catching up. */
    val progress: CapsProgress?,
    val softwareTitle: String?,
    val software: List<SoftwareRow>,
) {
    val isEmpty: Boolean get() = status.isEmpty() && software.isEmpty() && progress == null

    companion object {
        val EMPTY = DeviceSyncSummary(null, emptyList(), null, null, emptyList())

        fun of(vararg docs: CapsDoc?): DeviceSyncSummary = of(docs.toList(), CapsOntologyLoader.bundledTerms, CapsDisplayHints.bundled)

        fun of(docs: List<CapsDoc?>, terms: OntologyTerms, hints: CapsDisplayHints): DeviceSyncSummary {
            val nodes = docs.filterNotNull().flatMap { CapsRules.flatten(it.nodes) }
            val agent = nodes.firstOrNull { it.hasType("AgentSyncStatus") }
            val hub = nodes.firstOrNull { it.hasType("HubSyncStatus") }
            val statusNode = agent ?: hub
            val lines = ArrayList<SyncLine>()
            var progress: CapsProgress? = null
            if (statusNode != null) {
                val ordered = hints.order(statusNode.fields.map { it.key })
                for (key in ordered) {
                    val f = statusNode.fields.firstOrNull { it.key == key } ?: continue
                    if (key in SOURCE_FIELDS || key in PROGRESS_FIELDS) continue
                    val v = f.values.firstOrNull() ?: continue
                    if (key == "catchUpState") {
                        lines += SyncLine(key, f.label, v.text, help = f.help, warn = (v as? CapsValue.Term)?.wire == "CatchUpError")
                        if ((v as? CapsValue.Term)?.wire == "CatchUpRunning" || v.text == "CatchUpRunning") progress = statusNode.progress.firstOrNull()
                        continue
                    }
                    val time = (v as? CapsValue.Time)?.epochMs
                    lines += SyncLine(key, f.label, v.text, timeMs = time, help = f.help)
                }
            }
            val entries = nodes.filter { it.hasType("InstalledSoftware") }.distinctBy { it.id ?: it.shortId }
            val rows = entries.map { n ->
                val program = n.fields.firstOrNull { it.key == "software" }?.values?.firstOrNull()
                val release = n.fields.firstOrNull { it.key == "release" }?.values?.firstOrNull()
                val run = n.fields.firstOrNull { it.key == "running" }?.values?.firstOrNull() as? CapsValue.Flag
                val started = n.fields.firstOrNull { it.key == "startedAt" }?.values?.firstOrNull() as? CapsValue.Time
                SoftwareRow(
                    name = program?.text ?: n.title,
                    version = release?.let { releaseText(it) },
                    running = run?.value,
                    runningLabel = terms.label(VAULT_NS + "running") ?: "running",
                    startedAtMs = started?.epochMs?.takeIf { run?.value != false },
                    startedLabel = terms.label(VAULT_NS + "startedAt") ?: "startedAt",
                )
            }.sortedBy { it.name.lowercase() }
            return DeviceSyncSummary(
                statusTitle = statusNode?.types?.firstOrNull { it.wire == "AgentSyncStatus" || it.wire == "HubSyncStatus" }?.label,
                status = lines,
                progress = progress,
                softwareTitle = terms.label(VAULT_NS + "SoftwareInventory"),
                software = rows,
            )
        }

        /**
         * Ontology label of the release when software.ttl names it; otherwise, for a release IRI of the
         * pattern vid:release-<program>-<build> that has no label yet (a new build), "<program> <build>"
         * instead of the raw "release-..." id.
         */
        fun releaseText(v: CapsValue): String {
            val link = v as? CapsValue.Link ?: return v.text
            if (CapsOntologyLoader.bundledTerms.label(link.iri) != null) return v.text
            val local = link.iri.removePrefix(VAULT_ID_NS)
            val m = Regex("^release-(.+)-([0-9a-f]{7,40}|b[0-9]+)$").find(local) ?: return v.text
            return m.groupValues[1] + " " + m.groupValues[2]
        }

        private val SOURCE_FIELDS = setOf("observedAt", "snapshotOf", "publishedOn", "syncProgram")
        private val PROGRESS_FIELDS = setOf("catchUpDone", "catchUpTotal")
    }
}

/** sh:order of caps fields, read from the bundled SHACL shapes (sync-status and software-inventory). */
class CapsDisplayHints(private val order: Map<String, Double>) {
    fun orderOf(key: String): Double? = order[key]

    private val groups = HashMap<String, String>()

    /** Label of the sh:group of [key] ("Activity", "Catch-up", ...), or null. */
    fun groupOf(key: String): String? = groupMap[key]

    private val groupMap: Map<String, String> get() = groups

    internal fun putGroup(key: String, label: String) { groups.putIfAbsent(key, label) }

    /** [keys] sorted by sh:order; keys without a hint keep their published order after the hinted ones. */
    fun order(keys: List<String>): List<String> =
        keys.withIndex().sortedWith(compareBy({ order[it.value] ?: (1000.0 + it.index) })).map { it.value }

    companion object {
        val bundled: CapsDisplayHints by lazy {
            val map = HashMap<String, Double>()
            for (name in listOf("caps/sync-status.shacl.ttl", "caps/software-inventory.shacl.ttl")) {
                val text = CapsOntologyLoader.resourceText(name) ?: continue
                runCatching { parseInto(text, map) }
            }
            CapsDisplayHints(map).also { h -> groupSink.forEach { (k, v) -> h.putGroup(k, v) } }
        }

        /** Property shapes are blank nodes with sh:path and sh:order; the path's vault:jsonField is the JSON key. */
        private val groupSink = HashMap<String, String>()

        fun parseInto(turtle: String, out: MutableMap<String, Double>) {
            val doc = com.vaulthome.app.ttl.Turtle.parse(turtle)
            val sh = "http://www.w3.org/ns/shacl#"
            val paths = HashMap<String, String>()
            val orders = HashMap<String, Double>()
            for (t in doc.triples) {
                val s = t.subject.resolvedIri ?: t.subject.display
                when (t.predicate.resolvedIri) {
                    sh + "path" -> t.obj.resolvedIri?.let { paths[s] = it }
                    sh + "order" -> OntologyTerms.literalText(t.obj.display).toDoubleOrNull()?.let { orders[s] = it }
                }
            }
            val groupOfShape = HashMap<String, String>()
            val groupLabels = HashMap<String, String>()
            for (t in doc.triples) {
                val s = t.subject.resolvedIri ?: t.subject.display
                if (t.predicate.resolvedIri == sh + "group") t.obj.resolvedIri?.let { groupOfShape[s] = it }
                if (t.predicate.resolvedIri == "http://www.w3.org/2000/01/rdf-schema#label") groupLabels[s] = OntologyTerms.literalText(t.obj.display)
            }
            for ((s, g) in groupOfShape) {
                val p = paths[s] ?: continue
                groupLabels[g]?.let { groupSink.putIfAbsent(OntologyTerms.localName(p), it) }
            }
            for ((s, p) in paths) {
                val o = orders[s] ?: continue
                val key = CapsOntologyLoader.bundledTerms.let { OntologyTerms.localName(p) }
                out.putIfAbsent(key, o)
            }
        }
    }
}
