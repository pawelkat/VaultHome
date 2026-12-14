package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceCardDetails
import com.vaulthome.app.devices.StatusTone
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One agent under its host card. */
data class AgentRow(val agent: ZorgAgent, val alive: Boolean?, val key: String?, val text: String, val tone: StatusTone)

/** One line of the Control section; [tone] Neutral unless planned (muted) — the screen colours it. */
data class ControlLine(val text: String, val planned: Boolean = false)

/** One drift finding as card lines: a title and detail lines. */
data class DriftRow(val finding: ZorgDriftFinding, val title: String, val details: List<String>, val tone: StatusTone)

/**
 * Pure logic for the Agents, Control and Drift sections of a Devices card (unit-tested; the screen only renders it).
 * Credentials are never shown: a control path shows its key file's name (or a short fingerprint) only.
 */
object ZorgCardExtras {
    /** Online from the agent's tokens: any alive wins, then any gone, else not seen. Returns (alive, key that decided). */
    fun agentAlive(a: ZorgAgent, tokens: (String) -> Boolean?): Pair<Boolean?, String?> {
        val vals = a.tokenKeys.map { it to tokens(it) }
        vals.firstOrNull { it.second == true }?.let { return true to it.first }
        vals.firstOrNull { it.second == false }?.let { return false to it.first }
        return null to a.tokenKeys.firstOrNull()
    }

    fun statusText(status: ZorgStatus, on: String?): String = when (status) {
        ZorgStatus.Assimilated -> "Assimilated" + (on?.let { " on $it" } ?: "")
        ZorgStatus.Candidate -> "Candidate"
        ZorgStatus.Retired -> "Retired"
        ZorgStatus.Unknown -> "status not set"
    }

    /** Every agent hosted on [member], offline ones included (the graph decides which appear; liveliness only colours). */
    fun agentRows(model: ZorgModel, member: ZorgMember, tokens: (String) -> Boolean?): List<AgentRow> =
        model.agentsOn(member.iri).map { a ->
            val (alive, key) = agentAlive(a, tokens)
            val live = when (alive) {
                true -> "online"
                false -> "offline"
                null -> if (a.tokenKeys.isEmpty()) "no liveliness key" else "not seen"
            }
            val text = listOfNotNull(
                a.label,
                a.kind.label,
                a.workerId?.let { "worker $it" },
                statusText(a.status, a.assimilatedOn),
                live + (key?.let { " ($it)" } ?: ""),
                if (a.hasMaintenance) "Maintenance" else null,
            ).joinToString(" · ")
            AgentRow(a, alive, key, text, DeviceCardDetails.tokenTone(alive, a.status == ZorgStatus.Assimilated))
        }

    fun agentsSummary(rows: List<AgentRow>): String {
        val on = rows.count { it.alive == true }
        val off = rows.count { it.alive == false }
        return listOfNotNull(
            "${rows.size} agent" + if (rows.size == 1) "" else "s",
            on.takeIf { it > 0 }?.let { "$it online" },
            off.takeIf { it > 0 }?.let { "$it offline" },
        ).joinToString(" · ")
    }

    /** An assimilated agent whose token is gone. */
    fun agentsProblem(rows: List<AgentRow>): Boolean = rows.any { it.alive == false && it.agent.status == ZorgStatus.Assimilated }

    private fun pathText(p: ZorgControlPath, head: String): String = listOfNotNull(
        head,
        p.viaLocal.ifEmpty { null },
        p.grantLocals.joinToString(", ").ifEmpty { null },
        p.credentialName?.let { "key $it" },
        p.endpointShown,
        if (p.planned) "planned" else null,
    ).joinToString(" · ")

    /**
     * Who can control this member (and the agents on it), what it can reach itself, shortcut-only controllableBy hosts,
     * and which agents here have Maintenance. [name] turns an IRI into the card name.
     */
    fun controlLines(model: ZorgModel, member: ZorgMember, name: (String) -> String): List<ControlLine> {
        val agents = model.agentsOn(member.iri)
        val out = ArrayList<ControlLine>()
        val inbound = model.pathsTo(member.iri) + agents.flatMap { model.pathsTo(it.iri) }
        inbound.forEach { p ->
            val tgt = if (p.target == member.iri) "" else " → " + (model.agentFor(p.target)?.label ?: name(p.target))
            out += ControlLine(pathText(p, "controlled by " + name(p.from) + tgt), p.planned)
        }
        val withPath = inbound.filter { it.target == member.iri }.map { it.from }.toSet()
        model.controllableBy[member.iri].orEmpty().filter { it !in withPath }.forEach { h ->
            out += ControlLine("controllable by ${name(h)} · no control path recorded")
        }
        model.pathsFrom(member.iri).forEach { p ->
            out += ControlLine(pathText(p, "reaches " + (model.agentFor(p.target)?.label ?: name(p.target))), p.planned)
        }
        if (agents.isNotEmpty()) {
            val m = agents.filter { it.hasMaintenance }
            out += ControlLine(
                if (m.isEmpty()) "Maintenance: no agent on this host declares it"
                else "Maintenance: " + m.joinToString { it.label },
            )
        }
        return out
    }

    fun hasControl(model: ZorgModel, member: ZorgMember): Boolean {
        val agents = model.agentsOn(member.iri)
        return model.pathsTo(member.iri).isNotEmpty() || model.pathsFrom(member.iri).isNotEmpty() ||
            agents.any { model.pathsTo(it.iri).isNotEmpty() } || model.controllableBy[member.iri].orEmpty().isNotEmpty() || agents.isNotEmpty()
    }

    fun controlSummary(model: ZorgModel, member: ZorgMember, name: (String) -> String): String {
        val inbound = model.pathsTo(member.iri)
        val out = model.pathsFrom(member.iri)
        return listOfNotNull(
            inbound.takeIf { it.isNotEmpty() }?.let { ps -> "by " + ps.joinToString { name(it.from) + " (" + it.viaLocal + ")" } },
            out.takeIf { it.isNotEmpty() }?.let { ps -> "reaches " + ps.joinToString { model.agentFor(it.target)?.label ?: name(it.target) } },
            model.agentsOn(member.iri).count { it.hasMaintenance }.takeIf { it > 0 }?.let { "$it with Maintenance" },
        ).joinToString(" · ").ifBlank { "no control path recorded" }
    }

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** `2026-12-14T16:45:00Z` -> `2026-12-14 17:45 CET` in [zone]; anything unparsable as written. */
    fun localTime(iso: String, zone: ZoneId = ZoneId.systemDefault()): String = runCatching {
        val z = OffsetDateTime.parse(iso).atZoneSameInstant(zone)
        z.format(TIME) + " " + z.zone.let { java.util.TimeZone.getTimeZone(it).getDisplayName(java.util.TimeZone.getTimeZone(it).inDaylightTime(java.util.Date.from(z.toInstant())), java.util.TimeZone.SHORT) }
    }.getOrDefault(iso)

    fun stateWord(f: ZorgDriftFinding): String = when (f.state) {
        DriftState.Behind -> "behind" + (f.commitsBehind?.let { " $it commit" + if (it == 1) "" else "s" } ?: "")
        DriftState.Diverged -> "diverged"
        DriftState.Current -> "current"
        DriftState.Unknown -> "unknown"
    }

    fun driftRows(model: ZorgModel, member: ZorgMember, zone: ZoneId = ZoneId.systemDefault()): List<DriftRow> =
        model.driftFor(member).map { f ->
            val versions = when {
                f.observed != null && f.expected != null -> "${f.observed} → ${f.expected}"
                f.observed != null -> "${f.observed} → ?"
                f.expected != null -> "? → ${f.expected}"
                else -> null
            }
            val title = listOfNotNull(f.subjectName, versions, stateWord(f)).joinToString(" · ")
            val agent = f.recommendedAgent?.let { iri -> model.agentFor(iri)?.let { a -> a.label + (a.workerId?.let { " ($it)" } ?: "") } ?: Z.local(iri) }
            val details = listOfNotNull(
                if (f.target != member.iri) "on " + (model.agentFor(f.target)?.label ?: Z.local(f.target)) else null,
                agent?.let { "fix by $it" },
                f.recommendation,
                f.detectedAt?.let { "detected " + localTime(it, zone) },
            )
            DriftRow(f, title, details, if (f.stale) StatusTone.Bad else StatusTone.Neutral)
        }

    fun driftSummary(rows: List<DriftRow>): String =
        rows.groupBy { it.finding.state }.toSortedMap().map { (s, xs) -> "${xs.size} ${s.name.lowercase()}" }.joinToString(" · ")
}
