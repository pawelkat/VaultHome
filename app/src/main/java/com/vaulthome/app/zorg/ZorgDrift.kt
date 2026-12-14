package com.vaulthome.app.zorg

import com.vaulthome.app.ttl.Turtle

/**
 * Drift findings: the vault file `Ontology/findings/zorg-drift.ttl` (written by the detect-stale-zorg-members skill) is
 * loaded into the same in-memory graph as the bundled ontology, so Oxigraph and the Kotlin evaluator read it with the
 * same [ZorgQueries.DRIFT] query. A missing file means no findings and no error.
 */
object ZorgDrift {
    /** Vault path of the findings file, as segments under the vault root. */
    val VAULT_PATH = listOf("Ontology", "findings", "zorg-drift.ttl")
    val VAULT_NAME: String get() = VAULT_PATH.joinToString("/")

    /** The file to load next to the ontology, or why it was skipped. */
    data class Source(val file: OntologySourceFile?, val name: String?, val problem: String?)

    /**
     * [text] is the vault file's content, null when it does not exist. A file the Turtle parser rejects is skipped (with
     * a problem line) so a bad findings file can never stop the Devices page from loading.
     */
    fun source(text: String?): Source {
        if (text == null) return Source(null, null, null)
        if (text.isBlank()) return Source(null, VAULT_NAME, null)
        // Oxigraph rejects a whole load on a syntax error, so a file the app's parser flags is not loaded at all.
        val errors = try {
            Turtle.parse(text).errors
        } catch (e: Exception) {
            listOf(e.message ?: e.javaClass.simpleName)
        }
        return if (errors.isEmpty()) Source(OntologySourceFile("findings/zorg-drift.ttl", text), VAULT_NAME, null)
        else Source(null, VAULT_NAME, "$VAULT_NAME did not parse: ${errors.first().take(120)}")
    }

    private val BEHIND_BY = Regex("behind by (\\d+) commits?", RegexOption.IGNORE_CASE)
    private val N_BEHIND = Regex("(\\d+) commits? behind", RegexOption.IGNORE_CASE)
    private val BEHIND = Regex("\\bbehind\\b", RegexOption.IGNORE_CASE)
    private val DIVERGED = Regex("\\bdiverged\\b", RegexOption.IGNORE_CASE)
    private val UNKNOWN_LEAD = Regex("^\\s*(unknown|informational)\\b", RegexOption.IGNORE_CASE)

    /**
     * State and commit count for a finding written before zorg:driftState / zorg:commitsBehind existed (the first
     * findings file has them only in text): "Behind by 4 commits" / "4 commits behind" -> Behind 4; a recommendation
     * that starts "Unknown" or "Informational" -> Unknown; "diverged" -> Diverged; a label saying "behind" -> Behind.
     */
    fun inferState(label: String?, recommendation: String?): Pair<DriftState, Int?> {
        val rec = recommendation.orEmpty()
        val lab = label.orEmpty()
        (BEHIND_BY.find(rec) ?: N_BEHIND.find(rec) ?: N_BEHIND.find(lab) ?: BEHIND_BY.find(lab))?.let {
            return DriftState.Behind to it.groupValues[1].toInt()
        }
        if (UNKNOWN_LEAD.containsMatchIn(rec)) return DriftState.Unknown to null
        if (DIVERGED.containsMatchIn(rec) || DIVERGED.containsMatchIn(lab)) return DriftState.Diverged to null
        if (BEHIND.containsMatchIn(lab)) return DriftState.Behind to null
        return DriftState.Unknown to null
    }

    fun stateOf(iri: String?): DriftState? = when (iri?.let(Z::local)) {
        "Current" -> DriftState.Current
        "Behind" -> DriftState.Behind
        "Diverged" -> DriftState.Diverged
        "Unknown" -> DriftState.Unknown
        else -> null
    }

    /** [rows] are [ZorgQueries.DRIFT] rows (f, p, o). Findings without a target are dropped. Stale first. */
    fun findings(rows: List<Map<String, String>>, subjectLabels: Map<String, String>): List<ZorgDriftFinding> =
        rows.groupBy { it.getValue("f") }.mapNotNull { (f, rs) ->
            val p = rs.groupBy({ it.getValue("p") }, { it.getValue("o") }).mapValues { it.value.distinct().sorted() }
            fun one(k: String) = p[k]?.firstOrNull()?.ifEmpty { null }
            val target = one(Z.DRIFT_TARGET) ?: return@mapNotNull null
            val label = one(Z.LABEL)
            val rec = one(Z.RECOMMENDATION)
            val explicit = stateOf(one(Z.DRIFT_STATE))
            val inferred = if (explicit == null) inferState(label, rec) else null
            val subject = one(Z.DRIFT_SUBJECT)
            ZorgDriftFinding(
                iri = f, label = label, target = target, subject = subject, subjectLabel = subject?.let { subjectLabels[it] },
                observed = one(Z.OBSERVED_VERSION), expected = one(Z.EXPECTED_VERSION), detectedAt = one(Z.DETECTED_AT),
                state = explicit ?: inferred!!.first, stateInferred = explicit == null,
                commitsBehind = one(Z.COMMITS_BEHIND)?.toIntOrNull() ?: inferred?.second,
                recommendedAgent = one(Z.RECOMMENDED_AGENT), recommendation = rec,
            )
        }.sortedWith(compareBy({ !it.stale }, { it.state.ordinal }, { it.target }, { it.subjectName }))
}
