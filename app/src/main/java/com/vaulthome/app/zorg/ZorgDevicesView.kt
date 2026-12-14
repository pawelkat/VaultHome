package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.PowerDescriptor
import com.vaulthome.app.devices.RegDevice

/** One card: a graph member with its devices.json overrides applied (or synthesized when it has no entry). */
data class DeviceCard(
    val member: ZorgMember,
    /** The devices.json entry, or one synthesized from the member, for URL resolution, probes and caps. */
    val reg: RegDevice,
    val hasRegistryEntry: Boolean,
    val name: String,
    /** Power buttons, from the graph's power chain (rules from devices.json when it has them). */
    val power: PowerDescriptor?,
) {
    val id: String get() = member.id
}

data class DeviceSection(val key: String, val title: String, val cards: List<DeviceCard>, val candidates: Boolean = false)

/** Where a card's online/offline came from. */
data class LiveSource(val alive: Boolean?, val source: String?)

/** A live id (presence, liveliness token, worker token, caps document) or a devices.json entry that no member matches. */
data class NewInZorg(val id: String, val sources: List<String>, val alive: Boolean?, val name: String? = null)

/**
 * Pure Devices page logic over the Zorg model: grouping by role, devices.json overrides, power from the chain,
 * liveliness and "New in Zorg". Unit-tested; the screen only renders it.
 */
object ZorgDevicesView {
    val ROLE_TITLES = linkedMapOf(
        "RouterHost" to "Routers",
        "HubHost" to "Hub",
        "WorkerHost" to "Worker hosts",
        "ZMonitorHost" to "zMonitor hosts",
        "ZorgBridge" to "Bridges",
        "ZorgEdgeDevice" to "Edge devices",
        "ZorgClient" to "Clients",
        "ZorgPeer" to "Peers",
    )
    const val OTHER = "other"
    const val CANDIDATES = "candidates"
    const val RETIRED = "retired"

    val DEFAULT_ACTIONS = listOf("status", "on", "off")
    val DEFAULT_CONFIRM = listOf("off")

    /** devices.json kind for a member without an entry (DeviceUrls and probes read it). */
    fun kindOf(m: ZorgMember): String {
        val n = m.natures.map { it.local }
        return when {
            "MicrocontrollerBoard" in n -> RegDevice.KIND_POWER_BOARD
            n.any { it == "Phone" || it == "Watch" || it == "EReader" } -> RegDevice.KIND_PHONE
            "CloudHost" in n -> "cloud"
            n.any { it == "Laptop" || it == "Server" || it == "Workstation" || it == "Computer" } -> RegDevice.KIND_PC
            else -> "unknown"
        }
    }

    fun regFor(m: ZorgMember, registry: DeviceRegistry): RegDevice =
        registry.byId(m.id) ?: RegDevice(
            id = m.id, name = m.label, kind = kindOf(m),
            liveliness = m.livelinessKeys.firstOrNull(),
            via = m.bridgedBy.firstOrNull()?.let(Z::local),
        )

    /**
     * Power from the graph chain: the controller's board key, with devices.json's cooldown / confirm / hold rules when
     * the entry has a power descriptor. Without a chain, an entry's own descriptor still works (older devices.json).
     */
    fun powerFor(m: ZorgMember, reg: RegDevice?): PowerDescriptor? {
        val chain = m.power ?: return reg?.power
        val o = reg?.power
        return PowerDescriptor(
            controller = chain.boardId,
            key = chain.callKey,
            actions = o?.actions?.ifEmpty { null } ?: DEFAULT_ACTIONS,
            cooldownS = o?.cooldownS ?: 0,
            confirm = o?.confirm ?: DEFAULT_CONFIRM,
            forceOffHoldS = o?.forceOffHoldS ?: 0,
        )
    }

    fun card(m: ZorgMember, registry: DeviceRegistry): DeviceCard {
        val entry = registry.byId(m.id)
        return DeviceCard(m, regFor(m, registry), entry != null, entry?.name ?: m.label, powerFor(m, entry))
    }

    /** Section key: Candidates and Retired apart; otherwise the member's first role in [ZorgModel.ROLE_ORDER]. */
    fun sectionOf(m: ZorgMember): String = when (m.status) {
        ZorgStatus.Candidate -> CANDIDATES
        ZorgStatus.Retired -> RETIRED
        else -> m.roleLocals.firstOrNull { it in ROLE_TITLES } ?: OTHER
    }

    fun sections(model: ZorgModel, registry: DeviceRegistry): List<DeviceSection> {
        val order = registry.devices.mapIndexed { i, d -> d.id to i }.toMap()
        val hidden = registry.devices.filter { it.hidden }.map { it.id }.toSet()
        val cards = model.members.filter { it.id !in hidden }.map { card(it, registry) }
            .sortedWith(compareBy<DeviceCard>({ order[it.id] ?: Int.MAX_VALUE }, { it.name.lowercase() }))
        val by = cards.groupBy { sectionOf(it.member) }
        val keys = ROLE_TITLES.keys + OTHER + CANDIDATES + RETIRED
        return keys.mapNotNull { k ->
            val cs = by[k] ?: return@mapNotNull null
            val title = ROLE_TITLES[k] ?: when (k) {
                CANDIDATES -> "Candidates (not yet assimilated)"
                RETIRED -> "Retired"
                else -> "Other members"
            }
            DeviceSection(k, title, cs, candidates = k == CANDIDATES)
        }
    }

    /**
     * Online state of a card: this phone is online; else any of its liveliness keys (graph zorg:livelinessKey or
     * devices.json liveliness); else its `vault/presence/<id>`. `null` alive = no token known (the page then uses /health).
     */
    fun liveSource(card: DeviceCard, selfId: String, liveliness: (String) -> Boolean?, presence: (String) -> Boolean?): LiveSource {
        if (selfId.isNotBlank() && card.id == selfId) return LiveSource(true, "this phone")
        val keys = (card.member.livelinessKeys + listOfNotNull(card.reg.liveliness)).distinct()
        if (keys.isNotEmpty()) {
            val vals = keys.map { it to liveliness(it) }
            vals.firstOrNull { it.second == true }?.let { return LiveSource(true, "liveliness " + it.first) }
            vals.firstOrNull { it.second == false }?.let { return LiveSource(false, "liveliness " + it.first) }
            return LiveSource(null, "liveliness " + keys.first())
        }
        return LiveSource(presence(card.reg.presenceId), "presence vault/presence/" + card.reg.presenceId)
    }

    const val PRESENCE_PREFIX = "vault/presence/"
    const val WORKERS_PREFIX = "vault/workers/"
    const val DEVICES_PREFIX = "devices/"
    const val HUB_SUFFIX = "-hub"

    /**
     * Live ids no member explains:
     * - presence ids (`vault/presence/<id>`) that are no member's deviceId (or a devices.json presence override of one);
     * - liveliness keys that are no member's zorg:livelinessKey and whose `devices/<id>` is no member;
     * - worker tokens `vault/workers/<id>` whose id no hosted worker (vault:workerId) or zorg agent has;
     * - caps documents `<id>` / `<id>-hub` whose id is no member;
     * - devices.json entries (not hidden) whose id is no member, so an older file keeps showing its devices.
     */
    fun newInZorg(
        model: ZorgModel,
        registry: DeviceRegistry,
        presence: Map<String, Boolean>,
        liveliness: Map<String, Boolean>,
        capsIds: Collection<String>,
    ): List<NewInZorg> {
        val memberIds = model.members.map { it.id }.toSet()
        val agentIds = model.agentIds
        val hidden = registry.devices.filter { it.hidden }.map { it.id }.toSet()
        val presenceIds = memberIds + registry.devices.filter { it.id in memberIds }.map { it.presenceId } + hidden
        val knownKeys = (model.livelinessKeys + registry.devices.filter { it.id in memberIds || it.hidden }.mapNotNull { it.liveliness }).toSet()
        // Agents are not devices: their ids and worker ids are known, so they never show as new or candidate devices.
        val known = memberIds + hidden + agentIds
        val found = LinkedHashMap<String, MutableList<Pair<String, Boolean?>>>()
        fun add(id: String, source: String, alive: Boolean?) { found.getOrPut(id) { ArrayList() } += source to alive }

        registry.devices.filter { it.id !in memberIds && !it.hidden && it.id !in agentIds }.forEach { add(it.id, "devices.json", null) }
        presence.forEach { (id, alive) -> if (id.isNotBlank() && id !in presenceIds && id !in agentIds) add(id, "presence", alive) }
        liveliness.forEach { (key, alive) ->
            when {
                key.startsWith(PRESENCE_PREFIX) -> Unit // ProviderMonitor's presence map covers these
                key.startsWith(WORKERS_PREFIX) -> {
                    val w = key.removePrefix(WORKERS_PREFIX).substringBefore('/')
                    if (w.isNotBlank() && w !in model.workerIds) add(w, "worker token $key", alive)
                }
                key in knownKeys -> Unit
                else -> {
                    val id = if (key.startsWith(DEVICES_PREFIX)) key.removePrefix(DEVICES_PREFIX).substringBefore('/') else key
                    if (id !in known) add(id, "liveliness $key", alive)
                }
            }
        }
        capsIds.forEach { c ->
            val id = c.removeSuffix(HUB_SUFFIX)
            if (id.isNotBlank() && id !in known) add(id, "caps", null)
        }
        return found.map { (id, xs) ->
            val alive = when {
                xs.any { it.second == true } -> true
                xs.any { it.second == false } -> false
                else -> null
            }
            NewInZorg(id, xs.map { it.first }.distinct(), alive, registry.byId(id)?.name)
        }
    }
}
