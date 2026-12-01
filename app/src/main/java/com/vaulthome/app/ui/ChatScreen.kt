package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vaulthome.app.chat.ChatUiState
import com.vaulthome.app.chat.ChatViewModel
import com.vaulthome.app.chat.Message
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Opens the Chat screen from the top-bar icon (same pattern as Devices / Ask providers). */
object ChatNav {
    private val mutable = MutableStateFlow(false)
    val open: StateFlow<Boolean> = mutable
    fun show() { mutable.value = true }
    fun hide() { mutable.value = false }
}

@Composable
fun ChatAction() {
    IconButton(onClick = { ChatNav.show() }, modifier = Modifier.size(32.dp)) {
        Icon(ChatIcon, contentDescription = "Chat", tint = Color(0xFFB0B0B0), modifier = Modifier.size(20.dp))
    }
}

/** Material Chat icon, inlined so we don't pull in material-icons-extended. */
private val ChatIcon: ImageVector = ImageVector.Builder(
    name = "Chat", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(20f, 2f)
        horizontalLineTo(4f)
        curveTo(2.9f, 2f, 2f, 2.9f, 2f, 4f)
        verticalLineToRelative(18f)
        lineToRelative(4f, -4f)
        horizontalLineToRelative(14f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
        verticalLineTo(4f)
        curveTo(22f, 2.9f, 21.1f, 2f, 20f, 2f)
        close()
        moveTo(20f, 16f)
        horizontalLineTo(5.17f)
        lineTo(4f, 17.17f)
        verticalLineTo(4f)
        horizontalLineToRelative(16f)
        verticalLineTo(16f)
        close()
    }
}.build()

/**
 * Rudimentary multi-turn chat against the same OpenAI-compatible `/v1/chat/completions` endpoint Ask uses.
 * History stays in the [ChatViewModel] for the process lifetime; New chat clears it.
 */
@Composable
fun ChatScreen(
    onBack: () -> Unit,
    onOpenNote: (String) -> Unit = {},
    viewModel: ChatViewModel = viewModel(),
) {
    BackHandler(onBack = onBack)
    val state by viewModel.state.collectAsStateWithLifecycle()
    ChatScreenContent(
        state = state,
        onBack = onBack,
        onOpenNote = onOpenNote,
        onDraftChange = viewModel::onDraftChange,
        onSend = viewModel::send,
        onRetry = viewModel::retry,
        onNewChat = viewModel::newChat,
    )
}

@Composable
internal fun ChatScreenContent(
    state: ChatUiState,
    onBack: () -> Unit,
    onOpenNote: (String) -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onRetry: () -> Unit,
    onNewChat: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val send = { if (!state.busy && state.draft.isNotBlank()) { onSend(); focus.clearFocus(force = true) } }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BackArrow(onBack)
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("Chat", style = MaterialTheme.typography.titleLarge, color = Ink)
                val sub = listOfNotNull(state.host, state.model).joinToString(" · ")
                if (sub.isNotEmpty()) {
                    Text(sub, color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = onNewChat, enabled = state.messages.isNotEmpty() || state.draft.isNotEmpty()) {
                Icon(Icons.Filled.Add, contentDescription = "New chat", tint = Color(0xFFB0B0B0))
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        val listState = rememberLazyListState()
        LaunchedEffect(state.messages.size, state.busy, state.error) {
            val last = state.messages.lastIndex
            if (last >= 0) listState.animateScrollToItem(last)
        }
        if (state.messages.isEmpty() && !state.busy) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Start a conversation.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    ChatBubble(msg, onOpenNote = onOpenNote)
                }
                if (state.error != null) {
                    item("error") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                state.error, color = Color(0xFFE08A8A),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.canRetry && !state.busy) {
                                TextButton(onClick = onRetry) { Text("Retry", color = Color(0xFFE6E6E6)) }
                            }
                        }
                    }
                }
            }
        }
        OutlinedTextField(
            value = state.draft,
            onValueChange = onDraftChange,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            enabled = !state.busy,
            placeholder = { Text("Message") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            trailingIcon = {
                TextButton(onClick = send, enabled = !state.busy && state.draft.isNotBlank()) {
                    Text("Send", color = if (!state.busy && state.draft.isNotBlank()) Color(0xFFE6E6E6) else Muted)
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color(0xFFB0B0B0), unfocusedBorderColor = Color(0xFF8A8A8A),
                focusedTextColor = Color(0xFFE6E6E6), unfocusedTextColor = Color(0xFFE6E6E6),
                disabledTextColor = Color(0xFF8A8A8A), cursorColor = Color(0xFFE6E6E6),
                focusedPlaceholderColor = Color(0xFF8A8A8A), unfocusedPlaceholderColor = Color(0xFF8A8A8A),
            ),
        )
    }
}

@Composable
private fun ChatBubble(msg: Message, onOpenNote: (String) -> Unit) {
    val user = msg.isUser
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (user) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier.widthIn(max = 320.dp)
                .background(if (user) Color(0xFF1A1A1A) else Color(0xFF101010), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (user) {
                Text(msg.content, color = Ink, style = MaterialTheme.typography.bodyMedium)
            } else {
                AssistantMarkdown(msg.content, onOpenNote)
            }
        }
    }
}

@Composable
private fun AssistantMarkdown(markdown: String, onOpenNote: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    RenderedNote(
        markdown = markdown,
        onLink = { uri -> VaultLinkOpener.onLink(context, scope, uri, onOpenNote = onOpenNote) },
        onWikiLink = { target -> VaultLinkOpener.onWikiLink(context, scope, target, onOpenNote = onOpenNote) },
    )
}
