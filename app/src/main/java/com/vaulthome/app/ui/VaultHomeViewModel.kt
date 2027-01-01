package com.vaulthome.app.ui
import com.vaulthome.app.search.TagSearch

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.index.IndexProgress
import com.vaulthome.app.index.IndexWorker
import com.vaulthome.app.search.SearchHit
import com.vaulthome.app.search.SearchFilter
import com.vaulthome.app.search.TagChips
import com.vaulthome.app.search.TagSuggestion
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeState(
    val query: String = "",
    val hits: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val vaultGranted: Boolean = false,
    val modelReady: Boolean = false,
    val chunkCount: Int = 0,
    val message: String = "",
    val selectedTags: Set<String> = emptySet(),
    val chips: List<com.vaulthome.app.search.TagChip> = emptyList(),
    val rawHits: List<SearchHit> = emptyList(),
)

class VaultHomeViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as VaultHomeApp).graph
    private val searchState = MutableStateFlow(HomeState())
    private var searchJob: Job? = null
    private val tagCache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    private val prefs = app.getSharedPreferences("vaulthome_ui", android.content.Context.MODE_PRIVATE)

    init {
        searchState.value = searchState.value.copy(chips = TagChips.decode(prefs.getString("chips", null)))
    }

    private val tagOpen = MutableStateFlow(false)
    /** A tag was tapped outside (or inside) search: the search overlay should open. */
    val openTagSearch: StateFlow<Boolean> = tagOpen
    fun consumeTagSearch() { tagOpen.value = false }

    private data class TaggedNote(
        val tree: String,
        val mtime: Long,
        val size: Long,
        val tags: Set<String>,
        val snippet: String,
    )
    private val taggedNotes = java.util.concurrent.ConcurrentHashMap<String, TaggedNote>()

    suspend fun resultTags(path: String): List<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val cached = taggedNotes[path]?.tags
        if (cached != null) cached.sorted()
        else {
            val text = try { graph.reader.readNote(path) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            if (text != null) TagSearch.extract(text).sorted() else shownTagsFallback(path)
        }
    }

    private fun shownTagsFallback(path: String): List<String> = graph.tags.get(path).orEmpty().sorted()

    fun filterByTag(tag: String) {
        addChip(tag)
        if (TagSearch.normalize(tag).isNotEmpty()) tagOpen.value = true
    }

    fun addChip(tag: String) {
        val cur = searchState.value.selectedTags
        val next = TagSearch.add(cur, tag)
        if (next == cur) return
        searchState.value = searchState.value.copy(selectedTags = next, hits = emptyList())
        onQueryChange(searchState.value.query)
    }

    /** Removes an active filter of the current search only. */
    fun removeTagFilter(tag: String) {
        val cur = searchState.value.selectedTags
        val next = TagSearch.remove(cur, tag)
        if (next == cur) return
        searchState.value = searchState.value.copy(selectedTags = next, hits = emptyList())
        onQueryChange(searchState.value.query)
    }

    fun clearTagFilters() {
        searchState.value = searchState.value.copy(selectedTags = emptySet(), hits = emptyList(), rawHits = emptyList())
        onQueryChange(searchState.value.query)
    }

    /** Starts over: no query and no tag filters. */
    fun newSearch(query: String = "") {
        searchJob?.cancel()
        searchState.value = searchState.value.copy(selectedTags = emptySet(), hits = emptyList(), rawHits = emptyList(), searching = false)
        onQueryChange(query)
    }

    private fun saveChips(chips: List<com.vaulthome.app.search.TagChip>) {
        prefs.edit().putString("chips", TagChips.encode(chips)).apply()
    }

    /** Removes a saved shortcut chip. */
    fun removeChip(tag: String) {
        val chips = TagChips.remove(searchState.value.chips, tag)
        searchState.value = searchState.value.copy(chips = chips)
        saveChips(chips)
    }

    /** Picker suggestions; runs off the main thread (may read tags of uncached hit notes). */
    suspend fun tagSuggestions(filter: String): List<TagSuggestion> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val st = searchState.value
        TagChips.rank(
            frequencies = graph.tags.frequencies(),
            hits = st.rawHits.map { it.path to it.score },
            tagsOf = ::tagsOf,
            query = st.query,
            exclude = st.chips.map { it.tag }.toSet() + st.selectedTags,
            filter = filter,
        ).take(100)
    }

    fun toggleTag(tag: String) = addChip(tag)

    private fun tagsOf(path: String): Set<String> = taggedNotes[path]?.tags ?: graph.tags.get(path) ?: tagCache.getOrPut(path) {
        runCatching { graph.reader.readNote(path) }.getOrNull()?.let { SearchFilter.extractTags(it) } ?: emptySet()
    }

    /** Current tags read from the vault itself, so tag search neither depends on the embedding model nor on a stale index. */
    private suspend fun currentTaggedNotes(): List<Pair<com.vaulthome.app.vault.VaultFile, TaggedNote>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val tree = graph.store.treeUri()?.toString().orEmpty()
            val files = graph.reader.scanMarkdownFast()
            val result = ArrayList<Pair<com.vaulthome.app.vault.VaultFile, TaggedNote>>(files.size)
            for (file in files) {
                kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                    if (ctx[Job]?.isActive == false) throw kotlinx.coroutines.CancellationException()
                }
                val old = taggedNotes[file.relativePath]
                val note = if (old != null && old.tree == tree && old.mtime == file.mtime && old.size == file.size && file.mtime != 0L) old
                else {
                    val text = runCatching { graph.reader.readText(file.uri) }.getOrNull()
                    if (text == null) {
                        taggedNotes.remove(file.relativePath)
                        continue
                    }
                    val body = com.vaulthome.app.markdown.MarkdownBlocks.splitFrontmatter(text).body
                    TaggedNote(tree, file.mtime, file.size, TagSearch.extract(text), body.lines().flatMap { it.split(" ", "\t") }.filter { it.isNotBlank() }.joinToString(" ").take(180))
                        .also { taggedNotes[file.relativePath] = it }
                }
                result += file to note
            }
            val live = result.mapTo(HashSet()) { it.first.relativePath }
            taggedNotes.keys.retainAll(live)
            result
        }

    val home: StateFlow<HomeState> = searchState
    val index: StateFlow<IndexProgress> = graph.status.state.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        graph.status.state.value,
    )

    init {
        refresh()
        viewModelScope.launch {
            var previous = graph.status.state.value.phase
            graph.status.state.collect { progress ->
                if (progress.phase != previous && (progress.phase == "ready" || progress.phase == "error")) {
                    refresh()
                }
                previous = progress.phase
            }
        }
    }

    fun refresh() {
        tagCache.clear()
        taggedNotes.clear()
        viewModelScope.launch {
            val count = graph.database.chunks().chunkCount()
            searchState.value = searchState.value.copy(
                vaultGranted = graph.store.hasReadAccess(),
                modelReady = graph.models.isReady(),
                chunkCount = count,
            )
        }
    }

    fun onVaultPicked(uri: Uri) {
        val previous = graph.store.treeUri()
        graph.store.setTreeUri(uri)
        graph.reader.invalidate()
        viewModelScope.launch {
            if (previous != null && previous != uri) {
                newSearch()
                taggedNotes.clear()
                graph.database.chunks().clearChunks()
                graph.database.chunks().clearNotes()
                graph.tags.clear()
            }
            refresh()
        }
    }

    fun onQueryChange(value: String) {
        searchJob?.cancel()
        val tagged = searchState.value.selectedTags.isNotEmpty()
        if (!SearchFilter.shouldSearch(value) && !(tagged && value.isBlank())) {
            searchState.value = searchState.value.copy(
                query = value,
                hits = emptyList(),
                rawHits = emptyList(),
                searching = false,
                message = if (value.isBlank()) "" else "Type ${SearchFilter.MIN_QUERY}+ characters",
            )
            return
        }
        searchState.value = searchState.value.copy(query = value, message = "", searching = tagged)
        searchJob = viewModelScope.launch {
            delay(250)
            runSearch(value)
        }
    }

    fun downloadModel() {
        viewModelScope.launch {
            graph.status.update(
                IndexProgress(phase = "downloading", message = "Downloading the embedding model"),
            )
            try {
                graph.models.ensure { bytes, total ->
                    val message = if (total > 0) {
                        "Downloading model ${bytes / (1024 * 1024)} / ${total / (1024 * 1024)} MB"
                    } else {
                        "Downloading model ${bytes / (1024 * 1024)} MB"
                    }
                    graph.status.update(IndexProgress(phase = "downloading", message = message))
                }
                refresh()
                graph.status.update(IndexProgress(phase = "idle", message = "Model is in app storage"))
            } catch (error: Exception) {
                graph.status.update(
                    IndexProgress(phase = "error", message = error.message ?: "Download failed"),
                )
            }
        }
    }

    fun startIndex() {
        val request = OneTimeWorkRequestBuilder<IndexWorker>().build()
        WorkManager.getInstance(getApplication()).enqueueUniqueWork(
            IndexWorker.UNIQUE_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private suspend fun runSearch(value: String) {
        val query = value.trim()
        val selected = searchState.value.selectedTags
        if (query.isEmpty() && selected.isEmpty()) {
            searchState.value = searchState.value.copy(hits = emptyList(), searching = false, message = "")
            return
        }
        try {
            if (selected.isNotEmpty()) {
                searchState.value = searchState.value.copy(searching = true, message = "")
                val matching = currentTaggedNotes().filter { TagSearch.matchesAll(it.second.tags, selected) }
                val byPath = matching.associate { it.first.relativePath to it.second }
                val listed = matching.sortedWith(
                    compareByDescending<Pair<com.vaulthome.app.vault.VaultFile, TaggedNote>> { it.first.mtime }
                        .thenBy { it.first.relativePath.lowercase() },
                )
                var hits: List<SearchHit>
                var info = ""
                if (query.isEmpty()) {
                    hits = listed.map { (file, note) -> SearchHit(file.relativePath, "", note.snippet, 0f) }
                } else if (matching.isEmpty()) {
                    hits = emptyList()
                } else if (graph.models.isReady()) {
                    hits = graph.searcher.search(query, com.vaulthome.app.index.SearchConfig.TOP_K) { it in byPath }
                    // Notes not embedded yet are still searchable by their current text.
                    if (hits.isEmpty()) hits = lexical(matching, query)
                } else {
                    hits = lexical(matching, query)
                    info = "Embedding model not downloaded: showing text matches."
                }
                hits = TagSearch.filter(hits, selected, { it.path }) { byPath[it]?.tags ?: emptySet() }
                kotlinx.coroutines.currentCoroutineContext().let {
                    if (it[Job]?.isActive == false) throw kotlinx.coroutines.CancellationException()
                }
                val tagLabel = selected.joinToString(" and ") { "#" + it }
                searchState.value = searchState.value.copy(
                    hits = hits,
                    rawHits = hits,
                    searching = false,
                    message = if (hits.isEmpty()) "No hits with tag " + tagLabel else info,
                )
                return
            }

            if (!graph.models.isReady()) {
                searchState.value = searchState.value.copy(
                    hits = emptyList(),
                    searching = false,
                    message = "Download the embedding model before searching",
                )
                return
            }
            searchState.value = searchState.value.copy(searching = true, message = "")
            val raw = graph.searcher.search(query, com.vaulthome.app.index.SearchConfig.TOP_K)
            val hits = raw.take(com.vaulthome.app.index.SearchConfig.TOP_K)
            searchState.value = searchState.value.copy(
                hits = hits,
                rawHits = raw,
                searching = false,
                message = if (hits.isNotEmpty()) "" else "No hits yet. Index the vault first.",
                modelReady = true,
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            searchState.value = searchState.value.copy(
                searching = false,
                message = error.message ?: "Search failed",
            )
        }
    }

    private suspend fun lexical(
        notes: List<Pair<com.vaulthome.app.vault.VaultFile, TaggedNote>>,
        query: String,
    ): List<SearchHit> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val terms = query.split(" ", "\n", "\t").filter { it.isNotBlank() }
        notes.mapNotNull { (file, note) ->
            val text = runCatching { graph.reader.readText(file.uri) }.getOrNull() ?: return@mapNotNull null
            if (terms.all { file.relativePath.contains(it, ignoreCase = true) || text.contains(it, ignoreCase = true) })
                SearchHit(file.relativePath, "", note.snippet, 0f)
            else null
        }.take(com.vaulthome.app.index.SearchConfig.TOP_K)
    }
}
