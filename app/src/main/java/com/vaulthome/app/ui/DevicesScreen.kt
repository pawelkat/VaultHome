package com.vaulthome.app.ui
import com.vaulthome.app.zorg.NewInZorg
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.vaulthome.app.zorg.DeviceTabs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.style.TextOverflow
import com.vaulthome.app.devices.CardSection
import com.vaulthome.app.devices.DeviceCardDetails
import com.vaulthome.app.devices.StatusTone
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
import com.vaulthome.app.zorg.ZorgCardExtras
import com.vaulthome.app.zorg.ZorgDevicesView
import com.vaulthome.app.zorg.ZorgLiveliness
import com.vaulthome.app.zorg.ZorgModel
import com.vaulthome.app.zorg.ZorgStatus
import com.vaulthome.app.zorg.Z
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Amber = Color(0xFFE0A84A)
private val LocalCardDetailsOpen = staticCompositionLocalOf { true }

/**
 * Devices page. The members come from the Zorg ontology bundled with the app (vault-ontology at the commit in
 * `assets/ontology/PINNED`): every zorg:ZorgMember, grouped by role, with its nature, assimilation status, hosted
 * services and workers, and the power chain (device -> controller -> board -> bridge). `devices.json` only overrides
 * names, order, hidden and power rules. Status uses Zenoh liveliness (each member's zorg:livelinessKey), presence and
 * the chat proxy `/health`; ids that are live but in no member show under "New in Zorg".
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    // Section expand/collapse choices live in SectionToggles for the app session.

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
    // New-in-Zorg devices are not cards, but a beacon there may publish cameras and streams.
    val newcomerIds = newcomers.filter { "presence" in it.sources || "liveliness" in it.sources || "caps" in it.sources }
        .map { it.id }.filterNot { it.endsWith(ProviderMonitor.HUB_SUFFIX) }.distinct()
    LaunchedEffect(newcomerIds, ps.session) {
        if (newcomerIds.isEmpty()) return@LaunchedEffect
        while (true) {
            withContext(Dispatchers.IO) { newcomerIds.forEach { ProviderMonitor.refresh(it) } }
            delay(15_000)
        }
    }

    val cameraCatalog = rememberCameraCatalog(ps.evidence, ps.alive, model.members, registry.devices)
    val alreadyPolled = (
        (cards.map { it.reg } + registryOnly).filterNot { it.isPowerBoard }.map { it.id } + newcomerIds
    ).toSet()
    val cameraHosts = cameraCatalog.queryDevices.filterNot { it in alreadyPolled }
    LaunchedEffect(cameraHosts, ps.session) {
        if (cameraHosts.isEmpty() || !ps.session) return@LaunchedEffect
        while (true) {
            withContext(Dispatchers.IO) { cameraHosts.forEach { ProviderMonitor.refresh(it) } }
            delay(15_000)
        }
    }
    val tabs = remember(sections, newcomers, registry, cameraCatalog.cameras, cameraCatalog.deviceTypes, cameraCatalog.hierarchy) {
        DeviceTabs.build(
            cards, newcomers, registry,
            cameras = cameraCatalog.cameras,
            hierarchy = cameraCatalog.hierarchy,
            deviceTypes = cameraCatalog.deviceTypes,
        )
    }
    var selectedTab by rememberSaveable { mutableStateOf(DeviceTabs.ALL) }
    val selectedIndex = DeviceTabs.indexOf(tabs, selectedTab)
    // Forget a tab only when the loaded graph no longer has that type (not during the initial empty load).
    LaunchedEffect(tabs, model) {
        if (tabs.size > 1 && tabs.none { it.key == selectedTab }) selectedTab = DeviceTabs.ALL
    }

    val memberCard: @Composable (DeviceCard) -> Unit = { card ->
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
    val newcomersBlock: @Composable (List<NewInZorg>) -> Unit = { list ->
        if (list.isNotEmpty()) {
            HorizontalDivider()
            Text("New in Zorg", style = MaterialTheme.typography.titleSmall, color = Amber)
            Small("Live or listed ids that match no zorg:ZorgMember or zorg:ZorgAgent in the ontology. Add an instance in vault-ontology to assimilate them.")
            list.forEach { n ->
                val state = when (n.alive) { true -> "online"; false -> "offline"; null -> "seen" }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text((n.name?.let { "$it (${n.id})" } ?: n.id), style = MaterialTheme.typography.titleMedium, color = if (n.alive == true) Ink else Muted)
                    Text(state + " · " + n.sources.joinToString(" · "), color = toneColor(if (n.alive == true) StatusTone.Good else StatusTone.Neutral), style = MaterialTheme.typography.bodySmall)
                    val cameras = DeviceCameraCaps(listOf(n.id), ps.evidence, model.members, registry.devices)
                    if (!cameras.isEmpty) {
                        val cameraKey = "${n.id}/new-camera-details"
                        val open = SectionToggles.manual[cameraKey] ?: false
                        Text(
                            (if (open) "Hide cameras & streams · " else "Show cameras & streams · ") + cameras.summary(),
                            color = Ink, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.fillMaxWidth().clickable { SectionToggles.manual[cameraKey] = !open }.padding(vertical = 6.dp),
                        )
                        if (open) CapsCameraSection(cameras, showHeading = false)
                    }
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(start = 12.dp, end = 12.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackArrow(onBack)
            Text("Devices", style = MaterialTheme.typography.titleLarge, color = Ink)
        }
        var summaryOpen by rememberSaveable { mutableStateOf(false) }
        Text(
            zorgLine(model), color = Muted, style = MaterialTheme.typography.bodySmall,
            maxLines = if (summaryOpen) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clickable(onClickLabel = if (summaryOpen) "Collapse Zorg summary" else "Expand Zorg summary") { summaryOpen = !summaryOpen },
        )
        model.problem?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }
        if (!ps.session) Small("Event sync is off: no Zenoh presence or liveliness. Status comes from /health probes only and power is unavailable.")

        PrimaryScrollableTabRow(
            selectedTabIndex = selectedIndex,
            containerColor = androidx.compose.ui.graphics.Color.Black,
            contentColor = Ink,
            edgePadding = 0.dp,
        ) {
            tabs.forEachIndexed { i, tab ->
                Tab(
                    selected = i == selectedIndex,
                    onClick = { selectedTab = tab.key },
                    selectedContentColor = Ink,
                    unselectedContentColor = Muted,
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                DeviceTabIcons.forClass(tab.classIri),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(tab.label, maxLines = 1)
                        }
                    },
                )
            }
        }

        val tab = tabs[selectedIndex]
        key(tab.key) {
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (tab.cameras != null) {
                    CamerasTabContent(
                        tab.cameras,
                        loading = cameraCatalog.loading,
                        empty = tab.cards.isEmpty() && tab.newcomers.isEmpty(),
                    )
                    if (tab.cards.isNotEmpty() || tab.newcomers.isNotEmpty()) {
                        Text(
                            "Camera and hosting devices",
                            color = Ink,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    tab.cards.forEach { card -> key(card.id) { memberCard(card) } }
                } else if (tab.isAll()) {
                    sections.forEach { section ->
                        Text(
                            section.title, style = MaterialTheme.typography.titleSmall,
                            color = if (section.candidates) Amber else Ink,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        section.cards.forEach { card -> key(card.id) { memberCard(card) } }
                    }
                } else {
                    tab.cards.forEach { card -> key(card.id) { memberCard(card) } }
                }
                newcomersBlock(tab.newcomers)
                HorizontalDivider()
                Small(
                    "Overrides: devices.json (" + loaded.source.label + ")" + (loaded.problem?.let { " · $it" } ?: "") +
                        ". Names, order, hidden and power rules come from app_settings/VaultEvents/devices.json in the vault.",
                )
            }
        }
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
    if (model.agents.isNotEmpty()) append(", ${model.agents.size} agents")
    model.driftSource?.let { append(" · drift: ${model.drift.size} findings from $it") }
    model.driftProblem?.let { append(" · $it") }
    if (model.engine.isNotBlank()) append(" · ${model.engine}")
    if (model.pinned.isNotBlank()) append(" · vault-ontology ${model.pinned.take(7)}")
    if (model.overlaid.isNotEmpty()) append(" · vault overlay: ${model.overlaid.joinToString()}")
}

/**
 * Manual section toggles per "card/section", kept for the app session (survives leaving the page), not persisted.
 * Absent = no manual choice, so the section follows its problem state (expanded when it has a problem).
 */
internal object SectionToggles {
    val manual = mutableStateMapOf<String, Boolean>()
}

@Composable
private fun Small(text: String, color: Color = Muted) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)

/** Camera details open together with the card's Details toggle, and can be folded away independently. */
@Composable
private fun DeviceCameraDetails(cardId: String, cameras: com.vaulthome.app.caps.CameraCaps) {
    val key = "${cardId}/${CardSection.Cameras.name}"
    val open = SectionToggles.manual[key] ?: true
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { SectionToggles.manual[key] = !open }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = (if (open) "Collapse " else "Expand ") + CardSection.Cameras.title,
                tint = Muted, modifier = Modifier.size(18.dp),
            )
            Text(CardSection.Cameras.title, color = Ink, style = MaterialTheme.typography.labelMedium)
            Text(
                cameras.summary(), color = Muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        if (open) CapsCameraSection(cameras, showHeading = false)
    }
}

/** A collapsed-by-default detail section: chevron, title, one-line summary (and "problem" when it has one). */
@Composable
private fun CollapsibleSection(
    cardId: String,
    section: CardSection,
    summary: String,
    problem: Boolean,
    content: @Composable () -> Unit,
) {
    // A compact card hides healthy detail sections until its Details toggle is opened; problems stay visible.
    if (!LocalCardDetailsOpen.current && !problem) return
    val key = "$cardId/${section.name}"
    val open = DeviceCardDetails.expanded(SectionToggles.manual[key], problem)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { SectionToggles.manual[key] = !open }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = (if (open) "Collapse " else "Expand ") + section.title,
                tint = Muted, modifier = Modifier.size(18.dp),
            )
            Text(section.title, color = if (problem) StatusRed else Ink, style = MaterialTheme.typography.labelMedium)
            Text(
                summary + if (problem) " · problem" else "",
                color = if (problem) StatusRed else Muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
        if (open) Column(Modifier.padding(start = 22.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
    }
}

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
    val assimilated = m.status == ZorgStatus.Assimilated
    val ink = if (live == Live.Online) Ink else Muted.copy(alpha = 0.7f)
    fun nameOf(iri: String): String = model.byIri(iri)?.let { mm -> registry.firstOrNull { it.id == mm.id }?.name ?: mm.label } ?: Z.local(iri)
    fun serviceLabel(iri: String): String = model.members.flatMap { it.services }.firstOrNull { it.iri == iri }?.label ?: Z.local(iri)
    fun tokenWord(k: String) = when (tokens(k)) { true -> "alive"; false -> "gone"; null -> "not seen" }

    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF121212), RoundedCornerShape(10.dp))
            .border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Header, always visible: name, role/type, online state and assimilation status.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(card.name, style = MaterialTheme.typography.titleSmall, color = ink, modifier = Modifier.weight(1f, fill = false))
            if (m.status == ZorgStatus.Candidate) Text("CANDIDATE", color = Amber, style = MaterialTheme.typography.labelSmall)
            if (model.isStale(m)) Text("STALE", color = StatusRed, style = MaterialTheme.typography.labelSmall)
        }
        val resolved = if (card.hasRegistryEntry && (com.vaulthome.app.ask.DeviceUrls.isChatHost(d) || d.kind == RegDevice.KIND_PC))
            com.vaulthome.app.ask.DeviceUrls.resolve(d.id, suffix, d) else null
        val healthBad = resolved != null && health != null && !health.ok
        val status = buildList {
            add(live.label)
            add("last seen " + LastSeen.text(seenAt, now, live))
            liveSource?.let { add(it) }
            if (healthBad) add(health!!.detail.take(80))
        }.joinToString(" · ")
        Text(status, color = if (healthBad && live != Live.Online) StatusRed else toneColor(DeviceCardDetails.tone(live, assimilated)), style = MaterialTheme.typography.bodySmall)
        val assimilation = when (m.status) {
            ZorgStatus.Assimilated -> "Assimilated" + (m.assimilatedOn?.let { " on $it" } ?: "")
            ZorgStatus.Candidate -> "Candidate: not yet assimilated"
            ZorgStatus.Retired -> "Retired" + (m.assimilatedOn?.let { " (assimilated on $it)" } ?: "")
            ZorgStatus.Unknown -> "Assimilation status not set"
        }
        val metadata = buildAnnotatedString {
            val kind = listOfNotNull(m.nature?.label, m.roles.joinToString(" · ") { it.label }.ifBlank { null }).joinToString(" · ")
            append(kind)
            if (kind.isNotEmpty()) append(" · ")
            withStyle(SpanStyle(color = if (m.status == ZorgStatus.Candidate) Amber else Muted)) { append(assimilation) }
            if (m.capabilities.isNotEmpty()) append(" · Capabilities  " + m.capabilities.joinToString())
        }
        Text(metadata, color = Muted, style = MaterialTheme.typography.bodySmall)

        val detailsKey = "${card.id}/all-details"
        val detailsOpen = SectionToggles.manual[detailsKey] ?: false
        Row(
            Modifier.fillMaxWidth().clickable { SectionToggles.manual[detailsKey] = !detailsOpen }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                if (detailsOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null, tint = Muted, modifier = Modifier.size(18.dp),
            )
            Text(if (detailsOpen) "Hide details" else "Show details", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        CompositionLocalProvider(LocalCardDetailsOpen provides detailsOpen) {
            // Vault sync.
            if (!d.isPowerBoard) {
                val devEv = evidence[d.id]
                val summary = devEv?.let { remember(it.rawJson) { DeviceSyncSummary.of(parser.parse(it.rawJson)) } }
                val hubEv = evidence[d.id + ProviderMonitor.HUB_SUFFIX]
                val hubSummary = hubEv?.let { remember(it.rawJson) { DeviceSyncSummary.of(parser.parse(it.rawJson)) } }
                if (devEv != null && summary != null && (summary.status.isNotEmpty() || hubSummary?.status?.isNotEmpty() == true)) {
                    CollapsibleSection(
                        card.id, CardSection.Sync, DeviceCardDetails.syncSummaryLine(summary, hubSummary, now),
                        DeviceCardDetails.syncProblem(summary, hubSummary, now),
                    ) { DeviceSyncBlock(summary, hubSummary, now, showSoftware = false) }
                }
                // Cameras and streams served or proxied here, or published by another device for this camera.
                if (detailsOpen) {
                    val cameraDevices = listOf(d.id, m.id, m.iri).distinct()
                    val cameras = DeviceCameraCaps(cameraDevices, evidence, model.members, registry)
                    if (!cameras.isEmpty) DeviceCameraDetails(card.id, cameras)
                }

                // Caps & software.
                val software = ((summary?.software ?: emptyList()) + (hubSummary?.software ?: emptyList())).distinctBy { it.name to it.version }
                val capsEv = ProviderMonitor.evidenceFor(d.id, registry)
                val capsLine = if (capsEv != null) "${CapsJson.sourceLabel(capsEv)} · ${CapsAge.line(capsEv.source, capsEv.atMs, capsEv.stale, now)}" else "no caps yet"
                CollapsibleSection(
                    card.id, CardSection.Caps, DeviceCardDetails.capsSummaryLine(software, capsLine, if (resolved != null) health else null),
                    DeviceCardDetails.capsProblem(capsEv, if (resolved != null) health else null),
                ) {
                    if (devEv != null && summary != null) DeviceSyncBlock(summary, hubSummary, now, showStatus = false)
                    DeviceCapsActionRow(capsLine, onShowCaps = { CapsViewer.show(d.id) })
                }
            }

            // Services & workers.
            if (m.services.isNotEmpty() || m.bridgedBy.isNotEmpty() || m.controls.isNotEmpty()) {
                val workers = m.services.count { it.workerId != null }
                val line = listOfNotNull(
                    (m.services.size - workers).takeIf { it > 0 }?.let { "$it services" },
                    workers.takeIf { it > 0 }?.let { "$it workers" },
                    m.bridgedBy.takeIf { it.isNotEmpty() }?.let { "bridged by " + it.joinToString { b -> serviceLabel(b) } },
                ).joinToString(" · ").ifBlank { m.controls.joinToString { "controls " + nameOf(it.device) } }
                CollapsibleSection(card.id, CardSection.Services, line, problem = false) {
                    m.services.forEach { s ->
                        val kind = s.types.joinToString(", ") { it.label }
                        Small("hosts  ${s.label}" + (if (kind.isNotBlank() && kind != s.label) " · $kind" else "") + (s.workerId?.let { " · worker $it" } ?: ""))
                    }
                    m.bridgedBy.forEach { b ->
                        val host = model.members.firstOrNull { mm -> mm.services.any { it.iri == b } }
                        Small("bridged by  ${serviceLabel(b)}" + (host?.let { " on ${nameOf(it.iri)}" } ?: ""))
                    }
                    m.controls.forEach { c -> Small("controls  ${nameOf(c.device)} via ${c.controllerLabel ?: c.controllerId}") }
                }
            }

            // Agents: every zorg:ZorgAgent hosted here, offline ones included; liveliness only colours them.
            val agentRows = ZorgCardExtras.agentRows(model, m, tokens)
            if (agentRows.isNotEmpty()) {
                CollapsibleSection(card.id, CardSection.Agents, ZorgCardExtras.agentsSummary(agentRows), ZorgCardExtras.agentsProblem(agentRows)) {
                    agentRows.forEach { r -> Text(r.text, color = toneColor(r.tone), style = MaterialTheme.typography.bodySmall) }
                }
            }

            // Connections: endpoints, keys, note.
            val keys = (m.livelinessKeys + listOfNotNull(d.liveliness)).distinct()
            val extraEndpoints = d.endpoints.filter { (k, _) -> k != "lan" && k != "tailnet" }
            if (resolved != null || extraEndpoints.isNotEmpty() || m.tailnet != null || keys.isNotEmpty() || d.note != null) {
                val keyGone = keys.any { tokens(it) == false }
                val line = listOfNotNull(
                    keys.firstOrNull()?.let { "$it " + tokenWord(it) },
                    resolved?.primary ?: m.tailnet,
                    d.endpoints["lan"]?.let { "lan $it" },
                ).joinToString(" · ").ifBlank { d.note ?: "" }
                CollapsibleSection(card.id, CardSection.Connections, line, problem = keyGone && assimilated) {
                    resolved?.let { r ->
                        Small("chat proxy  ${r.primary}" + if (r.source == com.vaulthome.app.ask.UrlSource.Derived) " (derived)" else " (${r.source.name.lowercase()})")
                        r.lan?.let { Small("lan  $it") }
                    }
                    extraEndpoints.forEach { (k, v) -> Small("$k  $v") }
                    m.tailnet?.let { Small("tailnet  $it") }
                    keys.forEach { k ->
                        Text("Zenoh  $k  " + tokenWord(k), color = toneColor(DeviceCardDetails.tokenTone(tokens(k), assimilated)), style = MaterialTheme.typography.bodySmall)
                    }
                    d.note?.let { Small(it) }
                }
            }

            // Control: zorg:ControlPaths to and from this member (credential names only), Maintenance agents here.
            if (ZorgCardExtras.hasControl(model, m)) {
                val nameFn: (String) -> String = { nameOf(it) }
                CollapsibleSection(card.id, CardSection.Control, ZorgCardExtras.controlSummary(model, m, nameFn), problem = false) {
                    ZorgCardExtras.controlLines(model, m, nameFn).forEach { l -> Small(l.text, if (l.planned) Muted.copy(alpha = 0.7f) else Ink) }
                }
            }

        }

        // Power: board state and buttons stay visible; the chain detail is collapsible.
        val chain = m.power
        card.power?.let { p ->
            val boardAlive = PowerUi.controllerAlive(p, tokens)
            val boardWord = when (boardAlive) { true -> "online"; false -> "offline"; null -> "unknown" }
            Text(
                "Power board " + (chain?.boardId ?: p.controller) + ": $boardWord",
                color = toneColor(DeviceCardDetails.boardTone(boardAlive)), style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PowerUi.buttons(p).forEach { a ->
                    OutlinedButton(enabled = PowerUi.enabled(p, busy, tokens), onClick = { onPower(p, a) }) { Text(PowerUi.label(a)) }
                }
            }
            lastReply?.takeIf { it.isNotBlank() }?.let { Small(it, toneColor(DeviceCardDetails.replyTone(it))) }
            val via = if (chain != null) {
                buildString {
                    append(chain.controllerLabel ?: chain.controllerId)
                    append(" → ").append(nameOf(chain.board))
                    chain.livelinessKey?.let { append(" ($it)") }
                    chain.bridge?.let { b -> append(" → ").append(serviceLabel(b)); chain.bridgeHost?.let { append(" on ").append(nameOf(it)) } }
                }
            } else registry.firstOrNull { it.id == p.controller }?.name ?: p.controller
            CompositionLocalProvider(LocalCardDetailsOpen provides detailsOpen) {
                CollapsibleSection(card.id, CardSection.Power, "$via · board $boardWord", problem = boardAlive == false) {
                    Small("Power via $via")
                    chain?.livelinessKey?.let { k ->
                        Text("Zenoh  $k  " + tokenWord(k), color = toneColor(DeviceCardDetails.boardTone(tokens(k))), style = MaterialTheme.typography.bodySmall)
                    }
                    PowerUi.cooldownNote(p)?.let { Small(it) }
                }
            }
        }

        CompositionLocalProvider(LocalCardDetailsOpen provides detailsOpen) {
            // Drift: findings from the vault's Ontology/findings/zorg-drift.ttl for this member and its agents.
            val driftRows = ZorgCardExtras.driftRows(model, m)
            if (driftRows.isNotEmpty()) {
                CollapsibleSection(card.id, CardSection.Drift, ZorgCardExtras.driftSummary(driftRows), problem = driftRows.any { it.finding.stale }) {
                    driftRows.forEach { r ->
                        Text(r.title, color = toneColor(r.tone), style = MaterialTheme.typography.bodySmall)
                        r.details.forEach { Small("   " + it) }
                    }
                }
            }
        }
    }
}
