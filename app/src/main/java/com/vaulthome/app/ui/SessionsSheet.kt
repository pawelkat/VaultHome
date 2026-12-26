package com.vaulthome.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaulthome.app.ask.AgentSessionStatus
import com.vaulthome.app.ask.AskSession
import com.vaulthome.app.search.HistoryItem
import com.vaulthome.app.search.HistoryItems

enum class HistoryFilter { Sessions, All, Searches }

object HistoryFilterLogic {
    fun filter(items: List<HistoryItem>, mode: HistoryFilter): List<HistoryItem> = when (mode) {
        HistoryFilter.Sessions -> items.filterIsInstance<HistoryItem.Session>()
        HistoryFilter.Searches -> items.filterIsInstance<HistoryItem.Search>()
        HistoryFilter.All -> items
    }

    fun defaultFilter(askMode: Boolean, askEnabled: Boolean): HistoryFilter = when {
        !askEnabled -> HistoryFilter.Searches
        askMode -> HistoryFilter.Sessions
        else -> HistoryFilter.All
    }
}

private fun statusColor(status: AgentSessionStatus): Color = when (status) {
    AgentSessionStatus.Active -> Color(0xFF5CC489)
    AgentSessionStatus.Paused -> Color(0xFF9BC4F0)
    AgentSessionStatus.Completed -> Color(0xFF8A8A8A)
    AgentSessionStatus.Failed -> Color(0xFFE5677A)
}

@Composable
internal fun HistorySessionsPanel(
    items: List<HistoryItem>,
    askMode: Boolean,
    askEnabled: Boolean,
    chatIcon: ImageVector,
    onReplay: (HistoryItem) -> Unit,
    onNewSession: () -> Unit,
    onDeleteSession: (String) -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by remember(askMode, askEnabled) {
        mutableStateOf(HistoryFilterLogic.defaultFilter(askMode, askEnabled))
    }
    val sessionCount = remember(items) { items.count { it is HistoryItem.Session } }
    val searchCount = remember(items) { items.count { it is HistoryItem.Search } }
    val visible = remember(items, filter) { HistoryFilterLogic.filter(items, filter) }

    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .background(Color(0xFF1A1A1A), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (filter == HistoryFilter.Sessions) "Sessions" else "History",
                color = Color(0xFFE6E6E6),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (askEnabled) {
                TextButton(onClick = onNewSession) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = Color(0xFF9BC4F0), modifier = Modifier.size(16.dp))
                    Text("New", color = Color(0xFF9BC4F0), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (items.isNotEmpty()) {
                TextButton(onClick = onClearAll) {
                    Text("Clear", color = Color(0xFF8A8A8A))
                }
            }
        }
        if (askEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val chipColors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFF2B3A4D),
                    selectedLabelColor = Color(0xFFE6E6E6),
                    labelColor = Color(0xFF9A9A9A),
                )
                FilterChip(
                    selected = filter == HistoryFilter.Sessions,
                    onClick = { filter = HistoryFilter.Sessions },
                    label = { Text("Sessions ($sessionCount)", style = MaterialTheme.typography.labelSmall) },
                    colors = chipColors,
                )
                FilterChip(
                    selected = filter == HistoryFilter.All,
                    onClick = { filter = HistoryFilter.All },
                    label = { Text("All", style = MaterialTheme.typography.labelSmall) },
                    colors = chipColors,
                )
                FilterChip(
                    selected = filter == HistoryFilter.Searches,
                    onClick = { filter = HistoryFilter.Searches },
                    label = { Text("Searches ($searchCount)", style = MaterialTheme.typography.labelSmall) },
                    colors = chipColors,
                )
            }
        }
        if (visible.isEmpty()) {
            val emptyText = when (filter) {
                HistoryFilter.Sessions -> "No past sessions yet. Start an Ask or coding-agent conversation to save one."
                HistoryFilter.Searches -> "No search history yet."
                HistoryFilter.All -> "No search or Ask history yet."
            }
            Text(emptyText, color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall)
        } else {
            val now = System.currentTimeMillis()
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(visible, key = { it.key }) { item ->
                    when (item) {
                        is HistoryItem.Session -> SessionHistoryRow(
                            session = item.session,
                            active = item.active,
                            now = now,
                            chatIcon = chatIcon,
                            onResume = { onReplay(item) },
                            onDelete = { onDeleteSession(item.session.id) },
                        )
                        is HistoryItem.Search -> Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF242424), RoundedCornerShape(8.dp))
                                .clickable { onReplay(item) }
                                .padding(10.dp)
                                .testTag("history:" + item.key),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = "Search", tint = Color(0xFF8A8A8A), modifier = Modifier.size(20.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Search", color = Color(0xFF8A8A8A), style = MaterialTheme.typography.labelSmall)
                                Text(
                                    item.entry.text,
                                    color = Color(0xFFE6E6E6),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionHistoryRow(
    session: AskSession,
    active: Boolean,
    now: Long,
    chatIcon: ImageVector,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val st = session.displayStatus(active)
    val bg = if (active) Color(0xFF263240) else Color(0xFF242424)
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(8.dp))
            .clickable(onClick = onResume)
            .padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp)
            .testTag("history:a:" + session.id),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            chatIcon,
            contentDescription = "Session",
            tint = statusColor(st),
            modifier = Modifier.padding(top = 2.dp).size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (active) "${st.label} · current" else st.label,
                    color = statusColor(st),
                    style = MaterialTheme.typography.labelSmall,
                )
                session.modelOrWorker?.let { target ->
                    Text(
                        "· $target",
                        color = Color(0xFFB0B0B0),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                session.shortSessionRef?.let { ref ->
                    Text(
                        "ref:$ref",
                        color = Color(0xFF8FB8E8),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .background(Color(0xFF1D2938), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                session.title,
                color = Color(0xFFE6E6E6),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            session.lastSnippet?.takeIf { it != session.title }?.let { snippet ->
                Text(
                    snippet,
                    color = Color(0xFF9E9E9E),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                HistoryItems.sessionSubtitle(session, now),
                color = Color(0xFF8A8A8A),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(32.dp).testTag("delete-session:" + session.id),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Delete session",
                tint = Color(0xFF8A8A8A),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
