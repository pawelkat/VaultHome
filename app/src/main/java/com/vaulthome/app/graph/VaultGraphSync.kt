package com.vaulthome.app.graph

import java.io.File
import java.security.MessageDigest

/** One link / id problem reported by vault-graph `resolve_links` (Step 1a). */
data class GraphLinkMismatch(val path: String, val key: String, val kind: String, val detail: String)

/** Outcome of `resolve_links`. */
data class GraphResolveInfo(
    val triples: Long,
    val resolvedLinks: Long,
    val unresolvedLinks: Long,
    val mismatches: List<GraphLinkMismatch>,
)

/** A graph snapshot: the path/sha256 manifest and the N-Quads of every graph. */
data class GraphSnapshotData(val manifest: String, val nquads: String)

/**
 * The vault-graph (Oxigraph, UniFFI) API the vault graph sync needs on top of [TtlGraphBackend]:
 * Markdown notes, content hashes, snapshot/restore and link resolution. Debug builds implement it with
 * the native library; tests use a fake.
 */
interface VaultGraphBackend : TtlGraphBackend {
    /** Map one Markdown note into its named graph. Returns the triple count. */
    fun loadNote(path: String, markdown: String): Long

    /** sha256 (hex) of the bytes last loaded for [path], or null when it is not loaded. */
    fun fileHash(path: String): String?

    fun snapshot(): GraphSnapshotData

    /** Replace the store with [snap]. Throws when the snapshot is corrupt. */
    fun restore(snap: GraphSnapshotData)

    fun resolveLinks(): GraphResolveInfo

    fun linkMismatches(): List<GraphLinkMismatch>

    /** SPARQL SELECT; each row holds one string per result variable (vault-graph caps results at 10,000 rows). */
    fun query(sparql: String): List<List<String>>
}

/** Creates the backend; each call makes a fresh, empty store (used by Rebuild). */
fun interface VaultGraphBackendProvider {
    fun create(): VaultGraphBackend
}

enum class GraphFileKind { TTL, NOTE }

/** A `.ttl` or Markdown file to load; [read] returns its text, or null when unreadable (binary or too large). */
class GraphSource(
    val path: String,
    val kind: GraphFileKind,
    val mtime: Long,
    val read: () -> String?,
)

/** One file in the graph as shown on the Graph page. [error] set: the last load of this file failed. */
data class GraphFileRow(
    val path: String,
    val kind: GraphFileKind,
    val triples: Long,
    val error: String? = null,
)

enum class GraphStart {
    /** The cache snapshot was restored. */
    SNAPSHOT,
    /** No snapshot yet (first run, or the cache was cleared). */
    NO_SNAPSHOT,
    /** The snapshot was unreadable or corrupt; the store was rebuilt from the vault. */
    BAD_SNAPSHOT,
    /** The user pressed Rebuild. */
    REBUILD,
    /** A later sync in this process, starting from the store already in memory. */
    MEMORY,
}

data class VaultGraphResult(
    val files: List<GraphFileRow>,
    val removed: List<String>,
    val ttlCount: Int,
    val noteCount: Int,
    val totalTriples: Long,
    val resolvedTriples: Long,
    val resolvedLinks: Long,
    val unresolvedLinks: Long,
    val mismatches: List<GraphLinkMismatch>,
    val start: GraphStart,
    val snapshotNote: String?,
    val loaded: Int,
    val unchanged: Int,
    val savedSnapshot: Boolean,
    val elapsedMs: Double,
    val snapshotPath: String,
) {
    val failed: List<GraphFileRow> get() = files.filter { it.error != null }
}

/**
 * The snapshot file format of vault-graph (`encode_snapshot_file`): `VG1`, the manifest byte length, the manifest,
 * then the N-Quads (newline after `VG1` and after the length). Byte-compatible with vault-searchd's snapshot.
 */
object GraphSnapshotCodec {
    fun encode(snap: GraphSnapshotData): ByteArray {
        val man = snap.manifest.toByteArray(Charsets.UTF_8)
        return "VG1\n${man.size}\n".toByteArray(Charsets.UTF_8) + man + snap.nquads.toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): GraphSnapshotData {
        val text = String(bytes, Charsets.UTF_8)
        require(text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) { "snapshot is not UTF-8" }
        require(text.startsWith("VG1\n")) { "snapshot does not start with VG1" }
        val rest = text.substring(4)
        val nl = rest.indexOf('\n')
        require(nl >= 0) { "snapshot is missing the manifest length" }
        val lenText = rest.substring(0, nl)
        val len = lenText.toIntOrNull() ?: throw IllegalArgumentException("bad manifest length")
        require(len >= 0) { "bad manifest length" }
        val body = rest.substring(nl + 1).toByteArray(Charsets.UTF_8)
        require(body.size >= len) { "snapshot manifest is truncated" }
        return GraphSnapshotData(
            manifest = String(body, 0, len, Charsets.UTF_8),
            nquads = String(body, len, body.size - len, Charsets.UTF_8),
        )
    }
}

fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/**
 * Sidecar of the snapshot: `path<TAB>mtime` per file as last seen, so a file whose mtime did not change is skipped
 * without reading it through SAF. Only an optimisation: a missing or stale sidecar just means more reads, and the
 * content hash still decides whether a file is parsed again.
 */
object GraphMtimeIndex {
    fun read(file: File): Map<String, Long> = runCatching {
        if (!file.isFile) return emptyMap()
        file.readLines().mapNotNull { line ->
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) null else line.substring(tab + 1).toLongOrNull()?.let { line.substring(0, tab) to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun write(file: File, mtimes: Map<String, Long>) {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(mtimes.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value}\n" })
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}

/**
 * Keeps the in-memory vault graph in step with the vault (Step 3 + Step 1a), like vault-searchd's `sync_graph`:
 * restore the app-cache snapshot once per process, load changed `.ttl` (`loadFile`) and Markdown (`loadNote`) files,
 * skip unchanged ones (mtime sidecar, then sha256), drop files that are gone, run `resolveLinks()`, and save the
 * snapshot again when something changed. All calls are serialised.
 */
class VaultGraphSync(
    private val scan: () -> List<GraphSource>,
    private val provider: VaultGraphBackendProvider,
    private val snapshotFile: File,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val lock = Any()
    private var backend: VaultGraphBackend? = null
    private var startPending: GraphStart? = null
    private var snapshotNote: String? = null
    private val errors = linkedMapOf<String, String>()
    private val mtimeFile = File(snapshotFile.path + ".mtimes")

    fun backendOrNull(): VaultGraphBackend? = synchronized(lock) { backend }

    /** Folder of the graph snapshot in the app cache; the class diagram cache lives beside it. */
    val cacheDir: File? get() = snapshotFile.parentFile

    /**
     * Run [block] on the loaded store while holding the sync lock, so a concurrent sync or Rebuild cannot change
     * the store in between. Returns null when the store is not open yet.
     */
    fun <T : Any> withBackend(block: (VaultGraphBackend) -> T): T? = synchronized(lock) { backend?.let(block) }

    /**
     * Fingerprint of the loaded graph for the class diagram cache: the sorted `path -> sha256` of every loaded
     * file (see [ClassDiagramFingerprint]). Null when the store is not open yet.
     */
    fun diagramFingerprint(): String? = withBackend { b ->
        ClassDiagramFingerprint.of(b.loadedFiles().map { it.path to (b.fileHash(it.path) ?: "") })
    }

    /** Incremental sync (restores the snapshot on the first call of the process). */
    fun sync(onStage: (String) -> Unit = {}): VaultGraphResult = synchronized(lock) {
        val t0 = nowNanos()
        var b = backend
        if (b == null) {
            onStage("Starting Oxigraph…")
            b = provider.create()
            startPending = restoreSnapshot(b)
            backend = b
        }
        run(b, startPending ?: GraphStart.MEMORY, t0, onStage)
    }

    /** Throw away the store and the snapshot and load every file again. */
    fun rebuild(onStage: (String) -> Unit = {}): VaultGraphResult = synchronized(lock) {
        val t0 = nowNanos()
        onStage("Rebuilding from the vault…")
        snapshotFile.delete()
        ClassDiagramCache.invalidateShared(snapshotFile.parentFile)
        mtimeFile.delete()
        errors.clear()
        val b = provider.create()
        backend = b
        run(b, GraphStart.REBUILD, t0, onStage)
    }

    private fun restoreSnapshot(b: VaultGraphBackend): GraphStart {
        if (!snapshotFile.isFile) return GraphStart.NO_SNAPSHOT
        return try {
            b.restore(GraphSnapshotCodec.decode(snapshotFile.readBytes()))
            snapshotNote = null
            GraphStart.SNAPSHOT
        } catch (t: Throwable) {
            snapshotNote = TtlGraphLoader.errorText(t)
            GraphLog.i("graph snapshot unreadable (${snapshotNote}); rebuilding")
            snapshotFile.delete()
            mtimeFile.delete()
            GraphStart.BAD_SNAPSHOT
        }
    }

    private fun run(b: VaultGraphBackend, start: GraphStart, t0: Long, onStage: (String) -> Unit): VaultGraphResult {
        onStage("Scanning the vault for .ttl and Markdown files…")
        val sources = scan().filter { kindOf(it.path) != null }.distinctBy { it.path }.sortedBy { it.path }
        val mtimes = if (start == GraphStart.SNAPSHOT) GraphMtimeIndex.read(mtimeFile) else emptyMap()
        val newMtimes = HashMap<String, Long>()
        var loaded = 0
        var unchanged = 0
        var changed = false
        sources.forEachIndexed { i, src ->
            if (i % 25 == 0) onStage("Checking ${i + 1}/${sources.size}…")
            val known = b.fileHash(src.path)
            val seenMtime = mtimes[src.path]
            if (known != null && src.mtime > 0 && seenMtime != null && seenMtime == src.mtime && src.path !in errors) {
                unchanged++
                newMtimes[src.path] = src.mtime
                return@forEachIndexed
            }
            val text = try { src.read() } catch (e: Exception) { null }
            if (text == null) {
                errors[src.path] = TtlGraphLoader.UNREADABLE
                return@forEachIndexed
            }
            if (src.mtime > 0) newMtimes[src.path] = src.mtime
            if (known != null && sha256Hex(text) == known && src.path !in errors) {
                unchanged++
                return@forEachIndexed
            }
            try {
                when (src.kind) {
                    GraphFileKind.TTL -> b.loadFile(src.path, text)
                    GraphFileKind.NOTE -> b.loadNote(src.path, text)
                }
                errors.remove(src.path)
                loaded++
                changed = true
            } catch (e: Exception) {
                // Like vault-searchd: the previous graph of this file stays; the error is reported.
                errors[src.path] = TtlGraphLoader.errorText(e)
            }
        }
        val wanted = sources.map { it.path }.toSet()
        errors.keys.retainAll(wanted)
        val removed = b.loadedFiles().map { it.path }.filter { it !in wanted }.sorted()
        removed.forEach { b.removeFile(it) }
        if (removed.isNotEmpty()) changed = true

        onStage("Resolving links…")
        val resolve = try { b.resolveLinks() } catch (e: Exception) {
            GraphLog.e("resolve_links failed", e)
            GraphResolveInfo(0, 0, 0, b.linkMismatches())
        }

        var saved = false
        if (changed || !snapshotFile.isFile) {
            onStage("Saving the graph snapshot…")
            saved = saveSnapshot(b)
        }
        GraphMtimeIndex.write(mtimeFile, newMtimes)

        val triples = b.loadedFiles().associate { it.path to it.triples }
        val rows = sources.map { src -> GraphFileRow(src.path, src.kind, triples[src.path] ?: 0L, errors[src.path]) }
        val result = VaultGraphResult(
            files = rows,
            removed = removed,
            ttlCount = rows.count { it.kind == GraphFileKind.TTL && it.error == null && it.path in triples },
            noteCount = rows.count { it.kind == GraphFileKind.NOTE && it.error == null && it.path in triples },
            totalTriples = b.totalTriples(),
            resolvedTriples = resolve.triples,
            resolvedLinks = resolve.resolvedLinks,
            unresolvedLinks = resolve.unresolvedLinks,
            mismatches = resolve.mismatches,
            start = start,
            snapshotNote = snapshotNote,
            loaded = loaded,
            unchanged = unchanged,
            savedSnapshot = saved,
            elapsedMs = (nowNanos() - t0) / 1e6,
            snapshotPath = snapshotFile.path,
        )
        startPending = GraphStart.MEMORY
        GraphLog.i(
            "graph sync: ${result.ttlCount} ttl, ${result.noteCount} md, loaded $loaded, unchanged $unchanged, removed ${removed.size}, " +
                "${result.totalTriples} triples, links ${resolve.resolvedLinks} resolved / ${resolve.unresolvedLinks} unresolved, " +
                "${resolve.mismatches.size} mismatches, start $start, ${"%.0f".format(java.util.Locale.ROOT, result.elapsedMs)} ms",
        )
        return result
    }

    private fun saveSnapshot(b: VaultGraphBackend): Boolean = try {
        snapshotFile.parentFile?.mkdirs()
        val tmp = File(snapshotFile.path + ".tmp")
        tmp.writeBytes(GraphSnapshotCodec.encode(b.snapshot()))
        if (!tmp.renameTo(snapshotFile)) { snapshotFile.delete(); tmp.renameTo(snapshotFile) }
        true
    } catch (e: Exception) {
        GraphLog.e("graph snapshot save failed", e)
        false
    }

    companion object {
        const val DIR = "vault-graph"
        const val FILE = "vault-graph.snapshot"

        /** `.ttl` / `.md` / `.markdown`, no hidden path component (same rule as vault-graph's `graph_source_kind`). */
        fun kindOf(rel: String): GraphFileKind? {
            if (rel.isEmpty() || rel.startsWith("/")) return null
            if (rel.split('/').any { it.isEmpty() || it == "." || it == ".." || it.startsWith(".") }) return null
            val lower = rel.lowercase()
            return when {
                lower.endsWith(".ttl") -> GraphFileKind.TTL
                lower.endsWith(".md") || lower.endsWith(".markdown") -> GraphFileKind.NOTE
                else -> null
            }
        }

        fun summaryLines(r: VaultGraphResult): List<String> {
            val ms = "%.0f".format(java.util.Locale.ROOT, r.elapsedMs)
            val start = when (r.start) {
                GraphStart.SNAPSHOT -> "restored from cache snapshot"
                GraphStart.NO_SNAPSHOT -> "full rebuild (no cache snapshot)"
                GraphStart.BAD_SNAPSHOT -> "full rebuild (cache snapshot unreadable: ${r.snapshotNote})"
                GraphStart.REBUILD -> "rebuilt on request"
                GraphStart.MEMORY -> "in memory (synced earlier this session)"
            }
            return listOf(
                "${r.ttlCount} .ttl · ${r.noteCount} .md · ${"%,d".format(java.util.Locale.ROOT, r.totalTriples)} triples",
                "Links: ${r.resolvedLinks} resolved · ${r.unresolvedLinks} unresolved · ${r.mismatches.size} mismatch${if (r.mismatches.size == 1) "" else "es"}",
                "Start: $start · $ms ms",
                "This pass: ${r.loaded} loaded, ${r.unchanged} unchanged, ${r.removed.size} removed" +
                    (if (r.failed.isNotEmpty()) ", ${r.failed.size} failed" else "") +
                    (if (r.savedSnapshot) " · snapshot saved" else ""),
            )
        }
    }
}
