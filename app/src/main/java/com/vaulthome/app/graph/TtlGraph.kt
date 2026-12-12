package com.vaulthome.app.graph

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
        onFile: (TtlFileStatus, Int) -> Unit = { _, _ -> },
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
            status.copy(ms = (nowNanos() - f0) / 1e6).also { onFile(it, sorted.size) }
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
    /** What a load in progress is doing ("Scanning the vault…"); null when idle. */
    val stage: String? = null,
    /** Files already loaded by the load in progress, shown before the result is complete. */
    val partial: List<TtlFileStatus> = emptyList(),
)

/** logcat tag `VaultHome-Graph`; the Android Log call is swallowed on the JVM (unit tests). */
internal object GraphLog {
    const val TAG = "VaultHome-Graph"
    fun i(msg: String) { try { android.util.Log.i(TAG, msg) } catch (_: Throwable) {} }
    fun e(msg: String, t: Throwable) { try { android.util.Log.e(TAG, msg, t) } catch (_: Throwable) {} }
}

/** Creates the backend: Oxigraph in debug builds, a "not in this build" failure in release. See `GraphBackendFactory`. */
fun interface TtlGraphBackendProvider {
    fun create(): TtlGraphBackend
}

/**
 * Holds the in-memory store for the process and the last load result. [reload] runs [scan] (the `.ttl` files of the
 * vault) and loads them on the model's own [scope], not the caller's: leaving the page mid-load used to cancel the
 * load and leave `loading = true` for the rest of the process, so the list never appeared. A load always ends with
 * either a result or [TtlGraphUiState.fatal]; its stages and timings go to logcat (`VaultHome-Graph`).
 */
class TtlGraphModel(
    private val scan: () -> List<TtlSource>,
    private val provider: TtlGraphBackendProvider,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val mutable = MutableStateFlow(TtlGraphUiState())
    val state: StateFlow<TtlGraphUiState> = mutable
    private var job: Job? = null
    private var backend: TtlGraphBackend? = null

    /** Rescan the vault for `.ttl` files and (re)load them. A load already running is left alone. */
    fun reload() {
        if (job?.isActive == true) return
        mutable.update { it.copy(loading = true, fatal = null, stage = "Starting…", partial = emptyList()) }
        job = scope.launch { run() }
    }

    private fun run() {
        val t0 = System.nanoTime()
        fun ms(from: Long) = "%.0f ms".format(java.util.Locale.ROOT, (System.nanoTime() - from) / 1e6)
        try {
            var b = backend
            if (b == null) {
                mutable.update { it.copy(stage = "Starting Oxigraph…") }
                val n0 = System.nanoTime()
                b = provider.create().also { backend = it }
                GraphLog.i("native init: ${ms(n0)} (${b.label})")
            }
            mutable.update { it.copy(stage = "Scanning the vault for .ttl files…") }
            val s0 = System.nanoTime()
            val sources = scan()
            GraphLog.i("scan: ${sources.size} files, ${ms(s0)}")
            val l0 = System.nanoTime()
            val done = mutableListOf<TtlFileStatus>()
            val result = TtlGraphLoader.reload(b, sources, onFile = { status, total ->
                GraphLog.i("load ${status.path}: ${status.triples} triples, ${"%.1f".format(java.util.Locale.ROOT, status.ms)} ms${status.error?.let { " ERROR $it" } ?: ""}")
                done += status
                mutable.update { it.copy(stage = "Loading ${done.size}/$total…", partial = done.toList()) }
            })
            GraphLog.i("loaded ${result.loadedCount}/${sources.size} files, ${result.totalTriples} triples, ${ms(l0)}; total ${ms(t0)}")
            mutable.value = TtlGraphUiState(loading = false, result = result, backendLabel = b.label)
        } catch (t: Throwable) {
            GraphLog.e("graph load failed after ${ms(t0)}", t)
            mutable.update { it.copy(loading = false, stage = null, fatal = TtlGraphLoader.errorText(t)) }
        }
    }

    /** First open: load once; later opens show the cached result (use [reload] to refresh). */
    fun loadIfNeeded() {
        val s = mutable.value
        if (s.result == null && !s.loading) reload()
    }
}
