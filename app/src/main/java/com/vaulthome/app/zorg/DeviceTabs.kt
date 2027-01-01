package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceRegistry

enum class DeviceType(val title: String) {
    Phones("Phones"),
    Computers("Computers"),
    Watches("Watches"),
    EReaders("E-readers"),
    Cameras("Cameras"),
    Embedded("Embedded devices"),
    Routers("Routers & hubs"),
    Workers("Workers"),
    Bridges("Bridges"),
    Other("Other"),
}

data class DeviceTab(
    val key: String,
    val title: String,
    val cards: List<DeviceCard>,
    val newcomers: List<NewInZorg> = emptyList(),
) {
    val count: Int get() = cards.size + newcomers.size
    val label: String get() = "$title $count"
    fun isAll() = key == DeviceTabs.ALL
}

/** Devices page tabs: every visible device and "New in Zorg" entry is in exactly one type tab. */
object DeviceTabs {
    const val ALL = "all"

    private val natures = linkedMapOf(
        "Phone" to DeviceType.Phones,
        "Computer" to DeviceType.Computers,
        "Laptop" to DeviceType.Computers,
        "Server" to DeviceType.Computers,
        "Workstation" to DeviceType.Computers,
        "CloudHost" to DeviceType.Computers,
        "Watch" to DeviceType.Watches,
        "EReader" to DeviceType.EReaders,
        "Camera" to DeviceType.Cameras,
        "MicrocontrollerBoard" to DeviceType.Embedded,
        "EmbeddedDevice" to DeviceType.Embedded,
    )

    private fun registryType(kind: String?): DeviceType? = when (kind?.trim()?.lowercase()) {
        "phone" -> DeviceType.Phones
        "pc", "computer", "laptop", "server", "cloud" -> DeviceType.Computers
        "watch" -> DeviceType.Watches
        "ereader", "e-reader" -> DeviceType.EReaders
        "camera" -> DeviceType.Cameras
        "power-board", "esp32", "embedded" -> DeviceType.Embedded
        "router", "hub" -> DeviceType.Routers
        "worker" -> DeviceType.Workers
        "bridge" -> DeviceType.Bridges
        else -> null
    }

    /**
     * What the device is (ontology nature) wins. Without a nature: the devices.json kind, then the Zorg role.
     * A device whose declared types are all unknown goes to [DeviceType.Other].
     */
    fun typeOf(card: DeviceCard): DeviceType {
        val m = card.member
        if (m.natures.isNotEmpty()) {
            val have = m.natures.map { it.local }.toSet()
            return natures.entries.firstOrNull { it.key in have }?.value ?: DeviceType.Other
        }
        if (card.hasRegistryEntry) registryType(card.reg.kind)?.let { return it }
        for (role in m.roleLocals) {
            when (role) {
                "RouterHost", "HubHost" -> return DeviceType.Routers
                "WorkerHost" -> return DeviceType.Workers
                "ZorgBridge" -> return DeviceType.Bridges
            }
        }
        return DeviceType.Other
    }

    fun typeOf(n: NewInZorg, registry: DeviceRegistry): DeviceType {
        registryType(registry.byId(n.id)?.kind)?.let { return it }
        if (n.sources.any { it.startsWith("worker token ") }) return DeviceType.Workers
        return DeviceType.Other
    }

    fun build(cards: List<DeviceCard>, newcomers: List<NewInZorg>, registry: DeviceRegistry): List<DeviceTab> {
        val byCard = cards.groupBy { typeOf(it) }
        val byNew = newcomers.groupBy { typeOf(it, registry) }
        val tabs = DeviceType.entries.mapNotNull { t ->
            val cs = byCard[t].orEmpty()
            val ns = byNew[t].orEmpty()
            if (cs.isEmpty() && ns.isEmpty()) null else DeviceTab(t.name, t.title, cs, ns)
        }
        return listOf(DeviceTab(ALL, "All", cards, newcomers)) + tabs
    }

    /** Index of the remembered tab; All when that type no longer exists. */
    fun indexOf(tabs: List<DeviceTab>, key: String): Int = tabs.indexOfFirst { it.key == key }.coerceAtLeast(0)
}
