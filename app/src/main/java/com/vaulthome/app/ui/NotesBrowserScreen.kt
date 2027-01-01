package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.events.EventSyncService
import com.vaulthome.app.notes.NoteEntry
import com.vaulthome.app.notes.NotesBrowserLogic
import com.vaulthome.app.notes.NotesNav
import com.vaulthome.app.notes.NotesTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BrowserBg = Color(0xFF121212)
private val BrowserCard = Color(0xFF1C1C1C)
private val BrowserCardSelected = Color(0xFF283244)
private val BrowserInk = Color(0xFFE6E6E6)
private val BrowserMuted = Color(0xFF8A8A8A)
private val BrowserAccent = Color(0xFF9BC4F0)
private val BrowserDanger = Color(0xFFE57373)

@Composable
fun NotesAction() {
    IconButton(onClick = { NotesNav.show() }, modifier = Modifier.size(32.dp)) {
        Icon(NotesFolderIcon, contentDescription = "Notes browser", tint = Color(0xFFB0B0B0), modifier = Modifier.size(20.dp))
    }
}

/** Material Folder icon, inlined so we do not pull in material-icons-extended. */
private val NotesFolderIcon: ImageVector = ImageVector.Builder(
    name = "NotesFolder", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(10f, 4f); lineTo(4f, 4f)
        curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
        lineTo(2f, 18f)
        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
        horizontalLineToRelative(16f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
        verticalLineTo(8f)
        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
        horizontalLineToRelative(-8f)
        lineToRelative(-2f, -2f); close()
    }
}.build()

/** Material DeleteSweep icon, inlined so we do not pull in material-icons-extended. */
private val CleanOldIcon: ImageVector = ImageVector.Builder(
    name = "CleanOld", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(15f, 16f); horizontalLineToRelative(4f); verticalLineToRelative(2f); horizontalLineToRelative(-4f); close()
        moveTo(15f, 8f); horizontalLineToRelative(7f); verticalLineToRelative(2f); horizontalLineToRelative(-7f); close()
        moveTo(15f, 12f); horizontalLineToRelative(6f); verticalLineToRelative(2f); horizontalLineToRelative(-6f); close()
        moveTo(3f, 18f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(6f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(8f); horizontalLineTo(3f); verticalLineToRelative(10f); close()
        moveTo(14f, 5f); horizontalLineToRelative(-3f); lineToRelative(-1f, -1f); horizontalLineTo(6f)
        lineTo(5f, 5f); horizontalLineTo(2f); verticalLineToRelative(2f); horizontalLineToRelative(12f); close()
    }
}.build()

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotesBrowserScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by rememberSaveable { mutableStateOf(NotesTab.Threads) }
    var query by rememberSaveable { mutableStateOf("") }
    var notes by remember { mutableStateOf<List<NoteEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var deleting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var viewingNote by remember { mutableStateOf<NoteEntry?>(null) }
    var viewingText by remember { mutableStateOf<String?>(null) }
    var viewingLoading by remember { mutableStateOf(false) }
    var viewingRaw by rememberSaveable { mutableStateOf(false) }
    var confirmDeletePaths by remember { mutableStateOf<List<String>?>(null) }
    var showCleanOldDialog by remember { mutableStateOf(false) }
    var cleanOldDays by rememberSaveable { mutableIntStateOf(14) }
    var reloadKey by remember { mutableIntStateOf(0) }

    val loadTab: () -> Unit = { reloadKey++ }

    LaunchedEffect(activeTab, reloadKey) {
        loading = true
        selectionMode = false
        selectedPaths = emptySet()
        val loaded = withContext(Dispatchers.IO) {
            val reader = (context.applicationContext as VaultHomeApp).graph.reader
            runCatching {
                reader.scanMarkdownFast(activeTab.folderPrefix)
                    .map { NoteEntry(it.relativePath, it.mtime, it.size) }
            }.getOrDefault(emptyList())
        }
        notes = loaded
        loading = false
    }

    LaunchedEffect(viewingNote?.path) {
        val entry = viewingNote ?: return@LaunchedEffect
        viewingLoading = true
        viewingText = withContext(Dispatchers.IO) {
            (context.applicationContext as VaultHomeApp).graph.reader.readNote(entry.path)
        }
        viewingLoading = false
    }

    val performDelete: (List<String>) -> Unit = { paths ->
        if (paths.isNotEmpty() && !deleting) {
            deleting = true
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    EventSyncService.deleteNotes(context, paths)
                }
                val deletedSet = outcome.deleted.toSet()
                if (deletedSet.isNotEmpty()) {
                    notes = notes.filterNot { it.path in deletedSet }
                    selectedPaths = selectedPaths - deletedSet
                    if (selectedPaths.isEmpty()) selectionMode = false
                    if (viewingNote?.path in deletedSet) {
                        viewingNote = null
                        viewingText = null
                    }
                }
                val firstErr = outcome.failed.entries.firstOrNull()?.let { " (${it.key}: ${it.value})" }.orEmpty()
                statusMessage = NotesBrowserLogic.deleteSummary(outcome.deleted.size, outcome.failed.size, outcome.syncedViaEvents) + firstErr
                deleting = false
            }
        }
    }

    BackHandler {
        when {
            viewingNote != null -> { viewingNote = null; viewingText = null }
            selectionMode -> { selectionMode = false; selectedPaths = emptySet() }
            else -> onBack()
        }
    }

    val nowMs = remember(notes, reloadKey) { System.currentTimeMillis() }
    val visibleNotes = remember(notes, activeTab, query) {
        NotesBrowserLogic.filterAndSort(notes, activeTab, query)
    }

    if (viewingNote != null) {
        NoteInlineViewer(
            entry = viewingNote!!,
            text = viewingText,
            loading = viewingLoading,
            raw = viewingRaw,
            deleting = deleting,
            onToggleRaw = { viewingRaw = !viewingRaw },
            onBack = { viewingNote = null; viewingText = null },
            onDelete = { confirmDeletePaths = listOf(viewingNote!!.path) },
        )
    } else {
        Column(
            Modifier.fillMaxSize().background(BrowserBg).systemBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (selectionMode) { selectionMode = false; selectedPaths = emptySet() } else onBack()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BrowserInk)
                }
                Text(
                    if (selectionMode) "${selectedPaths.size} selected" else "Notes (${visibleNotes.size})",
                    color = BrowserInk,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectionMode) {
                    TextButton(onClick = {
                        selectedPaths = if (selectedPaths.size == visibleNotes.size) emptySet()
                        else visibleNotes.map { it.path }.toSet()
                    }) {
                        Text(if (selectedPaths.size == visibleNotes.size && visibleNotes.isNotEmpty()) "None" else "All", color = BrowserAccent)
                    }
                    IconButton(
                        onClick = { confirmDeletePaths = selectedPaths.sorted() },
                        enabled = selectedPaths.isNotEmpty() && !deleting,
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete selected notes",
                            tint = if (selectedPaths.isNotEmpty()) BrowserDanger else BrowserMuted,
                        )
                    }
                } else {
                    IconButton(
                        onClick = { showCleanOldDialog = true },
                        enabled = !loading && !deleting && notes.isNotEmpty(),
                    ) {
                        Icon(CleanOldIcon, contentDescription = "Delete old notes", tint = BrowserMuted)
                    }
                    IconButton(
                        onClick = { selectionMode = true },
                        enabled = !loading && !deleting && visibleNotes.isNotEmpty(),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Select notes", tint = BrowserMuted)
                    }
                    IconButton(onClick = loadTab, enabled = !loading && !deleting) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh notes", tint = BrowserMuted)
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NotesTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    FilterChip(
                        selected = selected,
                        onClick = { if (activeTab != tab) activeTab = tab },
                        label = { Text(tab.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = BrowserInk,
                            selectedContainerColor = BrowserAccent,
                            selectedLabelColor = Color.Black,
                        ),
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                placeholder = { Text("Filter ${activeTab.label.lowercase()} notes…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = BrowserMuted) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear filter", tint = BrowserMuted)
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFFB0B0B0),
                    unfocusedBorderColor = Color(0xFF555555),
                    focusedTextColor = BrowserInk,
                    unfocusedTextColor = BrowserInk,
                    cursorColor = BrowserInk,
                    focusedPlaceholderColor = BrowserMuted,
                    unfocusedPlaceholderColor = BrowserMuted,
                ),
            )

            if (loading || deleting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            statusMessage?.let { msg ->
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF1F2A36), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, color = BrowserInk, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { statusMessage = null }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = BrowserMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (!loading && visibleNotes.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isNotBlank()) "No notes matching \"$query\"."
                        else activeTab.folderPrefix?.let { "No notes in $it/." } ?: "No Markdown notes found.",
                        color = BrowserMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visibleNotes, key = { it.path }) { entry ->
                        val isSelected = entry.path in selectedPaths
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) BrowserCardSelected else BrowserCard, RoundedCornerShape(10.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (selectionMode) {
                                            selectedPaths = if (isSelected) selectedPaths - entry.path else selectedPaths + entry.path
                                        } else {
                                            viewingNote = entry
                                        }
                                    },
                                    onLongClick = {
                                        if (!selectionMode) selectionMode = true
                                        selectedPaths = selectedPaths + entry.path
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selectionMode) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedPaths = if (checked) selectedPaths + entry.path else selectedPaths - entry.path
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = BrowserAccent, checkmarkColor = Color.Black),
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    entry.name,
                                    color = BrowserInk,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (entry.folder.isNotEmpty()) {
                                    Text(
                                        entry.folder,
                                        color = BrowserMuted,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    "${NotesBrowserLogic.formatTimestamp(entry.effectiveTimestampMs, nowMs)} · ${NotesBrowserLogic.formatSize(entry.sizeBytes)}",
                                    color = BrowserMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                BrowserNoteTags(entry.path, entry.mtimeMs, reloadKey, enabled = !selectionMode)
                            }
                            if (!selectionMode) {
                                IconButton(
                                    onClick = { confirmDeletePaths = listOf(entry.path) },
                                    enabled = !deleting,
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete ${entry.name}", tint = BrowserMuted, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCleanOldDialog) {
        val candidates = remember(notes, cleanOldDays, nowMs) {
            NotesBrowserLogic.olderThan(notes, cleanOldDays, nowMs)
        }
        val scopeLabel = activeTab.folderPrefix?.let { "$it/" } ?: "All vault notes"
        AlertDialog(
            onDismissRequest = { showCleanOldDialog = false },
            containerColor = Color(0xFF1E1E1E),
            titleContentColor = BrowserInk,
            textContentColor = BrowserInk,
            title = { Text("Delete old notes") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Scope: $scopeLabel", color = BrowserMuted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NotesBrowserLogic.DEFAULT_CUTOFF_DAYS.forEach { d ->
                            FilterChip(
                                selected = cleanOldDays == d,
                                onClick = { cleanOldDays = d },
                                label = { Text("${d}d") },
                                colors = FilterChipDefaults.filterChipColors(
                                    labelColor = BrowserInk,
                                    selectedContainerColor = BrowserAccent,
                                    selectedLabelColor = Color.Black,
                                ),
                            )
                        }
                    }
                    Text(
                        if (candidates.isEmpty()) "No notes older than $cleanOldDays days."
                        else "${candidates.size} ${if (candidates.size == 1) "note" else "notes"} older than $cleanOldDays days:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (candidates.isNotEmpty()) {
                        Column(
                            Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            NotesBrowserLogic.previewPaths(candidates.map { it.path }).forEach { line ->
                                Text(line, color = BrowserMuted, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = candidates.isNotEmpty(),
                    onClick = {
                        showCleanOldDialog = false
                        confirmDeletePaths = candidates.map { it.path }
                    },
                ) {
                    Text("Review delete (${candidates.size})", color = if (candidates.isNotEmpty()) BrowserDanger else BrowserMuted)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCleanOldDialog = false }) {
                    Text("Cancel", color = BrowserInk)
                }
            },
        )
    }

    confirmDeletePaths?.let { paths ->
        val noun = if (paths.size == 1) "note" else "notes"
        AlertDialog(
            onDismissRequest = { confirmDeletePaths = null },
            containerColor = Color(0xFF1E1E1E),
            titleContentColor = BrowserInk,
            textContentColor = BrowserInk,
            title = { Text("Delete ${paths.size} $noun?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Removes the file(s) from the vault and publishes a vault-events delete so other devices remove them too.",
                        color = BrowserMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Column(
                        Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        NotesBrowserLogic.previewPaths(paths).forEach { line ->
                            Text(line, color = BrowserInk, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeletePaths = null
                    performDelete(paths)
                }) {
                    Text("Delete", color = BrowserDanger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeletePaths = null }) {
                    Text("Cancel", color = BrowserInk)
                }
            },
        )
    }
}

@Composable
private fun NoteInlineViewer(
    entry: NoteEntry,
    text: String?,
    loading: Boolean,
    raw: Boolean,
    deleting: Boolean,
    onToggleRaw: () -> Unit,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().background(BrowserBg).systemBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to list", tint = BrowserInk)
            }
            Column(Modifier.weight(1f)) {
                Text(entry.name, color = BrowserInk, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (entry.folder.isNotEmpty()) {
                    Text(entry.folder, color = BrowserMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = onToggleRaw) {
                Text(if (raw) "Rendered" else "Raw", color = BrowserAccent)
            }
            if (!text.isNullOrEmpty()) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) {
                    Text("Copy", color = BrowserInk)
                }
            }
            IconButton(onClick = onDelete, enabled = !deleting) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete note", tint = BrowserDanger)
            }
        }
        when {
            loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = BrowserAccent)
            }
            text == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Could not read ${entry.path}.", color = BrowserMuted)
            }
            raw -> SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text(text, color = BrowserInk, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(24.dp))
                }
            }
            else -> SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    RenderedNote(markdown = text, onLink = { LinkOpener.open(context, it) })
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun BrowserNoteTags(path: String, mtime: Long, reloadKey: Int, enabled: Boolean) {
    val onTag = com.vaulthome.app.markdown.LocalTagClick.current ?: return
    val context = LocalContext.current
    val tags by androidx.compose.runtime.produceState<List<String>>(emptyList(), path, mtime, reloadKey) {
        value = withContext(Dispatchers.IO) {
            val reader = (context.applicationContext as VaultHomeApp).graph.reader
            try {
                reader.readNote(path)?.let { com.vaulthome.app.search.TagSearch.extract(it).sorted() } ?: emptyList()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
    NoteTagRow(tags, onTag = onTag, enabled = enabled)
}
