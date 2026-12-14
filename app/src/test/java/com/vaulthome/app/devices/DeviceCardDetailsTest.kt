package com.vaulthome.app.devices

import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.ask.HealthSample
import com.vaulthome.app.caps.DeviceSyncSummary
import com.vaulthome.app.caps.SoftwareRow
import com.vaulthome.app.caps.SyncLine
import com.vaulthome.app.zorg.ZorgStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCardDetailsTest {
    private val now = 10_000_000L
    private fun sync(vararg lines: SyncLine) = DeviceSyncSummary(null, lines.toList(), null, null, emptyList())
    private fun sw(name: String, running: Boolean?) = SoftwareRow(name, null, running, "running", null, "startedAt")

    @Test fun sectionsCollapsedUnlessProblemOrToggled() {
        assertFalse(DeviceCardDetails.expanded(null, problem = false))
        assertTrue(DeviceCardDetails.expanded(null, problem = true))
        assertFalse(DeviceCardDetails.expanded(false, problem = true)) // user collapsed a problem section
        assertTrue(DeviceCardDetails.expanded(true, problem = false)) // user opened a healthy section
    }

    @Test fun liveTones() {
        assertEquals(StatusTone.Good, DeviceCardDetails.tone(Live.Online, assimilated = true))
        assertEquals(StatusTone.Bad, DeviceCardDetails.tone(Live.Offline, assimilated = true))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.tone(Live.Offline, assimilated = false))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.tone(Live.Unknown, assimilated = true))
        assertEquals(StatusTone.Bad, DeviceCardDetails.tokenTone(false, assimilated = true))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.tokenTone(false, assimilated = false))
        assertEquals(StatusTone.Good, DeviceCardDetails.tokenTone(true, assimilated = false))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.tokenTone(null, assimilated = true))
    }

    @Test fun boardAndSoftwareTones() {
        assertEquals(StatusTone.Good, DeviceCardDetails.boardTone(true))
        assertEquals(StatusTone.Bad, DeviceCardDetails.boardTone(false))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.boardTone(null))
        assertEquals(StatusTone.Good, DeviceCardDetails.softwareTone(sw("vault-searchd", true)))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.softwareTone(sw("vault-searchd", false)))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.softwareTone(sw("vault-searchd", null)))
        assertEquals(StatusTone.Bad, DeviceCardDetails.replyTone("Turn on failed: cooldown"))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.replyTone("Turn on: pulsed"))
    }

    @Test fun syncLineTones() {
        assertEquals(StatusTone.Bad, DeviceCardDetails.syncLineTone(SyncLine("catchUpState", "Catch-up", "Sync problem", warn = true)))
        assertEquals(StatusTone.Good, DeviceCardDetails.syncLineTone(SyncLine("catchUpState", "Catch-up", "Catching up")))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.syncLineTone(SyncLine("catchUpState", "Catch-up", "Up to date")))
        assertEquals(StatusTone.Bad, DeviceCardDetails.syncLineTone(SyncLine("note", "Note", "2 conflicts")))
        assertEquals(StatusTone.Bad, DeviceCardDetails.syncLineTone(SyncLine("state", "State", "paused")))
        assertEquals(StatusTone.Bad, DeviceCardDetails.syncLineTone(SyncLine("catchUpErrorReason", "Reason", "timeout")))
        assertEquals(StatusTone.Neutral, DeviceCardDetails.syncLineTone(SyncLine("noteCount", "Notes", "120")))
    }

    @Test fun syncProblemsExpandTheSection() {
        assertFalse(DeviceCardDetails.syncProblem(sync(SyncLine("catchUpState", "Catch-up", "Up to date")), null, now))
        assertTrue(DeviceCardDetails.syncProblem(sync(SyncLine("catchUpState", "Catch-up", "Sync problem", warn = true)), null, now))
        assertTrue(DeviceCardDetails.syncProblem(sync(SyncLine("catchUpState", "Catch-up", "Up to date")), sync(SyncLine("hub", "Hub", "sync conflict")), now))
        assertFalse(DeviceCardDetails.syncProblem(sync(SyncLine("lastSyncAt", "Last sync", "", timeMs = now - 60_000)), null, now))
        assertTrue(DeviceCardDetails.syncProblem(sync(SyncLine("lastSyncAt", "Last sync", "", timeMs = now - DeviceCardDetails.SYNC_STALE_MS - 1)), null, now))
        assertFalse(DeviceCardDetails.syncProblem(null, null, now))
    }

    @Test fun syncSummaryLine() {
        assertEquals("Up to date", DeviceCardDetails.syncSummaryLine(sync(SyncLine("catchUpState", "Catch-up", "Up to date")), null, now))
        assertEquals("Sync problem · problem", DeviceCardDetails.syncSummaryLine(sync(SyncLine("catchUpState", "Catch-up", "Sync problem", warn = true)), null, now))
        assertEquals("no sync status", DeviceCardDetails.syncSummaryLine(null, null, now))
    }

    @Test fun capsProblemsAndSummary() {
        val fresh = CapsEvidence("nitro5", "{}", CapsSource.Zenoh, now)
        val stale = fresh.copy(stale = true)
        assertFalse(DeviceCardDetails.capsProblem(fresh, HealthSample(true, "up", now)))
        assertTrue(DeviceCardDetails.capsProblem(stale, null))
        assertTrue(DeviceCardDetails.capsProblem(fresh, HealthSample(false, "refused", now)))
        assertEquals("2 software, 1 running · live Zenoh · 3s ago", DeviceCardDetails.capsSummaryLine(listOf(sw("a", true), sw("b", false)), "live Zenoh · 3s ago", null))
        assertEquals("live Zenoh · health: refused", DeviceCardDetails.capsSummaryLine(emptyList(), "live Zenoh", HealthSample(false, "refused", now)))
    }

    @Test fun offlineAssimilatedMemberIsAProblem() {
        assertTrue(DeviceCardDetails.offlineProblem(false, ZorgStatus.Assimilated))
        assertFalse(DeviceCardDetails.offlineProblem(false, ZorgStatus.Candidate))
        assertFalse(DeviceCardDetails.offlineProblem(true, ZorgStatus.Assimilated))
        assertFalse(DeviceCardDetails.offlineProblem(null, ZorgStatus.Assimilated))
    }
}
