package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.CapsAge
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsJson
import com.vaulthome.app.ask.CapsViewer
import com.vaulthome.app.ask.HealthSample
import com.vaulthome.app.ask.ProviderHealth
import com.vaulthome.app.ask.ProviderMonitor
import com.vaulthome.app.ask.ProviderRouting
import com.vaulthome.app.caps.CapsOntologyLoader
import com.vaulthome.app.caps.CapsParser
import com.vaulthome.app.caps.DeviceSyncSummary
import com.vaulthome.app.devices.DeviceLive
import com.vaulthome.app.devices.DeviceProbe
import com.vaulthome.app.devices.DeviceSeenStore
import com.vaulthome.app.devices.LastSeen
import com.vaulthome.app.devices.Live
import com.vaulthome.app.devices.PowerAction
import com.vaulthome.app.devices.PowerControl
import com.vaulthome.app.devices.PowerDescriptor
import com.vaulthome.app.devices.PowerUi
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.towerx.TowerXMonitor
import com.vaulthome.app.zorg.DeviceCard
import com.vaulthome.app.zorg.ZorgDevicesView
import com.vaulthome.app.zorg.ZorgLiveliness
import com.vaulthome.app.zorg.ZorgModel
import com.vaulthome.app.zorg.ZorgStatus
import com.vaulthome.app.zorg.Z
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Green = Color(0xFF5CC489)
private val Amber = Color(0xFFE0A84A)

/**
 * Devices page. The members come from the Zorg ontology bundled with the app (vault-ontology at the commit in
 * `assets/ontology/PINNED`): every zorg:ZorgMember, grouped by role, with its nature, assimilation status, hosted
 * services and workers, and the power chain (device -> controller -> board -> bridge). `devices.json` only overrides
 * names, order, hidden and power rules. Status uses Zenoh liveliness (each member's zorg:livelinessKey), presence and
 * the chat proxy `/health`; ids that are live but in no member show under "New in Zorg".
 */
@Composable
fun DevicesScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val graph = (ctx.applicationContext as VaultHomeApp).graph
    val loaded by graph.deviceRegistry.state.collectAsStateWithLifecycle()
    val model by graph.zorg.state.collectAsStateWithLifecycle()
    val ev by graph.eventSync.state.collectAsStateWithLifecycle()
    val suffix = com.vaulthome.app.ask.TailnetUrls.suffix(ev.connect)
    val ps by ProviderMonitor.state.collectAsStateWithLifecycle()
    val health by ProviderHealth.state.collectAsStateWithLifecycle()
    val tokens by ZorgLiveliness.state.collectAsStateWithLifecycle()
    val pw by PowerControl.state.collectAsStateWithLifecycle()
    val seenStore = remember { DeviceSeenStore(ctx) }
    val seen by seenStore.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf<Triple<String, PowerDescriptor, PowerAction>?>(null) }

    val registry = loaded.registry
    val sections = remember(model, registry) { ZorgDevicesView.sections(model, registry) }
    val cards = remember(sections) { sections.flatMap { it.cards } }
    val memberIds = remember(model) { model.members.map { it.id }.toSet() }
    val registryOnly = remember(registry, memberIds) { registry.devices.filter { it.id !in memberIds && !it.hidden } }

    LaunchedEffect(Unit) {
        graph.deviceRegistry.reload()
        graph.zorg.reload()
    }
    // Caps (live Zenoh, this phone's own document, hub key) for every computing member and registry device, every 15 s.
    LaunchedEffect(cards, registryOnly, ps.session) {
        val ids = (cards.map { it.reg } + registryOnly).filterNot { it.isPowerBoard }.map { it.id }.distinct()
        while (true) {
            withContext(Dispatchers.IO) { ids.forEach { ProviderMonitor.refresh(it) } }
            delay(15_000)
        }
    }
    // /health probes: devices.json chat hosts (members with an entry, and entries no member matches).
    LaunchedEffect(cards, registryOnly, suffix) {
        val probe = cards.filter { it.hasRegistryEntry && !it.reg.hidden }.map { it.reg } + registryOnly
        while (true) {
            DeviceProbe.probe(graph.nitro, probe, suffix) { id, ok, detail ->
                ProviderHealth.report(id, ok, detail)
                if (id == ProviderRouting.TOWERX_DEVICE) TowerXMonitor.onHealth(ok, detail)
            }
            delay(DeviceProbe.INTERVAL_MS)
        }
    }

    val now = System.currentTimeMillis()
    val liveliness: (String) -> Boolean? = { tokens[it] }
    val sources = cards.associate { c -> c.id to ZorgDevicesView.liveSource(c, ProviderMonitor.selfDevice, liveliness) { ps.alive[it] } }
    val live = cards.associate { c -> c.id to DeviceLive.of(sources[c.id]?.alive, health[c.id], now) }
    LaunchedEffect(live) { live.forEach { (id, l) -> if (l == Live.Online) seenStore.seen(id, System.currentTimeMillis()) } }
    val newcomers = ZorgDevicesView.newInZorg(model, registry, ps.alive, tokens, ps.evidence.keys)
    val parser = remember { CapsParser(CapsOntologyLoader.bundledTerms, CapsOntologyLoader.bundledContext) }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackArrow(onBack)
            Text("Devices", style = MaterialTheme.typography.titleLarge, color = Ink)
        }
        Small(zorgLine(model))
        model.problem?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }
        if (!ps.session) Small("Event sync is off: no Zenoh presence or liveliness. Status comes from /health probes only and power is unavailable.")

        sections.forEach { section ->
            HorizontalDivider()
            Text(
                section.title, style = MaterialTheme.typography.titleSmall,
                color = if (section.candidates) Amber else Ink,
            )
            section.cards.forEach { card ->
                MemberCard(
                    card = card, model = model, registry = registry.devices, live = live[card.id] ?: Live.Unknown,
                    liveSource = sources[card.id]?.source, seenAt = seen[card.id], now = now, suffix = suffix,
                    health = health[card.id], evidence = ps.evidence, parser = parser, tokens = liveliness,
                    busy = card.power?.key?.let { it in pw.busy } ?: false,
                    lastReply = card.power?.key?.let { pw.lastReply[it] },
                    onPower = { p, a ->
                        if (PowerUi.needsConfirm(p, a)) confirm = Triple(card.name, p, a)
                        else scope.launch { PowerControl.power(a, p.key) }
                    },
                )
            }
        }

        if (newcomers.isNotEmpty()) {
            HorizontalDivider()
            Text("New in Zorg", style = MaterialTheme.typography.titleSmall, color = Amber)
            Small("Live or listed ids that match no zorg:ZorgMember in the ontology. Add an instance in vault-ontology to assimilate them.")
            newcomers.forEach { n ->
                val state = when (n.alive) { true -> "online"; false -> "offline"; null -> "seen" }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text((n.name?.let { "$it (${n.id})" } ?: n.id), style = MaterialTheme.typography.titleMedium, color = if (n.alive == true) Ink else Muted)
                    Text(state + " · " + n.sources.joinToString(" · "), color = if (n.alive == true) Green else Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        HorizontalDivider()
        Small(
            "Overrides: devices.json (${loaded.source.label})" + (loaded.problem?.let { " · $it" } ?: "") +
                ". Names, order, hidden and power rules come from app_settings/VaultEvents/devices.json in the vault.",
        )
    }

    confirm?.let { (name, p, a) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(PowerUi.confirmTitle(name, a)) },
            text = { Text(PowerUi.confirmText(name, p, a)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch { PowerControl.power(a, p.key, confirmed = true) }
                }) { Text(a.label) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

private fun zorgLine(model: ZorgModel): String = buildString {
    append("Zorg: ${model.members.size} members")
    if (model.engine.isNotBlank()) append(" · ${model.engine}")
    if (model.pinned.isNotBlank()) append(" · vault-ontology ${model.pinned.take(7)}")
    if (model.overlaid.isNotEmpty()) append(" · vault overlay: ${model.overlaid.joinToString()}")
}

@Composable
private fun Small(text: String, color: Color = Muted) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)

@Composable
private fun MemberCard(
    card: DeviceCard,
    model: ZorgModel,
    registry: List<RegDevice>,
    live: Live,
    liveSource: String?,
    seenAt: Long?,
    now: Long,
    suffix: String,
    health: HealthSample?,
    evidence: Map<String, CapsEvidence>,
    parser: CapsParser,
    tokens: (String) -> Boolean?,
    busy: Boolean,
    lastReply: String?,
    onPower: (PowerDescriptor, PowerAction) -> Unit,
) {
    val m = card.member
    val d = card.reg
    val ink = if (live == Live.Online) Ink else Muted.copy(alpha = 0.7f)
    fun nameOf(iri: String): String = model.byIri(iri)?.let { mm -> registry.firstOrNull { it.id == mm.id }?.name ?: mm.label } ?: Z.local(iri)
    fun serviceLabel(iri: String): String = model.members.flatMap { it.services }.firstOrNull { it.iri == iri }?.label ?: Z.local(iri)

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(card.name, style = MaterialTheme.typography.titleMedium, color = ink)
            if (m.status == ZorgStatus.Candidate) Text("CANDIDATE", color = Amber, style = MaterialTheme.typography.labelSmall)
        }
        Small(listOfNotNull(m.nature?.label, m.roles.joinToString(" · ") { it.label }.ifBlank { null }).joinToString(" · "))
        val resolved = if (card.hasRegistryEntry && (com.vaulthome.app.ask.DeviceUrls.isChatHost(d) || d.kind == RegDevice.KIND_PC))
            com.vaulthome.app.ask.DeviceUrls.resolve(d.id, suffix, d) else null
        val status = buildList {
            add(live.label)
            add("last seen " + LastSeen.text(seenAt, now, live))
            liveSource?.let { add(it) }
            if (resolved != null && health != null && !health.ok) add(health.detail.take(80))
        }.joinToString(" · ")
        Text(status, color = if (live == Live.Online) Green else Muted, style = MaterialTheme.typography.bodySmall)
        Small(
            when (m.status) {
                ZorgStatus.Assimilated -> "Assimilated" + (m.assimilatedOn?.let { " on $it" } ?: "")
                ZorgStatus.Candidate -> "Candidate: not yet assimilated"
                ZorgStatus.Retired -> "Retired" + (m.assimilatedOn?.let { " (assimilated on $it)" } ?: "")
                ZorgStatus.Unknown -> "Assimilation status not set"
            },
            if (m.status == ZorgStatus.Candidate) Amber else Muted,
        )
        if (m.capabilities.isNotEmpty()) Small("Capabilities  " + m.capabilities.joinToString())

        if (!d.isPowerBoard) {
            evidence[d.id]?.let { devEv ->
                val summary = remember(devEv.rawJson) { DeviceSyncSummary.of(parser.parse(devEv.rawJson)) }
                val hubEv = evidence[d.id + ProviderMonitor.HUB_SUFFIX]
                val hubSummary = remember(hubEv?.rawJson) { hubEv?.let { DeviceSyncSummary.of(parser.parse(it.rawJson)) } }
                DeviceSyncBlock(summary, hubSummary, now)
            }
            val capsEv = ProviderMonitor.evidenceFor(d.id, registry)
            val capsLine = if (capsEv != null) "${CapsJson.sourceLabel(capsEv)} · ${CapsAge.line(capsEv.source, capsEv.atMs, capsEv.stale, now)}" else "no caps yet"
            DeviceCapsActionRow(capsLine, onShowCaps = { CapsViewer.show(d.id) })
        }
        resolved?.let { r ->
            Small("chat proxy  ${r.primary}" + if (r.source == com.vaulthome.app.ask.UrlSource.Derived) " (derived)" else " (${r.source.name.lowercase()})")
            r.lan?.let { Small("lan  $it") }
        }
        d.endpoints.filter { (k, _) -> k != "lan" && k != "tailnet" }.forEach { (k, v) -> Small("$k  $v") }
        m.tailnet?.let { Small("tailnet  $it") }
        (m.livelinessKeys + listOfNotNull(d.liveliness)).distinct().forEach { k ->
            Small("Zenoh  $k  " + when (tokens(k)) { true -> "alive"; false -> "gone"; null -> "not seen" })
        }

        m.services.forEach { s ->
            val kind = s.types.joinToString(", ") { it.label }
            Small("hosts  ${s.label}" + (if (kind.isNotBlank() && kind != s.label) " · $kind" else "") + (s.workerId?.let { " · worker $it" } ?: ""))
        }
        m.bridgedBy.forEach { b ->
            val host = model.members.firstOrNull { mm -> mm.services.any { it.iri == b } }
            Small("bridged by  ${serviceLabel(b)}" + (host?.let { " on ${nameOf(it.iri)}" } ?: ""))
        }
        m.controls.forEach { c -> Small("controls  ${nameOf(c.device)} via ${c.controllerLabel ?: c.controllerId}") }
        d.note?.let { Small(it) }

        val chain = m.power
        card.power?.let { p ->
            val boardAlive = PowerUi.controllerAlive(p, tokens)
            val via = if (chain != null) {
                buildString {
                    append(chain.controllerLabel ?: chain.controllerId)
                    append(" → ").append(nameOf(chain.board))
                    chain.livelinessKey?.let { append(" ($it)") }
                    chain.bridge?.let { b -> append(" → ").append(serviceLabel(b)); chain.bridgeHost?.let { append(" on ").append(nameOf(it)) } }
                }
            } else registry.firstOrNull { it.id == p.controller }?.name ?: p.controller
            Text(
                "Power via $via: " + when (boardAlive) { true -> "online"; false -> "offline"; null -> "unknown" },
                color = if (boardAlive == true) Ink else Muted, style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PowerUi.buttons(p).forEach { a ->
                    OutlinedButton(enabled = PowerUi.enabled(p, busy, tokens), onClick = { onPower(p, a) }) { Text(PowerUi.label(a)) }
                }
            }
            lastReply?.takeIf { it.isNotBlank() }?.let { Small(it) }
            PowerUi.cooldownNote(p)?.let { Small(it) }
        }
    }
}
