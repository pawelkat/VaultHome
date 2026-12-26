package com.vaulthome.app.notes

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Quick filter tabs in the Vault Notes Browser. */
enum class NotesTab(val label: String, val folderPrefix: String?) {
    Threads("Threads", "Agents/Threads"),
    Requests("Requests", "Agents/Requests"),
    Results("Results", "Agents/Results"),
    All("All", null),
}

/** One Markdown note shown in the Notes Browser. */
data class NoteEntry(
    val path: String,
    val mtimeMs: Long,
    val sizeBytes: Long,
) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/', "")

    /**
     * Timestamp used for newest-first ordering and age-based cleanup.
     * Uses filesystem [mtimeMs] when available (> 0); otherwise falls back to a leading
     * `YYYY-MM-DD` or `YYYYMMDD-HHMMSS` date embedded in the filename.
     */
    val effectiveTimestampMs: Long
        get() = if (mtimeMs > 0L) mtimeMs else NotesBrowserLogic.parseDateFromPath(path) ?: 0L
}

/** Pure filtering, sorting, age-selection and formatting logic for the Notes Browser. */
object NotesBrowserLogic {
    const val DAY_MS = 86_400_000L
    val DEFAULT_CUTOFF_DAYS = listOf(7, 14, 30)

    private val ISO_DATE_TIME = Regex("""(\d{4})-(\d{2})-(\d{2})[T_ -](\d{2})[:_-]?(\d{2})(?:[:_-]?(\d{2}))?""")
    private val COMPACT_DATE_TIME = Regex("""(\d{4})(\d{2})(\d{2})[-_T](\d{2})(\d{2})(\d{2})""")
    private val ISO_DATE = Regex("""(\d{4})-(\d{2})-(\d{2})""")

    fun matchesTab(path: String, tab: NotesTab): Boolean {
        val prefix = tab.folderPrefix ?: return true
        val norm = path.trimStart('/')
        return norm.startsWith("$prefix/", ignoreCase = true)
    }

    /**
     * Filter [notes] by [tab] and multi-term case-insensitive [query], then sort newest-first
     * (by [NoteEntry.effectiveTimestampMs] descending, breaking ties by [NoteEntry.path] descending).
     */
    fun filterAndSort(notes: List<NoteEntry>, tab: NotesTab, query: String): List<NoteEntry> {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        return notes.asSequence()
            .filter { matchesTab(it.path, tab) }
            .filter { entry ->
                if (terms.isEmpty()) true
                else {
                    val hay = entry.path.lowercase(Locale.ROOT)
                    terms.all { it in hay }
                }
            }
            .sortedWith(
                compareByDescending<NoteEntry> { it.effectiveTimestampMs }
                    .thenByDescending { it.path.lowercase(Locale.ROOT) },
            )
            .toList()
    }

    /**
     * Return notes from [notes] whose effective timestamp is at least [days] days older than [nowMs].
     * Notes with unknown timestamp (`effectiveTimestampMs <= 0`) are never selected automatically.
     */
    fun olderThan(notes: List<NoteEntry>, days: Int, nowMs: Long): List<NoteEntry> {
        if (days <= 0) return emptyList()
        val cutoff = nowMs - days.toLong() * DAY_MS
        return notes.filter { it.effectiveTimestampMs in 1L..cutoff }
            .sortedBy { it.effectiveTimestampMs }
    }

    /** Parse a date/timestamp embedded in a vault path (e.g. `2026-12-20-foo.md` or `20261220-143000-req.md`). */
    fun parseDateFromPath(path: String): Long? {
        val name = path.substringAfterLast('/')
        COMPACT_DATE_TIME.find(name)?.let { m ->
            val s = "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}:${m.groupValues[6]}"
            return parseUtc(s, "yyyy-MM-dd HH:mm:ss")
        }
        ISO_DATE_TIME.find(name)?.let { m ->
            val sec = m.groupValues[6].ifEmpty { "00" }
            val s = "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}:$sec"
            return parseUtc(s, "yyyy-MM-dd HH:mm:ss")
        }
        ISO_DATE.find(name)?.let { m ->
            val s = "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
            return parseUtc(s, "yyyy-MM-dd")
        }
        return null
    }

    private fun parseUtc(text: String, pattern: String): Long? = runCatching {
        SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }.parse(text)?.time
    }.getOrNull()

    fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> "0 B"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun formatTimestamp(tsMs: Long, nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        if (tsMs <= 0L) return "unknown date"
        val delta = nowMs - tsMs
        return when {
            delta in 0L until 60_000L -> "just now"
            delta in 60_000L until 3_600_000L -> "${delta / 60_000L}m ago"
            delta in 3_600_000L until DAY_MS -> "${delta / 3_600_000L}h ago"
            delta in DAY_MS until 7 * DAY_MS -> "${delta / DAY_MS}d ago"
            else -> SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { this.timeZone = timeZone }.format(Date(tsMs))
        }
    }

    /** Compact preview of paths for delete confirmation dialogs. */
    fun previewPaths(paths: List<String>, maxShown: Int = 8): List<String> {
        if (paths.size <= maxShown) return paths
        return paths.take(maxShown) + "…and ${paths.size - maxShown} more"
    }

    fun deleteSummary(deletedCount: Int, failedCount: Int, syncedViaEvents: Boolean): String {
        val noun = if (deletedCount == 1) "note" else "notes"
        val syncNote = if (syncedViaEvents) "synced via vault-events" else "local only (event sync off)"
        return when {
            deletedCount > 0 && failedCount == 0 -> "Deleted $deletedCount $noun ($syncNote)"
            deletedCount > 0 && failedCount > 0 -> "Deleted $deletedCount $noun ($syncNote); $failedCount failed"
            failedCount > 0 -> "Failed to delete $failedCount ${if (failedCount == 1) "note" else "notes"}"
            else -> "Nothing deleted"
        }
    }
}

/** Opens the Vault Notes Browser from the top-bar icon (same pattern as GraphNav / DevicesNav). */
object NotesNav {
    private val mutable = MutableStateFlow(false)
    val open: StateFlow<Boolean> = mutable

    fun show() { mutable.value = true }
    fun hide() { mutable.value = false }
}
