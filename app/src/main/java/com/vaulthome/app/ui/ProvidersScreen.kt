package com.vaulthome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.Availability
import com.vaulthome.app.ask.CapsAge
import com.vaulthome.app.ask.CapsViewer
import com.vaulthome.app.ask.DeviceUrls
import com.vaulthome.app.ask.ProviderAvailability
import com.vaulthome.app.ask.ProviderHealth
import com.vaulthome.app.ask.ProviderMonitor
import com.vaulthome.app.ask.ProviderProbe
import com.vaulthome.app.ask.ProviderRouting
import com.vaulthome.app.ask.Skills
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val Green = Color(0xFF5CC489)

/**
 * Ask providers page, opened from the "Remote · …" badge. Every provider shows its availability; unavailable ones are
 * greyed out and cannot be picked. "Auto" follows the routing rule; a pinned provider that goes offline stays pinned
 * (greyed) and Ask falls through to the next one. Availability sources: see [ProviderAvailability].
 */
@Composable
fun ProvidersScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val graph = (ctx.applicationContext as VaultHomeApp).graph
    val store = graph.askSettings
    val ask by store.state.collectAsStateWithLifecycle()
    val loaded by graph.deviceRegistry.state.collectAsStateWithLifecycle()
    val ev by graph.eventSync.state.collectAsStateWithLifecycle()
    val suffix = com.vaulthome.app.ask.TailnetUrls.suffix(ev.connect)
    val ps by ProviderMonitor.state.collectAsStateWithLifecycle()
    val health by ProviderHealth.state.collectAsStateWithLifecycle()
    val llama by com.vaulthome.app.ask.LlamaSwitchMonitor.state.collectAsStateWithLifecycle()
    LaunchedEffect(ps.session) {
        if (ps.session) withContext(Dispatchers.IO) { com.vaulthome.app.ask.LlamaSwitchMonitor.fetchAllWorkers() }
    }

    // Refresh caps (Zenoh / cache / HTTP) once on open, then probe /health while the page is shown.
    LaunchedEffect(loaded.registry, suffix) {
        val hosts = loaded.registry.devices.filter(DeviceUrls::isChatHost).map { it.id }
            .filter { it != ProviderMonitor.selfDevice }
        withContext(Dispatchers.IO) { hosts.forEach { ProviderMonitor.refresh(it) } }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val s = store.state.value
            val now = ProviderMonitor.state.value
            val toProbe = ProviderRouting.all(now.manifests, s, registry = loaded.registry.devices, suffix = suffix, outdated = now.outdated.keys)
                .filter { ProviderAvailability.settingsSwitch(s).availability(it) == null }
            ProviderProbe.probe(graph.nitro, toProbe)
            delay(ProviderProbe.INTERVAL_MS)
        }
    }

    val all = ProviderRouting.all(ps.manifests, ask, registry = loaded.registry.devices, suffix = suffix, outdated = ps.outdated.keys)
    val sources = ProviderAvailability.chain(ask, { ps.alive[it] }, { health[it] })
    val state = all.associate { it.id to ProviderAvailability.of(it, ask.skills, sources) }
    val chat = all.filter { it.isChat }
    val routing = ProviderRouting.route(all, ask.pinnedProviderId, ask.skills) { state[it.id] ?: Availability.Unknown }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackArrow(onBack)
            Text("Ask providers", style = MaterialTheme.typography.titleLarge, color = Ink)
        }
        if (!ps.session) Text("Event sync is off: no live Zenoh caps. Fallback is last-known cache, then HTTP /caps or /health+/props, then devices.json.", color = Muted, style = MaterialTheme.typography.bodySmall)

        val autoNow = routing.order.firstOrNull()
        Row(
            Modifier.fillMaxWidth().selectable(selected = ask.pinnedProviderId == null && ask.agentWorkerId == null, onClick = { store.update { it.copy(pinnedProviderId = null, agentWorkerId = null) } }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = ask.pinnedProviderId == null && ask.agentWorkerId == null, onClick = null)
            Text("Auto" + (autoNow?.let { " (now: ${it.hostLabel})" } ?: " (none available)"), color = Ink, modifier = Modifier.padding(start = 8.dp))
        }

        chat.forEach { p ->
            val a = state[p.id] ?: Availability.Unknown
            val usable = a.routable
            val pinned = ask.pinnedProviderId == p.id && ask.agentWorkerId == null
            val ink = if (usable) Ink else Muted.copy(alpha = 0.55f)
            Column {
                Row(
                    Modifier.fillMaxWidth().let { if (usable) it.selectable(selected = pinned, onClick = { store.update { s -> s.copy(pinnedProviderId = p.id, agentWorkerId = null) } }) else it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = pinned, onClick = null, enabled = usable)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text("${p.title} · ${p.hostLabel}", color = ink)
                    }
                }
                val detail = buildList {
                    add(a.label)
                    if (pinned && !usable) add("pinned, skipped while ${a.label}")
                    add("skills ${p.skills.joinToString("/")}")
                    p.askPriority?.let { add("priority $it") }
                    p.nCtx?.let { add("nCtx $it") }
                    add(CapsAge.line(p.capsSource, p.capsAtMs, p.capsStale, System.currentTimeMillis()))
                    health[p.device]?.takeIf { !it.ok }?.let { add(it.detail.take(80)) }
                }.joinToString(" · ")
                ProviderCapsStatusRow(
                    detail = detail,
                    advertised = p.capsSource.isAdvertised,
                    statusColor = if (a == Availability.Available) Green else Muted.copy(alpha = if (usable) 1f else 0.55f),
                    onShowCaps = { CapsViewer.show(p.device) },
                )
                // The loaded model (servesModel, live over static) as a chip; the switcher only when there is a choice.
                (p.liveModel?.label ?: p.servesModel)?.let { m ->
                    AssistChip(onClick = {}, label = { Text("model: $m", style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.padding(start = 40.dp))
                }
                if (p.availableModels.size > 1) {
                    com.vaulthome.app.ask.LlamaSwitchJoin.forProvider(p, llama.workers.values)?.let { ModelSwitchPanel(it, llama) }
                }
                // Outside the selectable row so toggling it does not also pin the provider.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 40.dp)) {
                    Switch(
                        checked = p.id in ask.excludedProviderIds,
                        onCheckedChange = { off -> store.update { it.exclude(p.id, off) } },
                    )
                    Text("Don't use for Ask", color = Ink, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        // Coding agents (doorbell workers, e.g. strands-agent serve): a conversation with sessions, one job at a time.
        val agents = com.vaulthome.app.ask.AgentChatMonitor.workers(llama.workers.values, ps.evidence.values.map { it.rawJson })
        val chosenOffline = ask.agentWorkerId?.takeIf { id -> agents.none { it.workerId == id } }
        if (agents.isNotEmpty() || chosenOffline != null) {
            Text("Coding agents", color = Ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        agents.forEach { w ->
            val chosen = ask.agentWorkerId == w.workerId
            Column {
                Row(
                    Modifier.fillMaxWidth().selectable(selected = chosen, onClick = { store.update { it.copy(agentWorkerId = w.workerId) } }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = chosen, onClick = null)
                    Text("${w.title} · ${loaded.registry.devices.firstOrNull { it.id == w.device }?.name ?: w.device}", color = Ink, modifier = Modifier.padding(start = 8.dp))
                }
                val detail = buildList {
                    add(w.status ?: "status unknown")
                    add(w.workerId)
                    add("one job at a time")
                    if (w.resumable == true) add("multi-turn sessions")
                    w.turnLimit?.let { add("turn limit $it") }
                }.joinToString(" · ")
                Text(detail, color = if (w.status == "Idle") Green else Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 40.dp))
            }
        }
        chosenOffline?.let { id ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = true, onClick = null, enabled = false)
                Text("$id · offline (Ask stays on it until you pick another target)", color = Muted.copy(alpha = 0.7f), modifier = Modifier.padding(start = 8.dp))
            }
        }
        all.filter { !it.isAskProvider }.forEach { p ->
            Text("${p.title}: ${p.skills.joinToString("/")} only, not a chat backend", color = Muted, style = MaterialTheme.typography.bodySmall)
        }

        // Skills the user can ask for: only those a currently routable provider advertises.
        val offered = chat.filter { (state[it.id] ?: Availability.Unknown).routable }.flatMap { it.skills }.toSet()
        if (Skills.CODE in offered) {
            val v = Skills.VAULT
            val c = Skills.CODE
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Skills", color = Ink)
                listOf("Vault" to setOf(v), "Code" to setOf(c), "Both" to setOf(v, c)).forEach { (label, set) ->
                    FilterChip(selected = ask.skills == set, onClick = { store.update { it.copy(skills = set) } }, label = { Text(label) })
                }
            }
        } else if (ask.skills != setOf(Skills.VAULT)) {
            Text("Skills ${ask.skills.joinToString("/")} selected, but no available provider offers code.", color = Muted, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { store.update { it.copy(skills = setOf(Skills.VAULT)) } }) { Text("Use Vault only") }
        }
        ps.outdated.forEach { (d, v) ->
            Text("$d: caps outdated (v$v) — update needed", color = Ink, style = MaterialTheme.typography.bodySmall)
        }
        ps.errors.filterKeys { it !in ps.outdated }.forEach { (d, e) -> Text("$d caps: $e", color = Muted, style = MaterialTheme.typography.bodySmall) }
        Text("Caps, in order: live Zenoh vault/caps/<device>, last-known cache (stale), HTTP /caps or /health+/props, then devices.json or the derived https://<device>.$suffix URL.", color = Muted, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { com.vaulthome.app.devices.DevicesNav.show() }) { Text("Devices: status and power") }
    }
}

/**
 * Status line on an Ask providers row. A "Show caps JSON" icon appears only when this provider's
 * caps came from a live advertisement (Zenoh or HTTP /caps).
 */
@Composable
internal fun ProviderCapsStatusRow(
    detail: String,
    advertised: Boolean,
    statusColor: Color,
    onShowCaps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(start = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            detail,
            color = statusColor,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (advertised) {
            IconButton(onClick = onShowCaps, modifier = Modifier.size(40.dp)) {
                Icon(
                    CapsDataObjectIcon,
                    contentDescription = "Show caps JSON",
                    tint = Ink,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** Material Data Object icon, inlined so we don't pull in material-icons-extended. */
private val CapsDataObjectIcon: ImageVector = ImageVector.Builder(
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

