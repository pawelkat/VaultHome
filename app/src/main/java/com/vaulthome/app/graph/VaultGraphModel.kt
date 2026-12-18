package com.vaulthome.app.graph

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VaultGraphUiState(
    val loading: Boolean = false,
    /** Null before the first sync of this process. */
    val result: VaultGraphResult? = null,
    /** The native library or the vault tree is unavailable; no file list. */
    val fatal: String? = null,
    val backendLabel: String? = null,
    val stage: String? = null,
    /** When the last background sync (index / startup hook) finished, epoch ms; 0 if none. */
    val backgroundSyncAt: Long = 0,
)

/**
 * The Graph page's view of the shared [VaultGraphSync]. Syncs run on the model's own [scope], so leaving the page
 * mid-load does not cancel them. The index pipeline also calls [syncInBackground]; both go through the sync lock.
 */
class VaultGraphModel(
    val sync: VaultGraphSync,
    private val label: () -> String? = { null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val mutable = MutableStateFlow(VaultGraphUiState())
    val state: StateFlow<VaultGraphUiState> = mutable
    private var job: Job? = null

    /** Incremental sync; a sync already running is left alone. */
    fun reload() = start(rebuild = false)

    /** Drop the store and snapshot and load everything again. */
    fun rebuild() = start(rebuild = true)

    private fun start(rebuild: Boolean) {
        if (job?.isActive == true) return
        mutable.update { it.copy(loading = true, fatal = null, stage = "Starting…") }
        job = scope.launch { runSync(rebuild, background = false) }
    }

    /**
     * Hook for the index pipeline and startup: bring the graph up to date before embedding. Never throws; failures are
     * logged and shown on the Graph page only if it has no result yet.
     */
    fun syncInBackground() {
        runSync(rebuild = false, background = true)
    }

    private fun runSync(rebuild: Boolean, background: Boolean) {
        try {
            val stage: (String) -> Unit = { s -> if (!background) mutable.update { it.copy(stage = s) } }
            val result = if (rebuild) sync.rebuild(stage) else sync.sync(stage)
            mutable.update {
                it.copy(
                    loading = if (background) it.loading else false,
                    result = result,
                    fatal = null,
                    stage = if (background) it.stage else null,
                    backendLabel = label() ?: it.backendLabel,
                    backgroundSyncAt = if (background) System.currentTimeMillis() else it.backgroundSyncAt,
                )
            }
        } catch (t: Throwable) {
            GraphLog.e("vault graph sync failed", t)
            mutable.update {
                it.copy(loading = if (background) it.loading else false, stage = null, fatal = if (it.result == null) TtlGraphLoader.errorText(t) else it.fatal)
            }
        }
    }

    /** Triples of [path]'s named graph, for the triple inspector (runs on IO). */
    suspend fun inspect(path: String): TripleInspectResult = kotlinx.coroutines.withContext(Dispatchers.IO) {
        // Opened before any sync this session (e.g. straight from the note view): sync first.
        if (sync.backendOrNull() == null) runCatching { sync.sync() }
        TripleInspector.inspect(sync.backendOrNull(), path)
    }

    /** First open: sync once; later opens show the last result (use [reload] to refresh). */
    fun loadIfNeeded() {
        val s = mutable.value
        if (s.result == null && !s.loading) reload()
    }
}
