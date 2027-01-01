package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.search.HistoryEntry
import com.vaulthome.app.search.QueryMode
import com.vaulthome.app.search.SearchFilter
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.vaulthome.app.ask.AskBadge
import com.vaulthome.app.ask.AskTurn
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.AskMarkdown
import com.vaulthome.app.ask.AskOutcome
import com.vaulthome.app.ask.AskTarget
import com.vaulthome.app.ask.AskViewModel
import com.vaulthome.app.markdown.WikiLinks

val TagPalette = listOf(Color(0xFF4A90E2), Color(0xFFF2A93B), Color(0xFF5CC489), Color(0xFFE5677A), Color(0xFFA77BE0), Color(0xFF3FC1C9), Color(0xFFD9D45B), Color(0xFFE08A4F))

/**
 * Screen frame with the vault search bar on top. While the bar has focus a dropdown overlay is shown
 * below it: tag chips (persisted; journal / reminder by default, '+' adds from the tag index, 'x' removes) and live results (>= 3 chars, 250 ms debounce in the VM).
 * Tapping a result calls [onOpen] and closes the overlay; back, tapping outside or hiding the IME closes it.
 *
 * When Ask is enabled in Settings, a compact Search ↔ Ask switch sits in the top bar left of Settings (mode persisted in AskSettings).
 * In Ask mode the prompt sits at the bottom (multi-turn chat layout) and keeps the current Ask styling
 * (provider badge, RenderedNote answers, sources, model choice). Search keeps its input at the top.
 * History is the same list for both modes and is opened from the icon next to the active field.
 * Opening a source only hides the thread (in-memory cache in [AskViewModel]); back from that note shows it again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScaffold(
    viewModel: VaultHomeViewModel,
    onOpen: (String) -> Unit,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    topBar: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    /** True when this frame is showing a file the user just opened (graph page, notification). */
    viewingOpenedFile: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val home by viewModel.home.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val askStore = remember { (ctx.applicationContext as VaultHomeApp).graph.askSettings }
    val askSettings by askStore.state.collectAsStateWithLifecycle()
    val askVm: AskViewModel = viewModel()
    val ask by askVm.state.collectAsStateWithLifecycle()
    val askMode = askSettings.askActive
    val askBusy = ask.busy
    val showAnswer = com.vaulthome.app.ask.AskCache.visible(ask, askMode)
    val focusManager = LocalFocusManager.current
    var open by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var composerMode by rememberSaveable { mutableStateOf(AskComposerMode.Compact) }
    var barBottom by remember { mutableIntStateOf(0) }
    val historyStore = remember { (ctx.applicationContext as VaultHomeApp).graph.queryHistory }
    val history by historyStore.state.collectAsStateWithLifecycle()
    val sessionStore = remember { (ctx.applicationContext as VaultHomeApp).graph.askSessions }
    val sessionDoc by sessionStore.state.collectAsStateWithLifecycle()
    val historyItems = remember(history, sessionDoc) {
        com.vaulthome.app.search.HistoryItems.merge(history, sessionDoc.sessions, sessionDoc.activeId)
    }
    val close = { open = false; picker = false; showHistory = false; focusManager.clearFocus(force = true) }
    val pendingTagSearch by viewModel.openTagSearch.collectAsStateWithLifecycle()
    LaunchedEffect(pendingTagSearch, askMode) {
        if (pendingTagSearch) {
            if (askMode) {
                askVm.modeChanged()
                askStore.update { it.copy(askMode = false) }
            } else {
                focusManager.clearFocus(force = true)
                picker = false
                showHistory = false
                open = true
                viewModel.consumeTagSearch()
            }
        }
    }
    val recordSearch = { q: String ->
        if (SearchFilter.shouldSearch(q)) historyStore.record(q, QueryMode.Search)
    }
    val replay = { item: com.vaulthome.app.search.HistoryItem ->
        showHistory = false
        when (item) {
            is com.vaulthome.app.search.HistoryItem.Session -> {
                if (!askMode) askVm.modeChanged()
                askStore.update { cur ->
                    cur.copy(
                        askMode = true,
                        agentWorkerId = if (item.session.turns.isNotEmpty()) item.session.agentWorker else cur.agentWorkerId,
                    )
                }
                askVm.openSession(item.session.id)
                focusManager.clearFocus(force = true)
            }
            is com.vaulthome.app.search.HistoryItem.Search -> {
                if (askMode) askVm.modeChanged()
                askStore.update { it.copy(askMode = false) }
                viewModel.newSearch(item.entry.text)
                recordSearch(item.entry.text)
                open = true
            }
        }
    }
    BackHandler(enabled = open) { if (picker) picker = false else close() }
    BackHandler(enabled = showHistory && !open) { showHistory = false }
    BackHandler(enabled = askMode && composerMode == AskComposerMode.Expanded) { composerMode = AskComposerMode.Compact }
    // Back over an Ask answer (or a running ask) returns to the note underneath.
    BackHandler(enabled = !open && !showHistory && SearchAskLayout.showsAskThread(askMode, showAnswer || askBusy, viewingOpenedFile)) { askVm.dismissAnswer() }
    val ime = WindowInsets.isImeVisible
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(ime, open) {
        if (!open) imeSeen = false
        else if (ime) imeSeen = true
        else if (imeSeen) close()
    }
    LaunchedEffect(askMode) { composerMode = AskComposerPolicy.afterModeChange(askMode, composerMode); if (askMode) { open = false; picker = false } }
    val submitAsk = { if (AskComposerPolicy.canSubmit(ask.question, askBusy)) { composerMode = AskComposerPolicy.afterSubmit(); askVm.ask(); focusManager.clearFocus(force = true) } }
    val submitSearch = { recordSearch(home.query); close() }
    val toggleHistory = {
        showHistory = !showHistory
        if (showHistory) { open = false; picker = false; focusManager.clearFocus(force = true) }
    }
    val fieldAtBottom = SearchAskLayout.fieldSlot(askMode) == QueryFieldSlot.Bottom
    val queryColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Color(0xFFB0B0B0), unfocusedBorderColor = Color(0xFF8A8A8A),
        focusedTextColor = Color(0xFFE6E6E6), unfocusedTextColor = Color(0xFFE6E6E6),
        cursorColor = Color(0xFFE6E6E6),
        focusedPlaceholderColor = Color(0xFF8A8A8A), unfocusedPlaceholderColor = Color(0xFF8A8A8A),
        focusedTrailingIconColor = Color(0xFF8A8A8A), unfocusedTrailingIconColor = Color(0xFF8A8A8A),
    )
    val queryRow: @Composable (includeActions: Boolean) -> Unit = { includeActions ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.onGloballyPositioned { barBottom = (it.positionInParent().y + it.size.height).toInt() },
        ) {
            IconButton(onClick = toggleHistory, modifier = Modifier.size(36.dp)) {
                Icon(HistoryIcon, contentDescription = "Search and Ask history", tint = Color(0xFFB0B0B0), modifier = Modifier.size(22.dp))
            }
            OutlinedTextField(
                value = if (askMode) ask.question else home.query,
                onValueChange = if (askMode) askVm::onQuestionChange else viewModel::onQueryChange,
                modifier = Modifier.weight(1f)
                    .onFocusChanged { if (it.isFocused && !askMode) open = true }
                    .semantics { contentDescription = if (askMode) "Ask prompt" else "Search the vault" },
                singleLine = !askMode,
                minLines = if (askMode) AskComposerPolicy.COMPACT_MIN_LINES else 1,
                maxLines = if (askMode) AskComposerPolicy.COMPACT_MAX_LINES else 1,
                shape = RoundedCornerShape(if (askMode) 22.dp else 28.dp),
                placeholder = { Text(if (!askMode) "Search the vault" else askSettings.agentWorkerId?.let { "Message $it…" } ?: "Ask a question…") },
                keyboardOptions = KeyboardOptions(imeAction = if (askMode) ImeAction.Default else ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitSearch() }, onSend = { submitAsk() }),
                colors = queryColors,
                trailingIcon = {
                    if (askMode) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { composerMode = AskComposerPolicy.toggle(composerMode) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(ExpandIcon, contentDescription = "Expand ask prompt", tint = Color(0xFFB0B0B0), modifier = Modifier.size(18.dp))
                            }
                            if (askBusy) {
                                IconButton(onClick = askVm::cancel, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Cancel ask", modifier = Modifier.size(18.dp))
                                }
                            } else if (ask.question.isNotEmpty()) {
                                IconButton(onClick = { askVm.onQuestionChange("") }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear question", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    } else if (home.query.isNotEmpty() || home.selectedTags.isNotEmpty()) {
                        IconButton(onClick = { viewModel.newSearch() }) { Icon(Icons.Filled.Close, contentDescription = "Clear search") }
                    }
                },
            )
            if (askMode) {
                val canSend = AskComposerPolicy.canSubmit(ask.question, askBusy)
                IconButton(
                    onClick = submitAsk,
                    enabled = canSend,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        SendPromptIcon,
                        contentDescription = "Send prompt",
                        tint = if (canSend) Color(0xFF9BC4F0) else Color(0xFF555555),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (includeActions) actions()
        }
    }
    // Remote/local badge: remote chat providers from the Ask providers graph (live caps, else the bundled ontology).
    val askProviderState by com.vaulthome.app.ask.ProviderMonitor.state.collectAsStateWithLifecycle()
    val remoteAskIds = com.vaulthome.app.ask.ProviderRouting.remoteChatIds(
        com.vaulthome.app.ask.ProviderRouting.all(askProviderState.manifests, askSettings, outdated = askProviderState.outdated.keys),
    )
    Box(Modifier.fillMaxSize().systemBarsPadding().then(if (fieldAtBottom) Modifier.imePadding() else Modifier)) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Top bar: [remote/local] [Search ◯ Ask] [Settings]. In Ask mode the reindex action moves here
            // so the prompt can sit at the bottom.
            if (topBar != null || askSettings.askEnabled || fieldAtBottom) {
                TopBarRow(
                    askSwitch = if (!askSettings.askEnabled) null else { m ->
                        CompactAskSwitch(askMode = askMode, target = askSettings.target(remoteAskIds), modifier = m) { mode ->
                            close()
                            if (mode != askMode) askVm.modeChanged()
                            askStore.update { it.copy(askMode = mode) }
                        }
                    },
                ) {
                    if (fieldAtBottom) {
                        val canReset = ask.turns.isNotEmpty() || ask.question.isNotEmpty() || askBusy
                        IconButton(onClick = askVm::newChat, enabled = canReset, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.Add, contentDescription = "New session", tint = Color(0xFFB0B0B0))
                        }
                        actions()
                    }
                    if (topBar != null) topBar()
                }
            }
            if (!fieldAtBottom) queryRow(true)
            if (askMode && askBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                val line = ask.agentPending?.let(AskMarkdown::agentPhaseText) ?: ask.phase?.let { AskMarkdown.phaseText(it, ask.phaseHost) }
                line?.let { Text(it, color = Color(0xFF8A8A8A), style = MaterialTheme.typography.labelSmall) }
            }
            val showThread = SearchAskLayout.showsAskThread(askMode, showAnswer || askBusy, viewingOpenedFile)
            if (showThread) {
                AskConversation(
                    turns = ask.turns,
                    pending = ask.agentPending,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onOpen = { path -> askVm.openSource(path); onOpen(path) },
                )
            } else if (fieldAtBottom) {
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!viewingOpenedFile && ask.turns.any { it.outcome != null }) {
                        androidx.compose.material3.TextButton(onClick = askVm::modeChanged) {
                            Text("Show conversation", color = Color(0xFF9BC4F0))
                        }
                    }
                    content()
                }
            } else {
                content()
            }
            if (fieldAtBottom) queryRow(false)
        }
        if (askMode && composerMode == AskComposerMode.Expanded) {
            Column(
                Modifier.fillMaxSize().background(Color(0xFF121212)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            askSettings.agentWorkerId?.let { "Message $it" } ?: "Ask prompt",
                            color = Color(0xFFE6E6E6),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            AskComposerPolicy.statsLabel(ask.question),
                            color = Color(0xFF8A8A8A),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (ask.question.isNotEmpty() && !askBusy) {
                        androidx.compose.material3.TextButton(onClick = { askVm.onQuestionChange("") }) {
                            Text("Clear", color = Color(0xFF8A8A8A))
                        }
                    }
                    IconButton(onClick = { composerMode = AskComposerMode.Compact }) {
                        Icon(CollapseIcon, contentDescription = "Collapse ask prompt", tint = Color(0xFFE6E6E6))
                    }
                }
                OutlinedTextField(
                    value = ask.question,
                    onValueChange = askVm::onQuestionChange,
                    modifier = Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = "Expanded ask prompt" },
                    singleLine = false,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(askSettings.agentWorkerId?.let { "Write a message for $it…" } ?: "Write your prompt…") },
                    colors = queryColors,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.TextButton(onClick = { composerMode = AskComposerMode.Compact }) {
                        Text("Collapse", color = Color(0xFFB0B0B0))
                    }
                    if (askBusy) {
                        androidx.compose.material3.Button(onClick = askVm::cancel) {
                            Text("Cancel")
                        }
                    } else {
                        val canSend = AskComposerPolicy.canSubmit(ask.question, askBusy)
                        androidx.compose.material3.Button(onClick = submitAsk, enabled = canSend) {
                            Icon(SendPromptIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send")
                        }
                    }
                }
            }
        }
        if (open) {
            val top = with(LocalDensity.current) { barBottom + 16.dp.roundToPx() + 4.dp.roundToPx() }
            // Scrim: tap outside closes.
            Box(
                Modifier.fillMaxSize().offset { IntOffset(0, top) }.background(Color(0x99000000))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() },
            )
            Column(
                Modifier.offset { IntOffset(0, top) }.padding(horizontal = 16.dp).fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .background(Color(0xFF1A1A1A), RoundedCornerShape(12.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    home.selectedTags.forEachIndexed { i, tag ->
                        val c = TagPalette[i % TagPalette.size]
                        FilterChip(
                            selected = true,
                            // Already an active filter: tapping it again changes nothing.
                            onClick = { },
                            label = { Text("#$tag") },
                            trailingIcon = {
                                Icon(
                                    Icons.Filled.Close, contentDescription = "Remove #$tag",
                                    modifier = Modifier.size(16.dp).clickable { viewModel.removeTagFilter(tag) },
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                labelColor = c, iconColor = c, selectedContainerColor = c, selectedLabelColor = Color.Black,
                                selectedLeadingIconColor = Color.Black, selectedTrailingIconColor = Color.Black,
                            ),
                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = true, borderColor = c),
                        )
                    }
                    IconButton(onClick = { picker = !picker }) {
                        Icon(Icons.Filled.Add, contentDescription = "Add tag chip", tint = Color(0xFFE6E6E6))
                    }
                    if (home.selectedTags.isNotEmpty()) {
                        androidx.compose.material3.TextButton(onClick = { viewModel.clearTagFilters() }) {
                            Text("Clear all", color = Color(0xFFE6E6E6))
                        }
                        androidx.compose.material3.TextButton(onClick = { viewModel.newSearch() }) {
                            Text("New search", color = Color(0xFF9BC4F0))
                        }
                    }
                }
                val shortcuts = home.chips.filterNot { it.tag in home.selectedTags }
                if (shortcuts.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        shortcuts.forEach { chip ->
                            val c = TagPalette[chip.color % TagPalette.size]
                            FilterChip(
                                selected = false,
                                onClick = { viewModel.addChip(chip.tag) },
                                label = { Text("#" + chip.tag) },
                                trailingIcon = {
                                    Icon(
                                        Icons.Filled.Close, contentDescription = "Remove saved #" + chip.tag,
                                        modifier = Modifier.size(16.dp).clickable { viewModel.removeChip(chip.tag) },
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(labelColor = c, iconColor = c),
                                border = FilterChipDefaults.filterChipBorder(enabled = true, selected = false, borderColor = c),
                            )
                        }
                    }
                }
                if (picker) TagPicker(viewModel, home.query, home.rawHits, home.chips.size + home.selectedTags.size) { tag -> viewModel.addChip(tag); picker = false }
                if (home.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
                val hasSearch = SearchFilter.shouldSearch(home.query) || (home.selectedTags.isNotEmpty() && home.query.isBlank())
                when {
                    !hasSearch ->
                        Text("Type ${SearchFilter.MIN_QUERY}+ characters", color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall)
                    home.message.isNotEmpty() ->
                        Text(home.message, color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall)
                    home.selectedTags.isNotEmpty() ->
                        Text(
                            if (home.query.isBlank()) "${home.hits.size} notes with " + home.selectedTags.joinToString(" and ") { "#" + it }
                            else "Results with " + home.selectedTags.joinToString(" and ") { "#" + it },
                            color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall,
                        )
                }
                if (hasSearch) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(home.hits) { hit ->
                            Column(
                                Modifier.fillMaxWidth().background(Color(0xFF242424), RoundedCornerShape(8.dp))
                                    .clickable { recordSearch(home.query); close(); onOpen(hit.path) }.padding(10.dp),
                            ) {
                                Text(hit.path, color = Color(0xFFE6E6E6), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (hit.heading.isNotEmpty()) Text(hit.heading, color = Color(0xFF8A8A8A), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                val resultTag: (String) -> Unit = { tag -> viewModel.addChip(tag) }
                                Text(
                                    remember(hit.snippet, viewModel) {
                                        com.vaulthome.app.markdown.taggedText(hit.snippet, resultTag, Color(0xFF9BC4F0))
                                    },
                                    color = Color(0xFFC8C8C8), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                SearchResultTags(viewModel, hit.path)
                            }
                        }
                    }
                }
            }
        }
        if (showHistory && !open) {
            val top = if (fieldAtBottom) 0 else with(LocalDensity.current) { barBottom + 16.dp.roundToPx() + 4.dp.roundToPx() }
            val historyMod = if (fieldAtBottom) Modifier.fillMaxSize() else Modifier.fillMaxSize().offset { IntOffset(0, top) }
            Box(
                historyMod.background(Color(0x99000000))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { showHistory = false },
            )
            HistorySessionsPanel(
                items = historyItems,
                askMode = askMode,
                askEnabled = askSettings.askEnabled,
                chatIcon = ChatBubbleIcon,
                onReplay = replay,
                onNewSession = {
                    showHistory = false
                    if (!askMode) askVm.modeChanged()
                    askStore.update { it.copy(askMode = true) }
                    askVm.newChat()
                    focusManager.clearFocus(force = true)
                },
                onDeleteSession = askVm::deleteSession,
                onClearAll = { historyStore.clear(); askVm.clearSessions() },
                modifier = if (fieldAtBottom) Modifier.align(Alignment.BottomStart).padding(bottom = 72.dp) else Modifier.offset { IntOffset(0, top) },
            )
        }
    }
}

/** Chat-bubble icon for Ask sessions in history (inlined; no material-icons-extended). */
private val ChatBubbleIcon: ImageVector = ImageVector.Builder(
    name = "ChatBubble", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(20f, 2f); horizontalLineTo(4f)
        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
        verticalLineToRelative(18f); lineToRelative(4f, -4f); horizontalLineToRelative(14f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(4f)
        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
    }
}.build()

/** Material History icon, inlined so we don't pull in material-icons-extended. */
private val HistoryIcon: ImageVector = ImageVector.Builder(
    name = "History", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(13f, 3f)
        curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f)
        horizontalLineTo(1f)
        lineToRelative(3.89f, 3.89f)
        lineToRelative(0.07f, 0.14f)
        lineTo(9f, 12f)
        horizontalLineTo(6f)
        curveToRelative(0f, -3.87f, 3.13f, -7f, 7f, -7f)
        reflectiveCurveToRelative(7f, 3.13f, 7f, 7f)
        reflectiveCurveToRelative(-3.13f, 7f, -7f, 7f)
        curveToRelative(-1.93f, 0f, -3.68f, -0.79f, -4.94f, -2.06f)
        lineToRelative(-1.42f, 1.42f)
        curveTo(8.27f, 19.99f, 10.51f, 21f, 13f, 21f)
        curveToRelative(4.97f, 0f, 9f, -4.03f, 9f, -9f)
        reflectiveCurveToRelative(-4.03f, -9f, -9f, -9f)
        close()
        moveTo(12f, 8f)
        verticalLineToRelative(5f)
        lineToRelative(4.28f, 2.54f)
        lineToRelative(0.72f, -1.21f)
        lineToRelative(-3.5f, -2.08f)
        verticalLineTo(8f)
        horizontalLineTo(12f)
        close()
    }
}.build()

@Composable
private fun TagPicker(viewModel: VaultHomeViewModel, query: String, hits: Any, chipCount: Int, onPick: (String) -> Unit) {
    var filter by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<com.vaulthome.app.search.TagSuggestion>>(emptyList()) }
    LaunchedEffect(filter, query, hits, chipCount) { items = viewModel.tagSuggestions(filter) }
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF232323), RoundedCornerShape(8.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedTextField(
            value = filter, onValueChange = { filter = it }, singleLine = true,
            placeholder = { Text("Filter tags") }, modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall,
        )
        if (items.isEmpty()) {
            Text("No tags in the index yet. Run Index.", color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(Modifier.heightIn(max = 180.dp)) {
            items(items) { s ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(s.tag) }.padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("#${s.tag}", color = Color(0xFFE6E6E6), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(
                        if (s.relevant) "%.2f".format(s.score) else "${s.score.toInt()}",
                        color = if (s.relevant) Color(0xFF9BC4F0) else Color(0xFF6E6E6E),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

private val SwitchInk = Color(0xFFE6E6E6)
private val SwitchMuted = Color(0xFF8A8A8A)
private val RemoteInk = Color(0xFF9BC4F0)
private val LocalInk = Color(0xFF5CC489)
private val AgentInk = Color(0xFFF2A93B)

/**
 * The top bar row: the Ask switch (with its provider/agent badge) takes only the width the action icons leave, so a
 * long badge such as "Agent · towerx-coding-agent · Busy" ellipsizes instead of pushing Graph / Devices / Settings
 * off screen. [askSwitch] gets the weight modifier to apply.
 */
@Composable
internal fun TopBarRow(
    askSwitch: (@Composable (Modifier) -> Unit)?,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        askSwitch?.invoke(Modifier.weight(1f, fill = false))
        actions()
    }
}

/** The "Remote · host" / "Local" badge: a tap always opens the Ask providers page ([AskBadge.onTap]). */
@Composable
internal fun AskProvidersBadge(label: String, ink: Color, modifier: Modifier = Modifier) {
    Text(
        label, color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(RoundedCornerShape(8.dp))
            .semantics { contentDescription = "Ask providers" }
            .clickable { AskBadge.onTap() }
            .background(Color(0xFF1A1A1A)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * Compact "Search ◯ Ask" switch for the top bar (left of Settings). In Ask mode a small badge before it says where
 * the question goes (remote Nitro / local phone).
 */
@Composable
private fun CompactAskSwitch(askMode: Boolean, target: AskTarget, modifier: Modifier = Modifier, onMode: (Boolean) -> Unit) {
    var badge: Pair<String, Color>? = null
    if (askMode) {
        // Who would answer right now: first of the routing (pin, auto-pick rule, then any ready provider).
        val graph = (LocalContext.current.applicationContext as com.vaulthome.app.VaultHomeApp).graph
        val settingsNow by graph.askSettings.state.collectAsStateWithLifecycle()
        val providers by com.vaulthome.app.ask.ProviderMonitor.state.collectAsStateWithLifecycle()
        val healthNow by com.vaulthome.app.ask.ProviderHealth.state.collectAsStateWithLifecycle()
        val current = remember(settingsNow, providers, healthNow) { graph.askOrchestrator.routing().order.firstOrNull() }
        val host = current?.hostLabel ?: "none available"
        val agentId = settingsNow.agentWorkerId
        if (agentId != null) {
            val llama by com.vaulthome.app.ask.LlamaSwitchMonitor.state.collectAsStateWithLifecycle()
            val worker = remember(llama, providers, agentId) {
                com.vaulthome.app.ask.AgentChatMonitor.workers(llama.workers.values, providers.evidence.values.map { it.rawJson })
                    .firstOrNull { it.workerId == agentId }
            }
            badge = AskBadge.agentLabel(agentId, worker) to AgentInk
        } else {
            badge = AskBadge.label(target, host) to if (target == AskTarget.Remote) RemoteInk else LocalInk
        }
    }
    CompactAskSwitchContent(askMode = askMode, badge = badge, modifier = modifier, onMode = onMode)
}

/** Layout of [CompactAskSwitch]: the badge shrinks (ellipsis) first; "Search ◯ Ask" keeps its size. */
@Composable
internal fun CompactAskSwitchContent(askMode: Boolean, badge: Pair<String, Color>?, modifier: Modifier = Modifier, onMode: (Boolean) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (badge != null) {
            AskProvidersBadge(badge.first, badge.second, Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            "Search", color = if (askMode) SwitchMuted else SwitchInk, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clickable { onMode(false) }.padding(horizontal = 3.dp, vertical = 4.dp),
        )
        // M3 Switch is 52×32 with a 48dp touch target; scale it down inside a fixed 36×22 slot.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Box(Modifier.size(width = 36.dp, height = 22.dp), contentAlignment = Alignment.Center) {
                Switch(
                    checked = askMode, onCheckedChange = onMode,
                    modifier = Modifier.scale(0.65f).semantics { contentDescription = "Ask mode" },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF101010), checkedTrackColor = Color(0xFFB0B0B0),
                        uncheckedThumbColor = Color(0xFF8A8A8A), uncheckedTrackColor = Color(0xFF242424), uncheckedBorderColor = Color(0xFF8A8A8A),
                    ),
                )
            }
        }
        Text(
            "Ask", color = if (askMode) SwitchInk else SwitchMuted, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clickable { onMode(true) }.padding(horizontal = 3.dp, vertical = 4.dp),
        )
        Spacer(Modifier.width(4.dp))
    }
}

/**
 * The Ask conversation: each turn keeps the current Ask styling (Remote/Local badge, source label,
 * RenderedNote body with sources, X4 send). The list grows upward; the prompt sits below.
 */
@Composable
internal fun AskConversation(
    turns: List<AskTurn>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Coding-agent turn in flight: shown as a last bubble with its live tool steps. */
    pending: com.vaulthome.app.ask.AgentJob? = null,
) {
    val done = turns.filter { it.outcome != null }
    val listState = rememberLazyListState()
    val count = done.size + (if (pending != null) 1 else 0)
    LaunchedEffect(count, pending?.steps?.size) {
        val last = count - 1
        if (last >= 0) listState.animateScrollToItem(last)
    }
    if (done.isEmpty() && pending == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("Ask a question about the vault.", color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp),
    ) {
        items(done, key = { "${it.question}:${it.outcome!!.hashCode()}" }) { turn ->
            AskAnswerCard(question = turn.question, outcome = turn.outcome!!, onOpen = onOpen)
        }
        if (pending != null) item(key = "pending:" + pending.id) { AgentPendingCard(pending) }
    }
}

/** One Ask turn in the thread; same markdown panel as before, height wrapping the answer. */
@Composable
internal fun AskAnswerCard(question: String, outcome: AskOutcome, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val markdown = remember(question, outcome) { AskMarkdown.format(question, outcome) }
    val remote = outcome is AskOutcome.Nitro
    val agent = outcome is AskOutcome.Agent
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (agent) "Agent" else if (remote) "Remote" else "Local",
                color = if (agent) AgentInk else if (remote) RemoteInk else LocalInk, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.background(Color(0xFF1A1A1A), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                AskMarkdown.sourceLabel(outcome), color = SwitchInk, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            // Sends exactly the markdown rendered below (header line, answer body, sources).
            X4SendButton(onSend = { it.sendAnswer(markdown) }, modifier = Modifier.size(32.dp))
        }
        Box(
            Modifier.fillMaxWidth().background(Color(0xFF101010)).padding(12.dp),
        ) {
            RenderedNote(
                markdown = markdown,
                onLink = { uri -> VaultLinkOpener.onLink(context, scope, uri, onOpenNote = onOpen) },
                onWikiLink = { target -> VaultLinkOpener.onWikiLink(context, scope, target, onOpenNote = onOpen) },
            )
        }
    }
}

/** The agent turn in flight: same panel as an answer, body = question + live steps (file, query or skill per tool call, interim text). */
@Composable
internal fun AgentPendingCard(job: com.vaulthome.app.ask.AgentJob) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(job.id) { while (true) { kotlinx.coroutines.delay(1_000); now = System.currentTimeMillis() } }
    val markdown = AskMarkdown.agentPending(job, now)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "Agent turn in progress" }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Agent", color = AgentInk, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.background(Color(0xFF1A1A1A), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                AskMarkdown.agentPhaseText(job), color = SwitchInk, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        Box(Modifier.fillMaxWidth().background(Color(0xFF101010)).padding(12.dp)) {
            RenderedNote(
                markdown = markdown,
                onLink = { uri -> VaultLinkOpener.onLink(context, scope, uri, onOpenNote = {}) },
                onWikiLink = { _ -> },
            )
        }
    }
}

/** Material OpenInFull icon, inlined so we do not pull in material-icons-extended. */
private val ExpandIcon: ImageVector = ImageVector.Builder(
    name = "ExpandPrompt", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(21f, 11f); verticalLineTo(3f); horizontalLineToRelative(-8f); lineToRelative(3.29f, 3.29f)
        lineToRelative(-10f, 10f); lineTo(3f, 13f); verticalLineToRelative(8f); horizontalLineToRelative(8f)
        lineToRelative(-3.29f, -3.29f); lineToRelative(10f, -10f); close()
    }
}.build()

/** Material CloseFullscreen icon, inlined so we do not pull in material-icons-extended. */
private val CollapseIcon: ImageVector = ImageVector.Builder(
    name = "CollapsePrompt", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(22f, 3.41f); lineToRelative(-5.29f, 5.29f); lineTo(20f, 12f); horizontalLineToRelative(-8f)
        verticalLineTo(4f); lineToRelative(3.29f, 3.29f); lineTo(20.59f, 2f); lineTo(22f, 3.41f); close()
        moveTo(3.41f, 22f); lineToRelative(5.29f, -5.29f); lineTo(12f, 20f); verticalLineToRelative(-8f)
        horizontalLineTo(4f); lineToRelative(3.29f, 3.29f); lineTo(2f, 20.59f); lineTo(3.41f, 22f); close()
    }
}.build()

/** Material Send icon, inlined so we do not pull in material-icons-extended. */
private val SendPromptIcon: ImageVector = ImageVector.Builder(
    name = "SendPrompt", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(2.01f, 21f); lineTo(23f, 12f); lineTo(2.01f, 3f); lineTo(2f, 10f)
        lineToRelative(15f, 2f); lineToRelative(-15f, 2f); close()
    }
}.build()

@Composable
private fun SearchResultTags(viewModel: VaultHomeViewModel, path: String) {
    val tags by androidx.compose.runtime.produceState<List<String>>(emptyList(), path) {
        value = viewModel.resultTags(path)
    }
    NoteTagRow(tags, onTag = { viewModel.addChip(it) })
}

/** A compact horizontal row of clickable note tags. */
@Composable
internal fun NoteTagRow(tags: List<String>, onTag: (String) -> Unit, enabled: Boolean = true) {
    if (tags.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tags.forEach { tag ->
            Text(
                "#$tag",
                color = Color(0xFF9BC4F0),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.background(Color(0xFF1A1A1A), RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Filter search by #$tag") { onTag(tag) }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}
