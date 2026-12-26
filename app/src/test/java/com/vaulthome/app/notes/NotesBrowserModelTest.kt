package com.vaulthome.app.notes

import android.provider.DocumentsContract
import com.vaulthome.app.vault.DocEntry
import com.vaulthome.app.vault.FastTreeScan
import com.vaulthome.app.vault.VaultFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class NotesBrowserModelTest {
    private val day = NotesBrowserLogic.DAY_MS
    private val now = 1_798_300_000_000L // fixed reference epoch ms

    @Test fun filterAndSortByTabAndNewestFirst() {
        val entries = listOf(
            NoteEntry("Agents/Threads/2026-12-10-old.md", now - 16 * day, 1200),
            NoteEntry("Agents/Threads/2026-12-25-new.md", now - 1 * day, 3400),
            NoteEntry("Agents/Requests/2026-12-24-req.md", now - 2 * day, 500),
            NoteEntry("Agents/Results/2026-12-23-res.md", now - 3 * day, 800),
            NoteEntry("Daily/2026-12-26.md", now - 1000, 2100),
        )

        val threads = NotesBrowserLogic.filterAndSort(entries, NotesTab.Threads, "")
        assertEquals(listOf("Agents/Threads/2026-12-25-new.md", "Agents/Threads/2026-12-10-old.md"), threads.map { it.path })

        val requests = NotesBrowserLogic.filterAndSort(entries, NotesTab.Requests, "")
        assertEquals(listOf("Agents/Requests/2026-12-24-req.md"), requests.map { it.path })

        val results = NotesBrowserLogic.filterAndSort(entries, NotesTab.Results, "")
        assertEquals(listOf("Agents/Results/2026-12-23-res.md"), results.map { it.path })

        val all = NotesBrowserLogic.filterAndSort(entries, NotesTab.All, "")
        assertEquals(5, all.size)
        assertEquals("Daily/2026-12-26.md", all.first().path)
    }

    @Test fun multiTermSearchIsCaseInsensitive() {
        val entries = listOf(
            NoteEntry("Agents/Threads/2026-12-25-latitude-deploy.md", now - day, 100),
            NoteEntry("Agents/Threads/2026-12-25-towerx-deploy.md", now - 2 * day, 100),
            NoteEntry("Agents/Threads/2026-12-24-latitude-check.md", now - 3 * day, 100),
        )
        val filtered = NotesBrowserLogic.filterAndSort(entries, NotesTab.Threads, "LATITUDE deploy")
        assertEquals(listOf("Agents/Threads/2026-12-25-latitude-deploy.md"), filtered.map { it.path })
    }

    @Test fun fallsBackToFilenameDateWhenMtimeIsZero() {
        val older = NoteEntry("Agents/Threads/2026-12-01-alpha.md", 0L, 100)
        val newer = NoteEntry("Agents/Threads/20261220-153000-beta.md", 0L, 100)
        val unknown = NoteEntry("Agents/Threads/undated.md", 0L, 100)
        assertNotNull(NotesBrowserLogic.parseDateFromPath(older.path))
        assertNotNull(NotesBrowserLogic.parseDateFromPath(newer.path))
        assertNull(NotesBrowserLogic.parseDateFromPath(unknown.path))

        val sorted = NotesBrowserLogic.filterAndSort(listOf(older, unknown, newer), NotesTab.Threads, "")
        assertEquals(listOf(newer.path, older.path, unknown.path), sorted.map { it.path })
    }

    @Test fun olderThanSelectsOnlyNotesPastCutoffAndSkipsUnknownDates() {
        val entries = listOf(
            NoteEntry("Agents/Threads/recent.md", now - 3 * day, 100),
            NoteEntry("Agents/Threads/borderline.md", now - 14 * day, 100),
            NoteEntry("Agents/Threads/ancient.md", now - 40 * day, 100),
            NoteEntry("Agents/Threads/no-date.md", 0L, 100),
        )
        val old14 = NotesBrowserLogic.olderThan(entries, days = 14, nowMs = now)
        assertEquals(listOf("Agents/Threads/ancient.md", "Agents/Threads/borderline.md"), old14.map { it.path })

        val old30 = NotesBrowserLogic.olderThan(entries, days = 30, nowMs = now)
        assertEquals(listOf("Agents/Threads/ancient.md"), old30.map { it.path })

        assertTrue(NotesBrowserLogic.olderThan(entries, days = 0, nowMs = now).isEmpty())
    }

    @Test fun formattingAndPreviewHelpers() {
        assertEquals("0 B", NotesBrowserLogic.formatSize(0))
        assertEquals("512 B", NotesBrowserLogic.formatSize(512))
        assertEquals("2.5 KB", NotesBrowserLogic.formatSize(2560))
        assertEquals("1.5 MB", NotesBrowserLogic.formatSize(1_572_864))

        assertEquals("just now", NotesBrowserLogic.formatTimestamp(now - 5_000L, now, TimeZone.getTimeZone("UTC")))
        assertEquals("15m ago", NotesBrowserLogic.formatTimestamp(now - 15 * 60_000L, now, TimeZone.getTimeZone("UTC")))
        assertEquals("4h ago", NotesBrowserLogic.formatTimestamp(now - 4 * 3_600_000L, now, TimeZone.getTimeZone("UTC")))
        assertEquals("3d ago", NotesBrowserLogic.formatTimestamp(now - 3 * day, now, TimeZone.getTimeZone("UTC")))
        assertEquals("unknown date", NotesBrowserLogic.formatTimestamp(0L, now, TimeZone.getTimeZone("UTC")))

        val preview = NotesBrowserLogic.previewPaths((1..10).map { "Agents/Threads/n$it.md" }, maxShown = 3)
        assertEquals(listOf("Agents/Threads/n1.md", "Agents/Threads/n2.md", "Agents/Threads/n3.md", "…and 7 more"), preview)

        assertEquals("Deleted 1 note (synced via vault-events)", NotesBrowserLogic.deleteSummary(1, 0, true))
        assertEquals("Deleted 3 notes (local only (event sync off))", NotesBrowserLogic.deleteSummary(3, 0, false))
        assertEquals("Deleted 2 notes (synced via vault-events); 1 failed", NotesBrowserLogic.deleteSummary(2, 1, true))
    }

    @Test fun fastTreeScanListSubtreeOnlyWalksTargetFolderAndKeepsSize() {
        val dirMime = DocumentsContract.Document.MIME_TYPE_DIR
        val visited = mutableListOf<String>()
        val tree = mapOf(
            "root" to listOf(
                DocEntry("agents", "Agents", dirMime, 0L),
                DocEntry("daily", "Daily", dirMime, 0L),
                DocEntry("hidden", ".obsidian", dirMime, 0L),
            ),
            "agents" to listOf(
                DocEntry("threads", "Threads", dirMime, 0L),
                DocEntry("requests", "Requests", dirMime, 0L),
            ),
            "threads" to listOf(
                DocEntry("t1", "2026-12-26-run.md", "text/markdown", 2000L, 4321L),
                DocEntry("t2", "notes.txt", "text/plain", 1000L, 99L),
            ),
            "daily" to listOf(
                DocEntry("d1", "2026-12-26.md", "text/markdown", 3000L, 111L),
            ),
        )
        val found = FastTreeScan.listSubtree(
            rootId = "root",
            folderPath = "Agents/Threads",
            list = { id -> visited += id; tree[id].orEmpty() },
            accept = VaultFiles::isMarkdown,
        )
        assertEquals(listOf("Agents/Threads/2026-12-26-run.md"), found.map { it.path })
        assertEquals(4321L, found.single().size)
        assertFalse("daily" in visited)
        assertFalse("requests" in visited)
        assertFalse("hidden" in visited)
    }
}
