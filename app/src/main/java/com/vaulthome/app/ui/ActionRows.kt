package com.vaulthome.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Button labels in a tight row. Keeps the whole word on one line; the row wraps to the next line
 * instead of squeezing a trailing button so each character stacks vertically.
 */
@Composable
fun SingleLineButtonText(text: String) {
    Text(text, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionButtonRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/**
 * Device / provider caps source line with an explicit "raw caps" action. The source text takes the
 * remaining width and ellipsizes; the action stays on one line and is never squeezed.
 */
@Composable
internal fun DeviceCapsActionRow(
    capsLine: String,
    onShowCaps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            capsLine,
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            "raw caps",
            color = Ink,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = Modifier.clickable(onClick = onShowCaps),
        )
    }
}
