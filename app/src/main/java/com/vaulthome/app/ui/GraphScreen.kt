package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.style.TextDecoration
import com.vaulthome.app.graph.TripleInspector
import com.vaulthome.app.graph.TripleInspectResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.graph.GraphFileKind
import com.vaulthome.app.graph.GraphFileRow
import com.vaulthome.app.graph.VaultGraphSync
import com.vaulthome.app.graph.VaultGraphUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Opens the temporary TTL graph page from the top-bar icon (same pattern as Chat / Devices).
 * [returnOnClose] is set when a file is opened from the list, so closing that file's TTL view comes back here.
 */
object GraphNav {
    private val mutable = MutableStateFlow(false)
    val open: StateFlow<Boolean> = mutable

    @Volatile
    var returnOnClose = false

    fun show() { mutable.value = true }
    fun hide() { mutable.value = false }

    /** Leave for a file's TTL view; closing that view returns to this page. */
    fun leaveForFile() { returnOnClose = true; hide() }

    /** Called when the file view is closed: true when the page should reopen. */
    fun consumeReturn(): Boolean = returnOnClose.also { returnOnClose = false }
}

@Composable
fun GraphAction() {
    IconButton(onClick = { GraphNav.show() }, modifier = Modifier.size(32.dp)) {
        Icon(GraphIcon, contentDescription = "TTL graph", tint = Color(0xFFB0B0B0), modifier = Modifier.size(20.dp))
    }
}

/** Material AccountTree icon, inlined so we don't pull in material-icons-extended. */
private val GraphIcon: ImageVector = ImageVector.Builder(
    name = "AccountTree", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).addPath(
    pathData = addPathNodes("M22,11V3h-7v3H9V3H2v8h7V8h2v10h4v3h7v-8h-7v3h-2V8h2v3z"),
    fill = SolidColor(Color.Black),
).build()

private val Bad = Color(0xFFE57373)

enum class GraphPage(val label: String) { DIAGRAM("Diagram"), FILES("Files") }

enum class GraphFilter(val label: String) { ALL("All"), TTL("TTL"), NOTES("Notes"), MISMATCHES("Mismatches") }

/**
 * Vault graph page (Step 3 + Step 1a): `.ttl` files and Markdown notes in the in-memory Oxigraph store, with
 * summary stats, link mismatches and the loaded files. Tapping a file or mismatch opens it ([onOpenFile] gets the
 * vault-relative path). Reload syncs incrementally; Rebuild drops the cache snapshot and loads everything again.
 */
@Composable
fun GraphScreen(onBack: () -> Unit, onOpenFile: (String) -> Unit) {
    val ctx = LocalContext.current
    val model = (ctx.applicationContext as VaultHomeApp).graph.vaultGraph
    val state by model.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var inspecting by remember { mutableStateOf<String?>(null) }
    var inspected by remember { mutableStateOf<TripleInspectResult?>(null) }
    LaunchedEffect(Unit) { model.loadIfNeeded() }
    LaunchedEffect(inspecting, state.result) {
        val path = inspecting
        inspected = if (path == null) null else model.inspect(path)
    }
    val closeInspector = { inspecting = null }
    BackHandler(onBack = { if (inspecting != null) closeInspector() else onBack() })

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp)) {
        val path = inspecting
        if (path != null) {
            TripleInspectorView(
                path = path,
                result = inspected,
                onBack = closeInspector,
                onOpenFile = { inspecting = null; onOpenFile(path) },
                onCopy = { clipboard.setText(AnnotatedString(it)) },
                onOpenNote = { note -> inspecting = null; onOpenFile(note) },
                onIri = { iri ->
                    clipboard.setText(AnnotatedString(iri))
                    android.widget.Toast.makeText(ctx, "Copied IRI", android.widget.Toast.LENGTH_SHORT).show()
                },
            )
            return@Column
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Ink)
            }
            Text("Vault graph", style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
            if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { model.reload() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Sync graph", tint = Color(0xFFB0B0B0))
            }
        }
        var page by remember { mutableStateOf(GraphPage.DIAGRAM) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GraphPage.entries.forEach { p ->
                FilterChip(selected = page == p, onClick = { page = p }, label = { Text(p.label) }, modifier = Modifier.testTag("graph-page:${p.name}"))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
          if (page == GraphPage.DIAGRAM) {
            ClassDiagramView(sync = model.sync, reloadKey = state.result, onOpenFile = onOpenFile)
          } else GraphBody(
                state, onOpenFile,
                onCopy = { clipboard.setText(AnnotatedString(it)) },
                onRebuild = { model.rebuild() },
                onInspect = { inspecting = it },
            )
        }
    }
}

private val Link = Color(0xFF8AB4F8)

/** A clearly styled text link (accent colour, underlined). */
@Composable
private fun LinkText(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, tag: String? = null) {
    Text(
        text,
        color = Link,
        style = MaterialTheme.typography.labelLarge.copy(textDecoration = TextDecoration.Underline),
        modifier = modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GraphBody(
    state: VaultGraphUiState,
    onOpenFile: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRebuild: () -> Unit = {},
    onInspect: (String) -> Unit = {},
) {
    var filter by remember { mutableStateOf(GraphFilter.ALL) }
    Column(Modifier.fillMaxSize()) {
        state.fatal?.let { fatal ->
            Text("Could not load the graph.", color = Bad, style = MaterialTheme.typography.bodyMedium)
            SelectionContainer {
                Text(fatal, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onCopy(fatal) }) { Text("Copy error") }
                OutlinedButton(onClick = onRebuild, enabled = !state.loading) { Text("Rebuild") }
            }
        }
        val result = state.result
        if (result == null) {
            if (state.fatal == null) Text(state.stage ?: "Loading…", color = Muted, style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        state.backendLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelSmall) }
        VaultGraphSync.summaryLines(result).forEachIndexed { i, line ->
            Text(line, color = if (i == 0) Ink else Muted, style = if (i == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall)
        }
        if (state.loading) Text(state.stage ?: "Syncing…", color = Muted, style = MaterialTheme.typography.labelSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onRebuild, enabled = !state.loading) { Text("Rebuild") }
            if (result.failed.isNotEmpty()) {
                OutlinedButton(onClick = { onCopy(result.failed.joinToString("\n\n") { "${it.path}\n${it.error}" }) }) { Text("Copy all errors") }
            }
        }
        if (result.removed.isNotEmpty()) {
            SelectionContainer {
                Text("Dropped (no longer in the vault): ${result.removed.joinToString()}", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GraphFilter.entries.forEach { f ->
                val n = when (f) {
                    GraphFilter.ALL -> result.files.size
                    GraphFilter.TTL -> result.files.count { it.kind == GraphFileKind.TTL }
                    GraphFilter.NOTES -> result.files.count { it.kind == GraphFileKind.NOTE }
                    GraphFilter.MISMATCHES -> result.mismatches.size
                }
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} $n") })
            }
        }
        Text(
            "Long-press a path or title to select and copy it. Tap Open to open the file, or the triple count to list its triples.",
            color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 2.dp),
        )
        if (result.files.isEmpty() && result.mismatches.isEmpty()) {
            Text(
                "No .ttl or Markdown files found. Pick the vault in Settings, then reload.",
                color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp),
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (filter == GraphFilter.ALL || filter == GraphFilter.MISMATCHES) {
                if (result.mismatches.isEmpty()) {
                    if (filter == GraphFilter.MISMATCHES) item { Text("No link mismatches.", color = Muted, modifier = Modifier.padding(vertical = 8.dp)) }
                } else {
                    item { Text("Link mismatches", color = Ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                    items(result.mismatches) { m ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            SelectionContainer {
                                Column {
                                    Text(m.path, color = Ink, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                                    Text("${m.kind} · ${m.key}", color = Bad, style = MaterialTheme.typography.labelMedium)
                                    Text(m.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            LinkText("Open", onClick = { onOpenFile(m.path) }, tag = "open:${m.path}")
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            if (filter != GraphFilter.MISMATCHES) {
                val files = result.files.filter {
                    when (filter) {
                        GraphFilter.TTL -> it.kind == GraphFileKind.TTL
                        GraphFilter.NOTES -> it.kind == GraphFileKind.NOTE
                        else -> true
                    }
                }
                if (filter == GraphFilter.ALL && result.mismatches.isNotEmpty()) {
                    item { Text("Files", color = Ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                }
                items(files, key = { it.path }) { file ->
                    FileRow(file, onOpen = { onOpenFile(file.path) }, onCopy = onCopy, onInspect = { onInspect(file.path) })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

/**
 * One file. The title and path are selectable (long-press to copy) and not clickable, so selection and opening never
 * compete; opening the file and the triple inspector are explicit links on their own line.
 */
@Composable
private fun FileRow(file: GraphFileRow, onOpen: () -> Unit, onCopy: (String) -> Unit, onInspect: () -> Unit) {
    val title = file.path.substringAfterLast('/')
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp)) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth()) {
                Text(title, color = if (file.error == null) Ink else Bad, style = MaterialTheme.typography.bodyLarge)
                if (title != file.path) {
                    Text(file.path, color = Muted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            LinkText("Open", onClick = onOpen, tag = "open:${file.path}")
            if (file.error == null) {
                val n = file.triples
                LinkText("${"%,d".format(n)} triple${if (n == 1L) "" else "s"}", onClick = onInspect, tag = "triples:${file.path}")
            } else {
                Text("failed", color = Bad, style = MaterialTheme.typography.labelMedium)
                LinkText("Show triples", onClick = onInspect)
            }
        }
        if (file.error != null) {
            SelectionContainer {
                Text(file.error, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            OutlinedButton(onClick = { onCopy("${file.path}\n${file.error}") }) { Text("Copy error") }
        }
    }
}

/** The triples of one file's named graph. Header and triples are selectable; Copy puts all of them on the clipboard. */
@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.TripleInspectorView(
    path: String,
    result: TripleInspectResult?,
    onBack: () -> Unit,
    onOpenFile: (() -> Unit)?,
    onCopy: (String) -> Unit,
    /** Opens a vault note by vault-relative path (tapping its `urn:vault:note:` IRI). */
    onOpenNote: ((String) -> Unit)? = null,
    /** A tapped IRI that is neither defined in this view nor a note: the TTL viewer copies it. */
    onIri: (String) -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to graph", tint = Ink)
        }
        Text("Triples", style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
        if (result == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else OutlinedButton(onClick = { onCopy(TripleInspector.copyText(result)) }, enabled = result.error == null) { Text("Copy") }
    }
    SelectionContainer {
        Column(Modifier.fillMaxWidth()) {
            Text(path.substringAfterLast('/'), color = Ink, style = MaterialTheme.typography.bodyLarge)
            Text(path, color = Ink, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            if (result != null) {
                Text(result.graphIri, color = Muted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (onOpenFile != null) LinkText("Open file", onClick = onOpenFile)
    if (result == null) {
        Text("Loading triples…", color = Muted, style = MaterialTheme.typography.bodyMedium)
        return
    }
    result.error?.let {
        SelectionContainer { Text(it, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        return
    }
    Text(
        "${result.triples.size} triple${if (result.triples.size == 1) "" else "s"} · ${"%.0f".format(java.util.Locale.ROOT, result.elapsedMs)} ms" +
            if (result.truncated) " · capped at ${TripleInspector.MAX_ROWS}" else "",
        color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp),
    )
    if (result.triples.isEmpty()) {
        Text("No triples in this file's graph.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        return
    }
    // The same Turtle text as the Copy button, shown with the clickable TTL viewer used for .ttl files: grouped by
    // subject, tapping an IRI jumps to its definition in this view, a note IRI opens that note, anything else is copied.
    val ttl = remember(result) { TripleInspector.turtle(result.triples) }
    Text(
        "Tap an IRI to jump to its definition here or open its note; other IRIs are copied.",
        color = Muted, style = MaterialTheme.typography.labelSmall,
    )
    Box(Modifier.weight(1f).fillMaxWidth()) {
        TtlNote(
            source = ttl,
            raw = false,
            onIri = { iri ->
                val note = TripleInspector.notePathOf(iri)
                if (note != null && onOpenNote != null) onOpenNote(note) else onIri(iri)
            },
        )
    }
}
