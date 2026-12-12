package com.vaulthome.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.vaulthome.app.markdown.WikiLinks
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.vault.VaultFiles
import com.vaulthome.app.index.ObsidianLinks
import com.vaulthome.app.markdown.MarkdownBlocks
import com.vaulthome.app.markdown.MarkdownText
import com.vaulthome.app.markdown.SafeLinks
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PageInk = Color(0xFFE6E6E6)
private val PageMuted = Color(0xFF8A8A8A)
private val IconOn = Color(0xFFE6E6E6)
private val IconOff = Color(0xFF808080)

@Composable
fun NoteScreen(
    path: String,
    viewModel: VaultHomeViewModel,
    onBack: () -> Unit,
    /** True when [onBack] leads to another page (search / the notification's origin); false for the landing note, where back exits. */
    canLeave: Boolean = false,
    /** Shown under the path, e.g. when the landing page is a past daily note because today's is missing. */
    notice: String? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    topBar: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    /** True when this screen is a file opened from the graph page or a notification (do not cover it with Ask). */
    viewingOpenedFile: Boolean = false,
) {
    // In-app back stack for wikilink navigation; system back pops it before leaving the screen.
    // Keyed by [path] so a later open (the graph page, a notification, a search hit) does not restore
    // the previous file's stack: HomeScreen lives in one SaveableStateProvider, and NoteScreen sits
    // in the same composition slot as the daily note (if/else).
    var stack by rememberNoteStack(path)
    // One saveable slot per stack entry: scroll position / raw toggle survive back navigation,
    // Settings round-trips and process death; popped entries are dropped.
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val entryKey = "${stack.size - 1}:${stack.last()}"
    // Ask answer cache: back from a source opened from an Ask answer lands on that answer again.
    val askVm: com.vaulthome.app.ask.AskViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val ask by askVm.state.collectAsStateWithLifecycle()
    holder.SaveableStateProvider(entryKey) { NoteContent(
        path = stack.last(),
        onBack = {
            // Restores the answer when leaving the source note; if the source was the bottom note, stay on it
            // (the answer panel is shown over it) instead of leaving the screen.
            val restored = askVm.returnFrom(stack.last())
            if (stack.size > 1) { holder.removeState(entryKey); stack = NoteStack.pop(stack) } else if (!restored) onBack()
        },
        onOpenNote = { stack = NoteStack.push(stack, it) },
        viewModel = viewModel,
        canGoBack = NoteBack.showArrow(stack.size, canLeave, com.vaulthome.app.ask.AskCache.canReturnFrom(ask, stack.last())),
        notice = if (stack.size == 1) notice else null,
        actions = actions,
        topBar = topBar,
        viewingOpenedFile = viewingOpenedFile,
    ) }
}

/** The arrow does exactly what system back does, so it shows whenever back goes somewhere. */
object NoteBack {
    fun showArrow(stackSize: Int, canLeave: Boolean, canReturnToAnswer: Boolean) = stackSize > 1 || canLeave || canReturnToAnswer
}

/** Pure back-stack rules (unit-tested). */
object NoteStack {
    fun push(stack: List<String>, path: String) = if (stack.lastOrNull() == path) stack else stack + path
    fun pop(stack: List<String>) = if (stack.size > 1) stack.dropLast(1) else stack
    /** A new root path always starts its own stack; an existing stack is kept only when it already starts at [path]. */
    fun forRoot(path: String, current: List<String>?) =
        if (current == null || current.firstOrNull() != path) listOf(path) else current
}

/**
 * Back stack for [NoteScreen]. The save key includes the root path so leaving the screen (graph page,
 * settings) and opening a different file does not restore the previous file.
 */
@Composable
internal fun rememberNoteStack(path: String): androidx.compose.runtime.MutableState<List<String>> =
    androidx.compose.runtime.saveable.rememberSaveable(path, key = "note-stack:$path") {
        mutableStateOf(NoteStack.forRoot(path, null))
    }

@Composable
private fun NoteContent(path: String, onBack: () -> Unit, onOpenNote: (String) -> Unit, viewModel: VaultHomeViewModel,
    canGoBack: Boolean, notice: String?, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
    topBar: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)?,
    viewingOpenedFile: Boolean = false) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val isTtl = VaultFiles.isTurtle(path)
    var body by remember(path) { mutableStateOf("Loading the note…") }
    var error by remember(path) { mutableStateOf<String?>(null) }
    // True only when [body] is the vault file itself (what the Raw tab shows), not the indexed-chunk fallback.
    var fileLoaded by remember(path) { mutableStateOf(false) }
    var raw by rememberSaveable { mutableStateOf(false) }
    // Scroll is restored only after the body has loaded (an early restore would be clamped to the placeholder).
    val scroll = rememberScrollState()
    var savedScroll by rememberSaveable(path) { mutableStateOf(0) }
    var loaded by remember(path) { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        kotlinx.coroutines.android.awaitFrame()
        scroll.scrollTo(savedScroll)
        androidx.compose.runtime.snapshotFlow { scroll.value }.collect { savedScroll = it }
    }
    LaunchedEffect(path) {
        keyboard?.hide()
        val graph = (context.applicationContext as VaultHomeApp).graph
        val indexed = withContext(Dispatchers.IO) {
            graph.database.chunks().chunksFor(path).joinToString("\n\n") { chunk ->
                if (chunk.heading.isBlank()) chunk.chunkText else "${chunk.heading}\n\n${chunk.chunkText}"
            }
        }
        if (indexed.isNotBlank()) {
            body = indexed
        }
        val file = try {
            withContext(Dispatchers.IO) { graph.reader.readNote(path) }
        } catch (failure: Exception) {
            error = failure.message ?: "Could not read $path"
            null
        }
        if (file != null) {
            body = file
            fileLoaded = true
            error = null
        } else if (indexed.isBlank()) {
            error = error ?: "Could not read $path"
            body = ""
        } else if (error == null) {
            error = "Showing the indexed text. The full file could not be read."
        }
        loaded = true
    }
    SearchScaffold(viewModel = viewModel, onOpen = { if (it != path) onOpenNote(it) }, actions = actions, topBar = topBar, viewingOpenedFile = viewingOpenedFile) {
        IndexStatusLine(viewModel)
        Text(path, color = PageInk, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "Note path" })
        if (notice != null) {
            Text(notice, color = PageMuted, style = MaterialTheme.typography.bodySmall)
        }
        if (error != null) {
            Text(error!!, color = MaterialTheme.colorScheme.error)
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (canGoBack) BackArrow(onBack)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { raw = false }) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = if (isTtl) "Show grouped" else "Show rendered",
                    tint = if (!raw) IconOn else IconOff, modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = { raw = true }, modifier = Modifier.semantics { contentDescription = "Show raw" }) {
                Text("</>", color = if (raw) IconOn else IconOff, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium)
            }
            if (!com.vaulthome.app.x4.X4Payload.isVaultKeep(path)) {
                X4SendButton(onSend = { x4 ->
                    if (fileLoaded) x4.sendNote(path, body)
                    else Toast.makeText(context, "The note file is not loaded yet, so nothing was sent", Toast.LENGTH_SHORT).show()
                })
            }
            IconButton(onClick = {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ObsidianLinks.vaultFileUri(path)))
                try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { error = "Obsidian is not installed" }
            }) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Open in Obsidian",
                    tint = IconOff, modifier = Modifier.size(20.dp))
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF101010))
                // The grouped TTL view is a LazyColumn and scrolls itself; a verticalScroll parent would crash it.
                .let { if (isTtl && !raw) it else it.verticalScroll(scroll) }
                .padding(12.dp),
        ) {
            if (isTtl) {
                TtlNote(
                    source = body,
                    raw = raw,
                    onIri = { iri ->
                        clipboard.setText(AnnotatedString(iri))
                        Toast.makeText(context, "Copied IRI", Toast.LENGTH_SHORT).show()
                    },
                )
            } else if (raw) {
                SelectionContainer {
                    Text(
                        text = body,
                        color = PageInk,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                RenderedNote(
                    markdown = body,
                    onLink = { uri -> VaultLinkOpener.onLink(context, scope, uri, current = path, onOpenNote = onOpenNote) },
                    onWikiLink = { target -> VaultLinkOpener.onWikiLink(context, scope, target, current = path, onOpenNote = onOpenNote) },
                )
            }
        }
        Text(
            when {
                isTtl && raw -> "Raw Turtle"
                isTtl -> "Grouped triples (read-only)"
                raw -> "Raw note"
                else -> "Rendered note (read-only)"
            },
            color = PageMuted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Frontmatter stripped (tags shown as chips), body rendered by [MarkdownText]. Read-only. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RenderedNote(markdown: String, onLink: (String) -> Unit, onWikiLink: ((String) -> Unit)? = null) {
    val parts = remember(markdown) { MarkdownBlocks.splitFrontmatter(markdown) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (parts.tags.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                parts.tags.forEach { tag ->
                    Text(
                        "#$tag",
                        color = PageMuted,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.background(Color(0xFF1A1A1A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        SelectionContainer {
            MarkdownText(parts.body, onLink = onLink, onWikiLink = onWikiLink, modifier = Modifier.fillMaxWidth(), image = { VaultImage(it) })
        }
    }
}

/** Navigation back: a small arrow only (no text button). */
@Composable
fun BackArrow(onBack: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onBack, modifier = modifier.size(36.dp)) {
        Icon(
            androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back",
            tint = Color(0xFFB0B0B0), modifier = Modifier.size(22.dp),
        )
    }
}
