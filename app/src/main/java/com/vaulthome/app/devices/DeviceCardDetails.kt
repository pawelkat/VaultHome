package com.vaulthome.app.devices

import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.ask.HealthSample
import com.vaulthome.app.caps.DeviceSyncSummary
import com.vaulthome.app.caps.SoftwareRow
import com.vaulthome.app.caps.SyncLine
import com.vaulthome.app.zorg.ZorgStatus

/** Colour class of a status: green when running / online / healthy, red on errors and problem offline states, muted otherwise. */
enum class StatusTone { Good, Bad, Neutral }

/** The collapsible detail sections of a Devices card (the header with name, roles, status stays visible). */
enum class CardSection(val title: String) {
    Sync("Vault sync"),
    Caps("Caps & software"),
    Cameras("Cameras & streams"),
    Services("Services & workers"),
    Connections("Connections"),
    Power("Power chain"),
    Agents("Agents"),
    Control("Control"),
    Drift("Drift"),
}

/**
 * Pure logic behind the collapsible card details and the status colours (unit-tested): which sections have a
 * problem (so they start expanded), one-line summaries for collapsed headers, and the tone of each status.
 */
object DeviceCardDetails {
    /** Sync status lines older than this count as stale. */
    const val SYNC_STALE_MS = 15 * 60_000L

    private val PROBLEM_KEYS = setOf("catchUpErrorReason", "catchUpErrorMessage")
    private val PROBLEM_WORDS = Regex("\\b(error|errors|failed|failure|conflict|conflicts|paused)\\b", RegexOption.IGNORE_CASE)
    private val RUNNING_WORDS = setOf("Catching up", "CatchUpRunning")
    private val IDLE_WORDS = setOf("Up to date", "CatchUpIdle", "idle")

    fun tone(live: Live, assimilated: Boolean): StatusTone = when (live) {
        Live.Online -> StatusTone.Good
        Live.Offline -> if (assimilated) StatusTone.Bad else StatusTone.Neutral
        Live.Unknown -> StatusTone.Neutral
    }

    /** A liveliness / presence token: alive green, gone red for an assimilated member (a problem), muted otherwise. */
    fun tokenTone(alive: Boolean?, assimilated: Boolean): StatusTone = when (alive) {
        true -> StatusTone.Good
        false -> if (assimilated) StatusTone.Bad else StatusTone.Neutral
        null -> StatusTone.Neutral
    }

    /** A power board: online green, offline red (power is unavailable), unknown muted. */
    fun boardTone(alive: Boolean?): StatusTone = when (alive) {
        true -> StatusTone.Good
        false -> StatusTone.Bad
        null -> StatusTone.Neutral
    }

    fun softwareTone(row: SoftwareRow): StatusTone = if (row.running == true) StatusTone.Good else StatusTone.Neutral

    fun syncLineTone(line: SyncLine): StatusTone = when {
        line.warn || line.key in PROBLEM_KEYS || PROBLEM_WORDS.containsMatchIn(line.value) -> StatusTone.Bad
        line.key == "catchUpState" && line.value in RUNNING_WORDS -> StatusTone.Good
        line.key == "catchUpState" && line.value in IDLE_WORDS -> StatusTone.Neutral
        else -> StatusTone.Neutral
    }

    /** A last-reply line of a power action ("Turn on failed: ...", "Power board offline ..."). */
    fun replyTone(reply: String): StatusTone =
        if (Regex("failed|offline|no Zenoh|needs confirmation|error", RegexOption.IGNORE_CASE).containsMatchIn(reply)) StatusTone.Bad else StatusTone.Neutral

    private fun summaries(s: DeviceSyncSummary?, hub: DeviceSyncSummary?): List<DeviceSyncSummary> = listOfNotNull(s, hub)

    fun syncProblem(s: DeviceSyncSummary?, hub: DeviceSyncSummary?, nowMs: Long): Boolean = summaries(s, hub).any { sum ->
        sum.status.any { syncLineTone(it) == StatusTone.Bad } ||
            sum.status.filter { it.timeMs != null && (it.key == "lastSyncAt" || it.key == "lastPublishAt" || it.key == "observedAt") }
                .any { nowMs - it.timeMs!! > SYNC_STALE_MS }
    }

    fun syncSummaryLine(s: DeviceSyncSummary?, hub: DeviceSyncSummary?, nowMs: Long): String {
        val all = summaries(s, hub)
        val state = all.firstNotNullOfOrNull { sum -> sum.status.firstOrNull { it.key == "catchUpState" }?.value }
        val bad = all.flatMap { it.status }.firstOrNull { syncLineTone(it) == StatusTone.Bad }
        val stale = syncProblem(s, hub, nowMs) && bad == null
        return listOfNotNull(
            state ?: if (all.any { it.status.isNotEmpty() }) "reported" else "no sync status",
            bad?.let { if (it.key == "catchUpState") "problem" else "${it.label}: ${it.value}" },
            if (stale) "stale" else null,
        ).joinToString(" · ")
    }

    fun capsProblem(ev: CapsEvidence?, health: HealthSample?): Boolean =
        ev?.stale == true || (health != null && !health.ok)

    fun capsSummaryLine(software: List<SoftwareRow>, capsLine: String, health: HealthSample?): String {
        val running = software.count { it.running == true }
        return listOfNotNull(
            if (software.isNotEmpty()) "${software.size} software" + (if (running > 0) ", $running running" else "") else null,
            capsLine,
            if (health != null && !health.ok) "health: " + health.detail.take(40).ifBlank { "failed" } else null,
        ).joinToString(" · ")
    }

    /** Offline liveliness (or presence) of an assimilated member. */
    fun offlineProblem(alive: Boolean?, status: ZorgStatus): Boolean = alive == false && status == ZorgStatus.Assimilated

    /**
     * Expanded or not: a manual toggle in this session wins; otherwise a section with a problem is expanded and
     * every other section is collapsed.
     */
    fun expanded(manual: Boolean?, problem: Boolean): Boolean = manual ?: problem

    fun capsIsRegistryOnly(ev: CapsEvidence?): Boolean = ev == null || ev.source == CapsSource.Registry
}
