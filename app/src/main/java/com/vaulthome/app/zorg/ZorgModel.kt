package com.vaulthome.app.zorg

enum class ZorgStatus { Assimilated, Candidate, Retired, Unknown }

data class ZorgClass(val iri: String, val label: String) {
    val local: String get() = Z.local(iri)
}

data class ZorgService(
    val iri: String,
    val label: String,
    val types: List<ZorgClass>,
    val workerId: String?,
) {
    val id: String get() = Z.local(iri)
}

/** Device -> power controller -> board the controller runs on -> bridge that brings the board into Zenoh -> bridge host. */
data class ZorgPowerChain(
    val device: String,
    val controller: String,
    val controllerLabel: String?,
    val board: String,
    val boardId: String,
    val livelinessKey: String?,
    val bridge: String?,
    val bridgeHost: String?,
    val bridgeHostId: String?,
) {
    val controllerId: String get() = Z.local(controller)
    val bridgeId: String? get() = bridge?.let(Z::local)

    /** Bridge layout key for the board's queryables (`<key>/call/<tool>`): its liveliness key, or `devices/<boardId>`. */
    val callKey: String get() = livelinessKey?.takeIf { it.startsWith("devices/") } ?: "devices/$boardId"
}

data class ZorgMember(
    val iri: String,
    val id: String,
    val label: String,
    val natures: List<ZorgClass>,
    val roles: List<ZorgClass>,
    val status: ZorgStatus,
    val assimilatedOn: String?,
    val livelinessKeys: List<String>,
    val capabilities: List<String>,
    val vaultNotes: List<String>,
    val tailnet: String?,
    val bridgedBy: List<String>,
    val services: List<ZorgService> = emptyList(),
    /** How this member is powered (TowerX). */
    val power: ZorgPowerChain? = null,
    /** Devices this member's controllers switch (the TowerX power board). */
    val controls: List<ZorgPowerChain> = emptyList(),
) {
    val roleLocals: List<String> get() = roles.map { it.local }
    val nature: ZorgClass? get() = natures.firstOrNull()
}

data class ZorgModel(
    val members: List<ZorgMember>,
    val engine: String = "",
    val pinned: String = "",
    val overlaid: List<String> = emptyList(),
    val problem: String? = null,
) {
    fun member(id: String): ZorgMember? = members.find { it.id == id }
    fun byIri(iri: String): ZorgMember? = members.find { it.iri == iri }

    /** Every zorg:livelinessKey in the graph (watched by the event sync). */
    val livelinessKeys: List<String> get() = (members.flatMap { it.livelinessKeys } + members.mapNotNull { it.power?.livelinessKey }).distinct()

    /** Worker ids hosted on members (`vault/workers/<id>` tokens that are not new). */
    val workerIds: Set<String> get() = members.flatMap { m -> m.services.mapNotNull { it.workerId } }.toSet()

    companion object {
        val EMPTY = ZorgModel(emptyList())

        /** Roles in display order; a member is filed under the first it has. */
        val ROLE_ORDER = listOf("RouterHost", "HubHost", "WorkerHost", "ZMonitorHost", "ZorgBridge", "ZorgEdgeDevice", "ZorgClient", "ZorgPeer")

        fun build(engine: ZorgQueryEngine, pinned: String = "", overlaid: List<String> = emptyList()): ZorgModel {
            val axes = engine.select(ZorgQueries.CLASS_AXES).maps()
            val labels = HashMap<String, String>()
            fun label(iri: String, l: String?) { if (!l.isNullOrEmpty()) labels.merge(iri, l) { a, b -> minOf(a, b) } }
            axes.forEach { label(it.getValue("t"), it["label"]) }
            val axisOf = axes.groupBy({ it.getValue("t") }, { it.getValue("axis") }).mapValues { it.value.toSet() }

            val services = engine.select(ZorgQueries.SERVICES).maps()
            services.forEach { label(it.getValue("type"), it["typeLabel"]) }
            fun cls(iri: String) = ZorgClass(iri, labels[iri] ?: Z.local(iri))
            val servicesByHost = services.groupBy { it.getValue("host") }.mapValues { (_, rows) ->
                rows.groupBy { it.getValue("s") }.map { (s, r) ->
                    ZorgService(
                        iri = s,
                        label = r.mapNotNull { it["label"]?.ifEmpty { null } }.minOrNull() ?: Z.local(s),
                        types = r.map { it.getValue("type") }.distinct().sorted().map(::cls),
                        workerId = r.mapNotNull { it["workerId"]?.ifEmpty { null } }.minOrNull(),
                    )
                }.sortedWith(compareBy({ it.workerId != null }, { it.label }))
            }

            val facts = engine.select(ZorgQueries.MEMBER_FACTS).maps()
                .groupBy { it.getValue("m") }
                .mapValues { (_, rows) -> rows.groupBy({ it.getValue("p") }, { it.getValue("o") }).mapValues { it.value.distinct().sorted() } }

            val power = engine.select(ZorgQueries.POWER).maps().map {
                fun v(k: String) = it[k]?.ifEmpty { null }
                ZorgPowerChain(
                    device = it.getValue("device"), controller = it.getValue("controller"), controllerLabel = v("controllerLabel"),
                    board = it.getValue("board"), boardId = "", livelinessKey = v("key"), bridge = v("bridge"),
                    bridgeHost = v("bridgeHost"), bridgeHostId = null,
                )
            }.groupBy { it.device to it.controller }.map { (_, xs) -> xs.minWith(compareBy({ it.livelinessKey ?: "~" }, { it.bridge ?: "~" })) }

            fun idOf(iri: String): String = facts[iri]?.get(Z.DEVICE_ID)?.firstOrNull() ?: Z.local(iri)
            val chains = power.map { it.copy(boardId = idOf(it.board), bridgeHostId = it.bridgeHost?.let(::idOf)) }

            val members = facts.map { (iri, p) ->
                val types = p[Z.TYPE].orEmpty()
                val roles = types.filter { Z.MEMBER in axisOf[it].orEmpty() }
                    .sortedBy { ROLE_ORDER.indexOf(Z.local(it)).let { i -> if (i < 0) ROLE_ORDER.size else i } }.map(::cls)
                val natures = types.filter { t -> axisOf[t].orEmpty().any { it == Z.COMPUTING || it == Z.EMBEDDED } }.map(::cls)
                val status = when (p[Z.STATUS]?.firstOrNull()?.let(Z::local)) {
                    "Assimilated" -> ZorgStatus.Assimilated
                    "Candidate" -> ZorgStatus.Candidate
                    "Retired" -> ZorgStatus.Retired
                    else -> ZorgStatus.Unknown
                }
                ZorgMember(
                    iri = iri,
                    id = idOf(iri),
                    label = p[Z.LABEL]?.firstOrNull() ?: idOf(iri),
                    natures = natures,
                    roles = roles,
                    status = status,
                    assimilatedOn = p[Z.ASSIMILATED_ON]?.firstOrNull(),
                    livelinessKeys = p[Z.LIVELINESS_KEY].orEmpty(),
                    capabilities = p[Z.CAPABILITY].orEmpty().map(Z::local),
                    vaultNotes = p[Z.VAULT_NOTE].orEmpty(),
                    tailnet = p[Z.TAILNET]?.firstOrNull(),
                    bridgedBy = p[Z.BRIDGED_BY].orEmpty(),
                    services = servicesByHost[iri].orEmpty(),
                    power = chains.filter { it.device == iri }.minByOrNull { it.controller },
                    controls = chains.filter { it.board == iri }.sortedBy { it.device },
                )
            }.sortedBy { it.id }
            return ZorgModel(members, engine.label, pinned, overlaid)
        }
    }
}
