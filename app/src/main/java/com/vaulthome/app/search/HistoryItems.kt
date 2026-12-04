package com.vaulthome.app.search

import com.vaulthome.app.ask.AskSession

/** One row in the shared history: a single search query, or a whole Ask session. */
sealed interface HistoryItem {
    val atMs: Long
    val key: String

    data class Search(val entry: HistoryEntry) : HistoryItem {
        override val atMs get() = entry.atMs
        override val key get() = "s:${entry.atMs}:${entry.text}"
    }

    data class Session(val session: AskSession, val active: Boolean) : HistoryItem {
        override val atMs get() = session.updatedAt
        override val key get() = "a:${session.id}"
    }
}

object HistoryItems {
    /** Searches stay one row per query; old per-ask entries are replaced by sessions. Newest first. */
    fun merge(entries: List<HistoryEntry>, sessions: List<AskSession>, activeId: String? = null): List<HistoryItem> =
        (entries.filter { it.mode == QueryMode.Search }.map { HistoryItem.Search(it) } +
            sessions.map { HistoryItem.Session(it, it.id == activeId) })
            .sortedByDescending { it.atMs }

    fun sessionSubtitle(s: AskSession, now: Long): String {
        val turns = "${s.turnCount} turn${if (s.turnCount == 1) "" else "s"}"
        return "$turns · ${ago(now - s.updatedAt)}"
    }

    fun ago(ms: Long): String {
        val m = ms / 60_000
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 24 * 60 -> "${m / 60} h ago"
            else -> "${m / (24 * 60)} d ago"
        }
    }
}
