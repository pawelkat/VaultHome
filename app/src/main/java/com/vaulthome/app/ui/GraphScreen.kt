package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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

enum class GraphFilter(val label: String) { ALL("All"), TTL("TTL"), NOTES("Notes"), MISMATCHES("Mismatches") }

/**
 * Vault graph page (Step 3 + Step 1a): `.ttl` files and Markdown notes in the in-memory Oxigraph store, with
 * summary stats, link mismatches and the loaded files. Tapping a file or mismatch opens it ([onOpenFile] gets the
 * vault-relative path). Reload syncs incrementally; Rebuild drops the cache snapshot and loads everything again.
 */
@Composable
fun GraphScreen(onBack: () -> Unit, onOpenFile: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val model = (ctx.applicationContext as VaultHomeApp).graph.vaultGraph
    val state by model.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { model.loadIfNeeded() }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp)) {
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
        Box(Modifier.weight(1f).fillMaxWidth()) {
            GraphBody(
                state, onOpenFile,
                onCopy = { clipboard.setText(AnnotatedString(it)) },
                onRebuild = { model.rebuild() },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GraphBody(
    state: VaultGraphUiState,
    onOpenFile: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRebuild: () -> Unit = {},
) {
    var filter by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(GraphFilter.ALL) }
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
            Text("Dropped (no longer in the vault): ${result.removed.joinToString()}", color = Muted, style = MaterialTheme.typography.labelSmall)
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
                        Column(Modifier.fillMaxWidth().clickable { onOpenFile(m.path) }.padding(vertical = 8.dp)) {
                            Text(m.path, color = Ink, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                            Text("${m.kind} · ${m.key}", color = Bad, style = MaterialTheme.typography.labelMedium)
                            Text(m.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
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
                    FileRow(file, onOpen = { onOpenFile(file.path) }, onCopy = onCopy)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

@Composable
private fun FileRow(file: GraphFileRow, onOpen: () -> Unit, onCopy: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                file.path, color = if (file.error == null) Ink else Bad, fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
            )
            Text(
                if (file.error == null) "${"%,d".format(file.triples)} triples" else "failed",
                color = if (file.error == null) Muted else Bad, style = MaterialTheme.typography.labelMedium,
            )
        }
        if (file.error != null) {
            SelectionContainer {
                Text(file.error, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            OutlinedButton(onClick = { onCopy("${file.path}\n${file.error}") }) { Text("Copy error") }
        }
    }
}
