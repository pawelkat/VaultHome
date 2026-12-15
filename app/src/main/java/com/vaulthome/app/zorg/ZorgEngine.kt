package com.vaulthome.app.zorg

/** One Turtle file of the Zorg graph; [name] is its path in vault-ontology (e.g. `instances/devices.ttl`). */
data class OntologySourceFile(val name: String, val text: String)

/** Runs the Devices view's [ZorgQuery]s: Oxigraph in debug builds, the Kotlin evaluator elsewhere. */
interface ZorgQueryEngine {
    /** Shown on the Devices page, e.g. "Oxigraph 0.5.13, in-memory" or "Kotlin evaluator (release build)". */
    val label: String
    fun select(q: ZorgQuery): ZorgRows
}

/**
 * The pure-Kotlin evaluator. Release builds use it because they do not ship Oxigraph (the 4.9 MB vault-graph .so
 * and JNA are debug-only); debug builds fall back to it when Oxigraph fails to load.
 */
class KotlinZorgEngine(files: List<OntologySourceFile>, override val label: String = "Kotlin evaluator") : ZorgQueryEngine {
    val triples: ZorgTriples = ZorgTriples.parse(files)
    override fun select(q: ZorgQuery): ZorgRows = q.evalKotlin(triples)
}

/**
 * The bundled ontology: `app/src/main/assets/ontology/`, copied by `tools/sync-ontology.sh` from vault-ontology at the
 * commit in `PINNED`. A vault `Ontology/` file with the same name replaces the bundled one only when it is Zorg-aware
 * (mentions the zorg namespace), so a vault copy older than the Zorg slice cannot drop the Zorg types.
 */
object ZorgOntologyAssets {
    const val DIR = "ontology"
    val FILES = listOf(
        "ontology/core.ttl",
        "ontology/zorg.ttl",
        "instances/devices.ttl",
        "instances/workers.ttl",
        "instances/software.ttl",
        "instances/sync.ttl",
        "instances/zorg.ttl",
        "instances/zorg-agents.ttl",
        "instances/zorg-controlpaths.ttl",
    )
    private const val ZORG_MARK = "vault-ontology/zorg#"

    fun bundled(open: (String) -> String): List<OntologySourceFile> = FILES.map { OntologySourceFile(it, open("$DIR/$it")) }

    /** Instance files the Ask providers graph loads (static): the bundled instances plus models.ttl. */
    val ASK_INSTANCES = FILES.filter { it.startsWith("instances/") } + "instances/models.ttl"

    fun askInstances(open: (String) -> String): List<OntologySourceFile> = ASK_INSTANCES.map { OntologySourceFile(it, open("$DIR/$it")) }

    fun pinned(open: (String) -> String): String = open("$DIR/PINNED").trim()

    /**
     * Vault paths ("Ontology/devices.ttl", "Ontology/ontology/zorg.ttl", ...) that may replace bundled [name], most
     * specific first. The repo path wins over the old flat name. `instances/zorg.ttl` never falls back to the flat
     * `Ontology/zorg.ttl`: in the flat copy that name is the classes file `ontology/zorg.ttl`, because the two files
     * share a basename. In the flat copy the member list is therefore the bundled one.
     */
    fun vaultNames(name: String): List<String> {
        val base = name.substringAfterLast('/')
        return when {
            name.startsWith("ontology/") -> listOf("Ontology/$name")
            name == "instances/zorg.ttl" -> listOf("Ontology/$name")
            else -> listOf("Ontology/$name", "Ontology/$base")
        }
    }

    data class Overlay(val files: List<OntologySourceFile>, val replaced: List<String>, val skipped: List<String>)

    /** [vault] maps vault paths to their text. Returns the files to load and which bundled names the vault replaced. */
    fun overlay(bundled: List<OntologySourceFile>, vault: Map<String, String?>): Overlay {
        val replaced = ArrayList<String>()
        val skipped = ArrayList<String>()
        val files = bundled.map { b ->
            val hit = vaultNames(b.name).firstNotNullOfOrNull { n -> vault[n]?.let { n to it } }
            when {
                hit == null -> b
                ZORG_MARK in hit.second -> { replaced += hit.first; OntologySourceFile(b.name, hit.second) }
                else -> { skipped += hit.first; b }
            }
        }
        return Overlay(files, replaced, skipped)
    }
}
