package com.vaulthome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.vaulthome.app.caps.CapsNumbers
import com.vaulthome.app.caps.CapsTime
import com.vaulthome.app.caps.DeviceSyncSummary
import com.vaulthome.app.devices.DeviceCardDetails
import com.vaulthome.app.devices.StatusTone

private val SyncGreen = Color(0xFF5CC489)
private val SyncWarn = Color(0xFFE0A050)

/** Sync status and software list of one device on its Devices page card, captions from the ontology. */
@Composable
fun DeviceSyncBlock(
    summary: DeviceSyncSummary,
    hub: DeviceSyncSummary?,
    nowMs: Long,
    showStatus: Boolean = true,
    showSoftware: Boolean = true,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (showStatus) {
            StatusLines(summary, nowMs)
            if (hub != null && hub.status.isNotEmpty()) StatusLines(hub, nowMs)
        }
        val software = (summary.software + (hub?.software ?: emptyList())).distinctBy { it.name to it.version }
        if (showSoftware && software.isNotEmpty()) {
            summary.softwareTitle?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium) }
            software.forEach { row ->
                val parts = buildList {
                    add(row.name)
                    row.version?.let { add(it) }
                    row.running?.let { add(if (it) "● " + row.runningLabel else "○ " + row.runningLabel + ": no") }
                    row.startedAtMs?.let { add(row.startedLabel + " " + CapsTime.relative(it, nowMs)) }
                }
                Text(
                    parts.joinToString(" · "),
                    // Running services green (DeviceCardDetails.softwareTone), stopped or unknown as before.
                    color = if (row.running == true) StatusGreen else if (row.running == false) Muted else Ink,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun StatusLines(s: DeviceSyncSummary, nowMs: Long) {
    if (s.status.isEmpty() && s.progress == null) return
    s.statusTitle?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium) }
    s.status.forEach { line ->
        val value = line.timeMs?.let { CapsTime.relative(it, nowMs) } ?: line.value
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(line.label, color = Muted, style = MaterialTheme.typography.bodySmall)
            Text(
                value,
                color = when (DeviceCardDetails.syncLineTone(line)) {
                    StatusTone.Bad -> StatusRed
                    StatusTone.Good -> StatusGreen
                    StatusTone.Neutral -> if (line.warn) SyncWarn else Ink
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (line.key == "catchUpState" && s.progress != null) {
            val p = s.progress
            LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
            Text(
                CapsNumbers.plain(p.done) + " / " + CapsNumbers.plain(p.total) + " (" + (p.fraction * 100).toInt() + "%)",
                color = SyncGreen, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
