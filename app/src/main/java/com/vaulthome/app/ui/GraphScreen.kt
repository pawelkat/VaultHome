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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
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
import com.vaulthome.app.graph.TtlFileStatus
import com.vaulthome.app.graph.TtlGraphLoader
import com.vaulthome.app.graph.TtlGraphUiState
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

/**
 * TTL files parsed into the in-memory Oxigraph store: path, triple count, and the parse error when a file failed.
 * Tapping a row opens that file in the rendered TTL view ([onOpenFile] gets the vault-relative path).
 */
@Composable
fun GraphScreen(onBack: () -> Unit, onOpenFile: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val model = (ctx.applicationContext as VaultHomeApp).graph.ttlGraph
    val state by model.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { model.loadIfNeeded() }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Ink)
            }
            Text("TTL graph", style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
            if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { scope.launch { model.reload() } }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Reload TTL files", tint = Color(0xFFB0B0B0))
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) {
            GraphBody(state, onOpenFile, onCopy = { clipboard.setText(AnnotatedString(it)) })
        }
    }
}

@Composable
internal fun GraphBody(state: TtlGraphUiState, onOpenFile: (String) -> Unit, onCopy: (String) -> Unit) {
    val result = state.result
    state.fatal?.let { fatal ->
        Text("Could not load the graph.", color = Bad, style = MaterialTheme.typography.bodyMedium)
        SelectionContainer {
            Text(fatal, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { onCopy(fatal) }) { Text("Copy error") }
    }
    if (result == null) {
        // A load in progress shows what it is doing and the files loaded so far, so the page is never blank.
        if (state.fatal == null) Text(state.stage ?: "Loading…", color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (state.partial.isNotEmpty()) FileList(state.partial, onOpenFile, onCopy)
        return
    }
    state.backendLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelSmall) }
    Text(TtlGraphLoader.summary(result), color = Ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
    if (result.failed.isNotEmpty()) {
        OutlinedButton(onClick = { onCopy(TtlGraphLoader.errorReport(result)) }) { Text("Copy all errors") }
    }
    if (result.removed.isNotEmpty()) {
        Text("Dropped (no longer in the vault): ${result.removed.joinToString()}", color = Muted, style = MaterialTheme.typography.labelSmall)
    }
    if (result.files.isEmpty()) {
        Text(
            "No .ttl files found. Pick the vault in Settings, then reload.",
            color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp),
        )
        return
    }
    FileList(result.files, onOpenFile, onCopy)
}

@Composable
private fun FileList(files: List<TtlFileStatus>, onOpenFile: (String) -> Unit, onCopy: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(files, key = { it.path }) { file ->
            FileRow(file, onOpen = { onOpenFile(file.path) }, onCopy = onCopy)
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun FileRow(file: TtlFileStatus, onOpen: () -> Unit, onCopy: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                file.path, color = if (file.ok) Ink else Bad, fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
            )
            Text(
                if (file.ok) "${"%,d".format(file.triples)} triples" else "failed",
                color = if (file.ok) Muted else Bad, style = MaterialTheme.typography.labelMedium,
            )
        }
        if (file.error != null) {
            SelectionContainer {
                Text(file.error, color = Bad, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            OutlinedButton(onClick = { onCopy("${file.path}\n${file.error}") }) { Text("Copy error") }
        } else {
            Text("%.1f ms".format(file.ms), color = Muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}
