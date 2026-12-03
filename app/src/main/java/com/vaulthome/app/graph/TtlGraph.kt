package com.vaulthome.app.graph

import com.vaulthome.app.vault.VaultFile
import com.vaulthome.app.vault.VaultReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One loaded file graph as the store reports it. */
data class GraphFileInfo(val path: String, val triples: Long)

/**
 * The slice of the vault-graph (Oxigraph, UniFFI) API the TTL page needs. The real implementation
 * lives in the debug source set; tests use a fake so the logic runs on the JVM.
 */
interface TtlGraphBackend {
    /** e.g. `Oxigraph 0.5.13, in-memory`. */
    val label: String

    /** Parse [ttl] and replace the file's named graph. Throws on a parse error, leaving the store unchanged. Returns the triple count. */
    fun loadFile(path: String, ttl: String): Long

    /** Drop a file's graph; returns the triples it held. */
    fun removeFile(path: String): Long

    fun loadedFiles(): List<GraphFileInfo>

    fun totalTriples(): Long
}

/** A `.ttl` file to load; [read] returns its text, or null when unreadable (binary or too large). */
class TtlSource(val path: String, val read: () -> String?)

/** What happened to one file in a (re)load. [error] set means it is NOT in the store. */
data class TtlFileStatus(
    val path: String,
    val triples: Long,
    val error: String?,
    val ms: Double,
) {
    val ok: Boolean get() = error == null
}

data class TtlLoadResult(
    val files: List<TtlFileStatus>,
    /** Files that were loaded earlier but are no longer in the vault; their graphs were dropped. */
    val removed: List<String>,
    val totalTriples: Long,
    val elapsedMs: Double,
) {
    val failed: List<TtlFileStatus> get() = files.filter { !it.ok }
    val loadedCount: Int get() = files.count { it.ok }
}

object TtlGraphLoader {
    const val UNREADABLE = "Could not read the file (binary, empty tree grant or larger than the read limit)."

    /**
     * Load every source into [backend], one named graph per file (re-loading replaces it), and drop graphs of files
     * that are gone. A file that fails to read or parse is reported with its error and removed from the store so the
     * graph never mixes an old and a broken version. Sorted by path; `nowNanos` is injectable for tests.
     */
    fun reload(
        backend: TtlGraphBackend,
        sources: List<TtlSource>,
        nowNanos: () -> Long = System::nanoTime,
    ): TtlLoadResult {
        val t0 = nowNanos()
        val sorted = sources.distinctBy { it.path }.sortedBy { it.path }
        val statuses = sorted.map { src ->
            val f0 = nowNanos()
            val status = try {
                val text = src.read()
                if (text == null) {
                    backend.removeFile(src.path)
                    TtlFileStatus(src.path, 0, UNREADABLE, 0.0)
                } else {
                    val n = backend.loadFile(src.path, text)
                    TtlFileStatus(src.path, n, null, 0.0)
                }
            } catch (e: Exception) {
                runCatching { backend.removeFile(src.path) }
                TtlFileStatus(src.path, 0, errorText(e), 0.0)
            }
            status.copy(ms = (nowNanos() - f0) / 1e6)
        }
        val wanted = sorted.map { it.path }.toSet()
        val removed = backend.loadedFiles().map { it.path }.filter { it !in wanted }.sorted()
        removed.forEach { backend.removeFile(it) }
        return TtlLoadResult(
            files = statuses,
            removed = removed,
            totalTriples = backend.totalTriples(),
            elapsedMs = (nowNanos() - t0) / 1e6,
        )
    }

    /** UniFFI wraps parser text as `reason=...`; show just the reason. */
    fun errorText(e: Throwable): String {
        val m = (e.message ?: e::class.java.simpleName).trim()
        return m.removePrefix("reason=").ifEmpty { e::class.java.simpleName }
    }

    /** The text for the "Copy errors" button: one block per failed file. */
    fun errorReport(result: TtlLoadResult): String =
        result.failed.joinToString("\n\n") { "${it.path}\n${it.error}" }

    fun summary(result: TtlLoadResult): String {
        val failed = result.failed.size
        return buildString {
            append("${result.loadedCount} file${if (result.loadedCount == 1) "" else "s"} loaded")
            if (failed > 0) append(", $failed failed")
            append(" · ${"%,d".format(java.util.Locale.ROOT, result.totalTriples)} triples · ${"%.0f".format(java.util.Locale.ROOT, result.elapsedMs)} ms")
        }
    }
}

data class TtlGraphUiState(
    val loading: Boolean = false,
    /** Null before the first load. */
    val result: TtlLoadResult? = null,
    /** The native library or the vault tree is unavailable; no per-file list. */
    val fatal: String? = null,
    val backendLabel: String? = null,
)

/** Creates the backend: Oxigraph in debug builds, a "not in this build" failure in release. See `GraphBackendFactory`. */
fun interface TtlGraphBackendProvider {
    fun create(): TtlGraphBackend
}

/**
 * Holds the in-memory store for the process and the last load result. [reload] re-reads every `.ttl` in the vault tree
 * through [reader]; the first call also creates the backend.
 */
class TtlGraphModel(
    private val reader: VaultReader,
    private val provider: TtlGraphBackendProvider,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutable = MutableStateFlow(TtlGraphUiState())
    val state: StateFlow<TtlGraphUiState> = mutable
    private val lock = Mutex()
    private var backend: TtlGraphBackend? = null

    /** Rescan the vault for `.ttl` files and (re)load them. */
    suspend fun reload() = lock.withLock {
        mutable.update { it.copy(loading = true, fatal = null) }
        val outcome = withContext(io) {
            runCatching {
                val b = backend ?: provider.create().also { backend = it }
                reader.invalidate()
                val files: List<VaultFile> = reader.scanTurtle()
                val sources = files.map { f -> TtlSource(f.relativePath) { reader.readText(f.uri) } }
                b.label to TtlGraphLoader.reload(b, sources)
            }
        }
        outcome.fold(
            onSuccess = { (label, result) ->
                mutable.value = TtlGraphUiState(loading = false, result = result, backendLabel = label)
            },
            onFailure = { e ->
                mutable.update { it.copy(loading = false, fatal = TtlGraphLoader.errorText(e)) }
            },
        )
    }

    /** First open: load once; later opens show the cached result (use [reload] to refresh). */
    suspend fun loadIfNeeded() {
        val s = mutable.value
        if (s.result == null && !s.loading) reload()
    }
}
