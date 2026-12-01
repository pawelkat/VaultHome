package com.vaulthome.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.vaulthome.app.ask.ChatModelInfo
import com.vaulthome.app.ask.LlamaSwitchMonitor
import com.vaulthome.app.ask.LlamaSwitchState
import com.vaulthome.app.ask.SwitchJob
import com.vaulthome.app.ask.SwitchTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LiveGreen = Color(0xFF5CC489)
private val Warn = Color(0xFFE0A050)

/** Text for the confirm dialog, kept pure for tests. */
object ModelSwitchText {
    fun title(target: SwitchTarget, model: ChatModelInfo): String = "Switch ${target.provider.hostLabel} to ${model.label}?"

    fun body(target: SwitchTarget, model: ChatModelInfo): String {
        val same = model.key == target.live?.key
        return buildString {
            if (same) append("${model.label} is already loaded: this restarts llama-server with it. ")
            append("llama-server on ${target.provider.hostLabel} restarts; Ask on this host is unavailable for a few minutes. ")
            append("On failure the previous model is restored.")
            model.configuredContext?.let { append("\n\nContext: $it") }
            append("\nSent as vaulthome to ${target.worker?.workerId}: switch ${model.modelId}")
        }
    }
}

/**
 * Live model, ctx, ready and the path-free llama.cpp command for one chat provider, plus its advertised
 * `availableModel` list. When a LlamaSwitch worker is hosted on the same device, tapping a model asks to confirm
 * and then sends `switch <modelId>` to that worker.
 */
@Composable
fun ModelSwitchPanel(target: SwitchTarget, s: LlamaSwitchState) {
    val p = target.provider
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf<ChatModelInfo?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val worker = target.worker?.let { s.workers[it.workerId] ?: it }
    val job = worker?.let { s.jobs[it.workerId] }
    LaunchedEffect(job?.id, job?.phase) {
        while (job?.pending == true) { now = System.currentTimeMillis(); delay(1_000) }
        now = System.currentTimeMillis()
    }
    val blocked = if (target.canSwitch) LlamaSwitchMonitor.blockedReason(target.copy(worker = worker), s, now) else null

    Column(
        Modifier.padding(start = 40.dp, top = 4.dp).fillMaxWidth()
            .background(Color(0xFF111111), RoundedCornerShape(8.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val live = target.liveLabel ?: "unknown"
        val bits = buildList {
            add("Model: $live")
            p.nCtx?.let { add("ctx $it") }
            add(if (p.ready) "ready" else "not ready")
        }
        Text(bits.joinToString(" · "), color = if (p.ready) LiveGreen else Muted, style = MaterialTheme.typography.bodySmall)
        target.command?.let { cmd ->
            SelectionContainer {
                Text(cmd, color = Ink, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (target.models.isNotEmpty()) {
            Text(
                if (worker != null) "Models (${worker.workerId}${worker.status?.let { " · $it" } ?: ""})" else "Models (no LlamaSwitch worker seen)",
                color = Muted, style = MaterialTheme.typography.bodySmall,
            )
            target.models.forEach { m ->
                val isLive = m.key == target.live?.key
                val pickable = target.canSwitch && blocked == null && m.modelId != null
                Row(
                    Modifier.fillMaxWidth().let { if (pickable) it.clickable { confirm = m } else it }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(if (isLive) "●" else "○", color = if (isLive) LiveGreen else Muted)
                    Column {
                        Text(m.label + if (isLive) " (live)" else "", color = if (pickable || isLive) Ink else Muted)
                        val sub = listOfNotNull(m.modelId, m.configuredContext?.let { "ctx $it" }, m.fileName).joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (target.canSwitch && blocked != null && job?.pending != true) {
            Text("Switching unavailable: $blocked", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        job?.let { j ->
            val color = when (j.phase) {
                SwitchJob.Phase.Done -> LiveGreen
                SwitchJob.Phase.Waiting -> Ink
                else -> Warn
            }
            Text(j.line(now, worker?.status), color = color, style = MaterialTheme.typography.bodySmall)
            if (!j.pending) {
                Text("Dismiss", color = Muted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.clickable { LlamaSwitchMonitor.dismiss(j.workerId) })
            }
        }
    }

    confirm?.let { m ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(ModelSwitchText.title(target, m)) },
            text = { Text(ModelSwitchText.body(target, m)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    val t = target.copy(worker = worker)
                    scope.launch { withContext(Dispatchers.IO) { LlamaSwitchMonitor.requestSwitch(t, m) } }
                }) { Text("Switch") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}
