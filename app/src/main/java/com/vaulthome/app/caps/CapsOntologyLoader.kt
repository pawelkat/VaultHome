package com.vaulthome.app.caps

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.vaulthome.app.vault.VaultStore

/** A Turtle file offered by some source (the vault). [stamp] changes when the file does. */
class OntologyFile(val path: String, val stamp: Long, val read: () -> String?)

fun interface OntologyFileSource {
    fun files(): List<OntologyFile>
}

/**
 * Label lookup for the caps view: the bundled copy of the published ontology (always there) overridden by whatever the
 * vault's `Ontology/` folder holds, so a term Ontek adds shows up without an app update.
 * The .ttl files directly in `Ontology` and in `Ontology/ontology`, `Ontology/instances` and `Ontology/shapes` are parsed (both the flat and the subfolder vault copy), so instance labels such as device, worker and model names stay available.
 */
object CapsOntologyLoader {
    /**
     * vault-ontology 352116c (caps v3 with cameras, streams and places; zorg.ttl carries the Ask provider classes). software.ttl gives program and
     * release labels (a release link reads "vault-searchd f10d3a4"); the two shapes files carry the group labels.
     */
    private val BUNDLED_TTL = listOf(
        "caps/core.ttl",
        "caps/doorbell.ttl",
        "caps/zorg.ttl",
        "caps/software.ttl",
        "caps/cameras.ttl",
        "caps/sync-status.shacl.ttl",
        "caps/software-inventory.shacl.ttl",
    )
    private const val BUNDLED_CONTEXT = "caps/caps-v3.context.jsonld"

    internal fun resourceText(name: String): String? =
        CapsOntologyLoader::class.java.classLoader?.getResourceAsStream(name)?.use { it.readBytes().toString(Charsets.UTF_8) }

    val bundledTerms: OntologyTerms by lazy {
        val texts = BUNDLED_TTL.mapNotNull { resourceText(it) }
        if (texts.isEmpty()) OntologyTerms.EMPTY else runCatching { OntologyTerms.parse(*texts.toTypedArray()) }.getOrDefault(OntologyTerms.EMPTY)
    }

    val bundledContext: JsonLdContext by lazy {
        resourceText(BUNDLED_CONTEXT)?.let { runCatching { JsonLdContext.parse(it) }.getOrNull() } ?: JsonLdContext.EMPTY
    }

    private data class Cached(val key: List<Pair<String, Long>>, val terms: OntologyTerms)

    @Volatile private var cached: Cached? = null

    /** Result of [load]: the merged terms and how many vault files fed them (0 = bundled only). */
    data class Loaded(val terms: OntologyTerms, val vaultFiles: Int)

    /** Blocking; call off the main thread. Never throws: any vault problem falls back to the bundled terms. */
    fun load(source: OntologyFileSource?): Loaded {
        val files = runCatching { source?.files().orEmpty() }.getOrDefault(emptyList())
            .filter { isTermFile(it.path) }
            .sortedBy { it.path }
        if (files.isEmpty()) return Loaded(bundledTerms, 0)
        val key = files.map { it.path to it.stamp }
        cached?.takeIf { it.key == key }?.let { return Loaded(it.terms, files.size) }
        val docs = files.mapNotNull { f -> runCatching { f.read() }.getOrNull()?.let { runCatching { com.vaulthome.app.ttl.Turtle.parse(it) }.getOrNull() } }
        if (docs.isEmpty()) return Loaded(bundledTerms, 0)
        val merged = bundledTerms.overriddenBy(OntologyTerms.fromDocuments(docs))
        cached = Cached(key, merged)
        return Loaded(merged, docs.size)
    }

    /**
     * `Ontology/x.ttl` (the old flat vault copy) or `Ontology/<dir>/x.ttl` with dir `ontology`, `instances` or `shapes`
     * (the vault-ontology repo layout, which the vault copy is moving to). `Ontology/findings/` and deeper paths are not.
     */
    fun isTermFile(path: String): Boolean {
        val parts = path.split('/')
        if (!path.endsWith(".ttl") || parts.firstOrNull() != "Ontology") return false
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.startsWith(".") }) return false
        if (parts.size == 2 || (parts.size == 3 && parts[1] in TERM_DIRS)) return true
        // Partitioned ABox instances: Ontology/instances/shared/*.ttl and Ontology/instances/zones/<slug>/*.ttl
        if (parts.size >= 4 && parts[1] == "instances") {
            return when (parts[2]) {
                "shared" -> parts.size == 4
                "zones" -> parts.size >= 5
                else -> false
            }
        }
        return false
    }

    /** Subfolders of the vault `Ontology/` folder that hold ontology files, in both vault copy layouts. */
    val TERM_DIRS = listOf("ontology", "instances", "shapes")

    fun resetForTests() { cached = null }
}

/**
 * Reads the vault's Ontology folder straight from the granted tree: a few small directory listings, no vault walk.
 * Lists the .ttl files directly in `Ontology/` and in `Ontology/ontology/`, `Ontology/instances/` and `Ontology/shapes/`,
 * so both the old flat copy and the repo-layout copy with subfolders load. `Ontology/findings/` is not listed.
 */
class VaultOntologySource(private val context: Context, private val store: VaultStore) : OntologyFileSource {
    override fun files(): List<OntologyFile> {
        val rootUri = store.treeUri() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        val ontology = root.findFile("Ontology")?.takeIf { it.isDirectory } ?: return emptyList()
        val out = ArrayList<OntologyFile>()
        fun add(dir: DocumentFile, prefix: String, recurse: Boolean) {
            val children = dir.listFiles().sortedBy { it.name ?: "" }
            for (child in children) {
                val name = child.name ?: continue
                if (name.startsWith(".")) continue
                if (child.isFile && name.endsWith(".ttl")) {
                    out += OntologyFile("$prefix/$name", child.lastModified()) { read(child) }
                } else if (recurse && child.isDirectory) {
                    add(child, "$prefix/$name", recurse = true)
                }
            }
        }
        add(ontology, "Ontology", recurse = false)
        for (sub in CapsOntologyLoader.TERM_DIRS) {
            ontology.findFile(sub)?.takeIf { it.isDirectory }?.let { add(it, "Ontology/$sub", recurse = true) }
        }
        return out
    }

    /**
     * One vault file by its path segments under the vault root (`Ontology`, `findings`, `zorg-drift.ttl`): a few
     * findFile steps, no vault walk. Null when any segment is missing or the vault is not granted.
     */
    fun readFile(segments: List<String>): String? {
        val rootUri = store.treeUri() ?: return null
        var dir = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        for (seg in segments.dropLast(1)) dir = dir.findFile(seg)?.takeIf { it.isDirectory } ?: return null
        val file = dir.findFile(segments.last())?.takeIf { it.isFile } ?: return null
        return read(file)
    }

    private fun read(file: DocumentFile): String? {
        val bytes = context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > 1_000_000) return null
        return bytes.toString(Charsets.UTF_8)
    }
}
