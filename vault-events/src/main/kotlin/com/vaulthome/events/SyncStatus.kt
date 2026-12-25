package com.vaulthome.events

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Sync status and software inventory for caps v2 (vault-ontology #20, merged as 9624f2a): the same
 * AgentSyncStatus and SoftwareInventory nodes the Rust agent adds (VaultSearch crates/vault-events/src/sync_status.rs),
 * built from what [SyncEngine] records.
 */

/** vault:SyncErrorReason. A closed list; [phrase] is the fixed catchUpErrorMessage detail (no path, address or exception text). */
enum class SyncErrorReason(val wire: String, val phrase: String) {
    NO_HUB_ANSWERED("SyncErrorNoHubAnswered", "No hub answered the catch-up query"),
    REPLY_UNREADABLE("SyncErrorReplyUnreadable", "A catch-up query or its reply could not be read"),
    APPLY_FAILED("SyncErrorApplyFailed", "A fetched note could not be written to the vault"),
    STATE_NOT_SAVED("SyncErrorStateNotSaved", "The sync state file could not be saved"),
    OTHER("SyncErrorOther", "Catch-up stopped with an error on this device"),
}

sealed interface CatchUpState {
    data class Running(val done: Long, val total: Long) : CatchUpState
    data object Idle : CatchUpState
    data class Error(val reason: SyncErrorReason) : CatchUpState
}

data class AgentSyncSnapshot(
    val startedMs: Long,
    val lastSyncMs: Long? = null,
    val lastPublishMs: Long? = null,
    /** Until the first catch-up ends the agent is catching up. */
    val catchUp: CatchUpState = CatchUpState.Running(0, 0),
    val behindHub: Long? = null,
    /** No local change queue in VaultHome (the tree is polled), so pendingChangeCount is omitted. */
    val pending: Long? = null,
    val notes: Long? = null,
    val files: Long? = null,
    /** Reason noted while the current catch-up runs; used if it then fails. */
    val noted: SyncErrorReason? = null,
    /** Local > hub states skipped during the last catch-up (internal/local only; not advertised in caps). */
    val skippedDivergence: Long = 0,
)

/** Thread-safe holder; [SyncEngine] updates it on its worker, the caps queryable reads it on a transport thread. */
class SyncStatusTracker(startedMs: Long = System.currentTimeMillis()) {
    @Volatile private var s = AgentSyncSnapshot(startedMs)

    fun snapshot(): AgentSyncSnapshot = s

    @Synchronized private fun update(f: (AgentSyncSnapshot) -> AgentSyncSnapshot) { s = f(s) }

    fun catchUpStarted() = update { it.copy(catchUp = CatchUpState.Running(0, 0), noted = null) }
    fun progress(done: Int, total: Int) = update { it.copy(catchUp = CatchUpState.Running(minOf(done, total).toLong(), total.toLong())) }
    fun finished(failed: Int, atMs: Long) = update { it.copy(catchUp = CatchUpState.Idle, behindHub = failed.toLong(), lastSyncMs = atMs, noted = null) }
    fun setSkippedDivergence(count: Int) = update { it.copy(skippedDivergence = count.toLong()) }
    /** First reason noted wins. */
    fun note(reason: SyncErrorReason) = update { if (it.noted == null) it.copy(noted = reason) else it }
    fun failed(reason: SyncErrorReason) = update { it.copy(catchUp = CatchUpState.Error(reason), noted = null) }
    /** The catch-up threw: the noted reason, else [SyncErrorReason.OTHER]. */
    fun failedNoted() = update { it.copy(catchUp = CatchUpState.Error(it.noted ?: SyncErrorReason.OTHER), noted = null) }
    fun applied(atMs: Long) = update { it.copy(lastSyncMs = atMs) }
    fun published(atMs: Long) = update { it.copy(lastPublishMs = atMs) }

    /** noteCount / fileCount: synced paths tracked and not deleted (compares with the hub's liveCount). */
    fun counts(state: AgentState) {
        var notes = 0L
        var files = 0L
        for ((path, e) in state.entries) {
            if (e.stamp.deleted) continue
            files++
            if (path.endsWith(".md")) notes++
        }
        update { it.copy(notes = notes, files = files) }
    }
}

object CapsStatus {
    const val ID_BASE = "https://pawelkat.github.io/vault-ontology/id/"
    const val CONTEXT_URL = "https://pawelkat.github.io/vault-ontology/context/caps-v2.jsonld"
    private val DEVICE = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SHA = Regex("^[0-9a-f]{7,40}$")

    /** Caps device ids: lowercase letters, digits, hyphens. */
    fun deviceOk(device: String) = DEVICE.matches(device)

    fun key(device: String) = "vault/caps/$device"

    /** RFC 3339 UTC, whole seconds. */
    fun iso(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

    /** release-vaulthome-<sha> from "vaulthome 0.1.0+<sha>"; null for a dirty or unknown build. */
    fun release(program: String, build: String): String? {
        val sha = build.trim().substringAfterLast('+', "")
        return if (SHA.matches(sha)) "release-$program-$sha" else null
    }

    /**
     * Caps v2 document for vault/caps/[device]: one AgentSyncStatus (vid:<device>-agent-sync) and one
     * SoftwareInventory with VaultHome's own entry (running since [snapshot] startedMs), which is the syncProgram.
     */
    fun document(device: String, snapshot: AgentSyncSnapshot, build: String, nowMs: Long): String {
        val dev = ID_BASE + device
        val installed = "$ID_BASE$device-vaulthome-installed"
        val sb = StringBuilder()
        sb.append("{\"@context\":")
        JsonOut.string(sb, CONTEXT_URL)
        sb.append(",\"schemaVersion\":2,\"@graph\":[")
        // AgentSyncStatus
        sb.append('{')
        field(sb, "@id", "$ID_BASE$device-agent-sync", first = true)
        field(sb, "@type", "AgentSyncStatus")
        field(sb, "label", "Vault sync in VaultHome on $device")
        field(sb, "snapshotOf", "$ID_BASE$device-agent")
        field(sb, "publishedOn", dev)
        field(sb, "syncProgram", installed)
        field(sb, "observedAt", iso(nowMs))
        snapshot.lastSyncMs?.let { field(sb, "lastSyncAt", iso(it)) }
        snapshot.lastPublishMs?.let { field(sb, "lastPublishAt", iso(it)) }
        when (val c = snapshot.catchUp) {
            CatchUpState.Idle -> field(sb, "catchUpState", "CatchUpIdle")
            is CatchUpState.Running -> {
                field(sb, "catchUpState", "CatchUpRunning")
                num(sb, "catchUpDone", minOf(c.done, c.total))
                num(sb, "catchUpTotal", c.total)
            }
            is CatchUpState.Error -> {
                field(sb, "catchUpState", "CatchUpError")
                field(sb, "catchUpErrorReason", c.reason.wire)
                field(sb, "catchUpErrorMessage", c.reason.phrase)
            }
        }
        snapshot.behindHub?.let { num(sb, "behindHubCount", it) }
        snapshot.pending?.let { num(sb, "pendingChangeCount", it) }
        snapshot.notes?.let { num(sb, "noteCount", it) }
        snapshot.files?.let { num(sb, "fileCount", it) }
        sb.append("},{")
        // SoftwareInventory
        field(sb, "@id", "$ID_BASE$device-software", first = true)
        field(sb, "@type", "SoftwareInventory")
        field(sb, "label", "Installed software on $device")
        field(sb, "snapshotOf", dev)
        field(sb, "publishedOn", dev)
        field(sb, "observedAt", iso(nowMs))
        sb.append(",\"installedSoftware\":[")
        JsonOut.string(sb, installed)
        sb.append("]},{")
        field(sb, "@id", installed, first = true)
        field(sb, "@type", "InstalledSoftware")
        field(sb, "installedOn", dev)
        field(sb, "software", ID_BASE + "vaulthome")
        release("vaulthome", build)?.let { field(sb, "release", ID_BASE + it) }
        sb.append(",\"running\":true")
        field(sb, "startedAt", iso(snapshot.startedMs))
        sb.append("}]}")
        return sb.toString()
    }

    private fun field(sb: StringBuilder, k: String, v: String, first: Boolean = false) {
        if (!first) sb.append(',')
        JsonOut.string(sb, k)
        sb.append(':')
        JsonOut.string(sb, v)
    }

    private fun num(sb: StringBuilder, k: String, v: Long) {
        sb.append(',')
        JsonOut.string(sb, k)
        sb.append(':').append(v)
    }
}
