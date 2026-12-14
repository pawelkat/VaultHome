package com.vaulthome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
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
 * Device caps source line with a "Raw caps" icon action (Material Data Object). The source text takes the
 * remaining width and ellipsizes; the icon keeps its size.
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
        IconButton(onClick = onShowCaps, modifier = Modifier.size(36.dp)) {
            Icon(RawCapsIcon, contentDescription = "Raw caps", tint = Ink, modifier = Modifier.size(20.dp))
        }
    }
}

/** Material Data Object icon, inlined so we don't pull in material-icons-extended. Used for the "Raw caps" action. */
internal val RawCapsIcon: ImageVector = ImageVector.Builder(
    name = "DataObject", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(4f, 7f)
        verticalLineToRelative(2f)
        curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(1f)
        horizontalLineTo(5f)
        curveToRelative(-0.55f, 0f, -1f, 0.45f, -1f, 1f)
        verticalLineToRelative(3f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(-2f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(2f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(-3f)
        curveToRelative(0f, -0.55f, -0.45f, -1f, -1f, -1f)
        horizontalLineTo(8f)
        verticalLineToRelative(-1f)
        horizontalLineToRelative(2f)
        curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f)
        verticalLineTo(7f)
        horizontalLineTo(4f)
        close()
        moveTo(20f, 7f)
        horizontalLineToRelative(-6f)
        verticalLineToRelative(2f)
        curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(1f)
        horizontalLineToRelative(-2f)
        curveToRelative(-0.55f, 0f, -1f, 0.45f, -1f, 1f)
        verticalLineToRelative(3f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(-2f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(2f)
        horizontalLineToRelative(2f)
        verticalLineToRelative(-3f)
        curveToRelative(0f, -0.55f, -0.45f, -1f, -1f, -1f)
        horizontalLineToRelative(-2f)
        verticalLineToRelative(-1f)
        horizontalLineToRelative(2f)
        curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f)
        verticalLineTo(7f)
        close()
    }
}.build()
