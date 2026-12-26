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
    // True for partitioned instance TTLs under Ontology/instances/shared/*.ttl or
    // Ontology/instances/zones/<zone-slug>/*.ttl (no hidden path segments).
    fun isPartitionedInstance(path: String): Boolean {
        if (!path.endsWith(".ttl")) return false
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.startsWith(".") }) return false
        if (parts.size < 4 || parts[0] != "Ontology" || parts[1] != "instances") return false
        return when (parts[2]) {
            "shared" -> parts.size == 4
            "zones" -> parts.size >= 5
            else -> false
        }
    }

    fun vaultNames(name: String): List<String> {
        val base = name.substringAfterLast('/')
        return when {
            name.startsWith("ontology/") -> listOf("Ontology/$name")
            name == "instances/zorg.ttl" -> listOf("Ontology/instances/shared/$base", "Ontology/$name")
            name.startsWith("instances/") -> listOf("Ontology/instances/shared/$base", "Ontology/$name", "Ontology/$base")
            else -> listOf("Ontology/$name", "Ontology/$base")
        }
    }

    data class Overlay(val files: List<OntologySourceFile>, val replaced: List<String>, val skipped: List<String>)

    /** [vault] maps vault paths to their text. Returns the files to load and which bundled names the vault replaced. */
    fun overlay(bundled: List<OntologySourceFile>, vault: Map<String, String?>): Overlay {
        val replaced = ArrayList<String>()
        val skipped = ArrayList<String>()
        val consumed = HashSet<String>()
        val files = ArrayList<OntologySourceFile>(bundled.size)
        for (b in bundled) {
            val base = b.name.substringAfterLast('/')
            val hit = vaultNames(b.name).firstNotNullOfOrNull { n -> vault[n]?.let { n to it } }
                ?: if (b.name.startsWith("instances/")) {
                    vault.keys.sorted()
                        .firstOrNull { isPartitionedInstance(it) && it.startsWith("Ontology/instances/zones/") && it.endsWith("/$base") && vault[it] != null }
                        ?.let { it to vault.getValue(it)!! }
                } else null
            when {
                hit == null -> files += b
                ZORG_MARK in hit.second -> {
                    consumed += hit.first
                    replaced += hit.first
                    files += OntologySourceFile(b.name, hit.second)
                }
                else -> {
                    consumed += hit.first
                    skipped += hit.first
                    files += b
                }
            }
        }
        // Include extra partitioned instance files (Ontology/instances/shared/*.ttl and
        // Ontology/instances/zones/<zone-slug>/*.ttl) that do not replace a bundled file.
        for (path in vault.keys.sorted()) {
            if (path in consumed || !isPartitionedInstance(path)) continue
            val text = vault[path] ?: continue
            replaced += path
            files += OntologySourceFile(path.removePrefix("Ontology/"), text)
        }
        return Overlay(files, replaced, skipped)
    }
}
