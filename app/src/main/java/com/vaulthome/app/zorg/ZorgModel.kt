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
    /** All rdf:type IRIs, used to derive Devices tabs from the ontology hierarchy. */
    val types: List<String> = emptyList(),
) {
    val roleLocals: List<String> get() = roles.map { it.local }
    val nature: ZorgClass? get() = natures.firstOrNull()
}

enum class AgentKind(val label: String) { Intelligent("Intelligent agent"), Tool("Tool worker"), Other("Agent") }

/** A zorg:ZorgAgent (IntelligentAgent or ToolWorker): a software actor hosted on a member, called through its worker. */
data class ZorgAgent(
    val iri: String,
    val label: String,
    val kind: AgentKind,
    val host: String?,
    val workerIri: String?,
    /** The worker's vault:workerId, else the id in `vault/workers/<id>` liveliness, else the worker IRI minus `worker-`. */
    val workerId: String?,
    val status: ZorgStatus,
    val assimilatedOn: String?,
    val livelinessKeys: List<String>,
    val capabilities: List<String>,
    val implementedBy: String?,
) {
    val id: String get() = Z.local(iri)
    val hasMaintenance: Boolean get() = "Maintenance" in capabilities

    /** Tokens that tell whether it is up: its zorg:livelinessKey, then the worker token `vault/workers/<workerId>`. */
    val tokenKeys: List<String> get() = (livelinessKeys + listOfNotNull(workerId?.let { ZorgDevicesView.WORKERS_PREFIX + it })).distinct()
}

/** A zorg:ControlPath: host [from] reaches [target] over [via] and may do [grants]. Credentials are names only. */
data class ZorgControlPath(
    val iri: String,
    val label: String?,
    val from: String,
    val target: String,
    val via: String,
    val grants: List<String>,
    val credentialRef: String?,
    val accessEndpoint: String?,
) {
    val viaLocal: String get() = Z.local(via)
    val grantLocals: List<String> get() = grants.map(Z::local)

    /** No planned flag in the ontology: a path is planned when its label says so ("... (planned)"). */
    val planned: Boolean get() = label?.contains("planned", ignoreCase = true) == true

    /** What the card shows of the credential: a key file's name (`~/.ssh/id_ed25519` -> `id_ed25519`) or a short fingerprint. */
    val credentialName: String? get() = credentialRef?.trim()?.ifEmpty { null }?.let { c ->
        if (c.startsWith("SHA256:")) c.take(19) + if (c.length > 19) "…" else "" else c.substringAfterLast('/').substringAfterLast('\\')
    }

    /** The endpoint without any user password (shapes reject one; dropped here too, to be safe). */
    val endpointShown: String? get() = accessEndpoint?.let { e ->
        Regex("^([a-z][a-z0-9+.-]*://)([^/@:]+):[^/@]*@").replace(e) { it.groupValues[1] + it.groupValues[2] + "@" }
    }
}

enum class DriftState { Current, Behind, Diverged, Unknown }

/** A zorg:DriftFinding from the vault's findings file. */
data class ZorgDriftFinding(
    val iri: String,
    val label: String?,
    val target: String,
    val subject: String?,
    val subjectLabel: String?,
    val observed: String?,
    val expected: String?,
    val detectedAt: String?,
    val state: DriftState,
    /** True when the file has no zorg:driftState and [state] was read from the label / recommendation text. */
    val stateInferred: Boolean,
    val commitsBehind: Int?,
    /** The IRI as written: an agent (vid:agent-…) or the worker it runs as (vid:worker-…). */
    val recommendedAgent: String?,
    val recommendation: String?,
) {
    val stale: Boolean get() = state == DriftState.Behind || state == DriftState.Diverged
    val subjectName: String get() = subjectLabel ?: subject?.let(Z::local) ?: "?"
}

data class ZorgModel(
    val members: List<ZorgMember>,
    val engine: String = "",
    val pinned: String = "",
    val overlaid: List<String> = emptyList(),
    val problem: String? = null,
    val agents: List<ZorgAgent> = emptyList(),
    val controlPaths: List<ZorgControlPath> = emptyList(),
    /** zorg:controllableBy shortcuts: target -> hosts. */
    val controllableBy: Map<String, List<String>> = emptyMap(),
    val drift: List<ZorgDriftFinding> = emptyList(),
    /** The vault file the findings came from; null when it is missing (no drift section then). */
    val driftSource: String? = null,
    /** The findings file exists but could not be used. */
    val driftProblem: String? = null,
) {
    fun member(id: String): ZorgMember? = members.find { it.id == id }
    fun byIri(iri: String): ZorgMember? = members.find { it.iri == iri }

    fun agentsOn(hostIri: String): List<ZorgAgent> = agents.filter { it.host == hostIri }

    /** The agent for an agent IRI or for the worker IRI it runs as (zorg:runsAsWorker). */
    fun agentFor(iri: String): ZorgAgent? = agents.find { it.iri == iri } ?: agents.find { it.workerIri == iri }

    fun pathsTo(iri: String): List<ZorgControlPath> = controlPaths.filter { it.target == iri }
    fun pathsFrom(iri: String): List<ZorgControlPath> = controlPaths.filter { it.from == iri }

    /** Findings about the member itself or an agent hosted on it, stale first. */
    fun driftFor(member: ZorgMember): List<ZorgDriftFinding> {
        val ids = setOf(member.iri) + agentsOn(member.iri).map { it.iri }
        return drift.filter { it.target in ids }
    }

    fun isStale(member: ZorgMember): Boolean = driftFor(member).any { it.stale }

    /**
     * Every member zorg:livelinessKey in the graph (watched by the event sync). Agent keys are worker tokens
     * (`vault/workers/<id>`), which the sync's vault/workers wildcard watch already reports, so they are not added here.
     */
    val livelinessKeys: List<String> get() = (members.flatMap { it.livelinessKeys } + members.mapNotNull { it.power?.livelinessKey }).distinct()

    /** Worker ids hosted on members or run by agents (`vault/workers/<id>` tokens that are not new). */
    val workerIds: Set<String> get() = (members.flatMap { m -> m.services.mapNotNull { it.workerId } } + agents.mapNotNull { it.workerId }).toSet()

    /** Ids an agent is known by (agent id, worker id): a caps document or token with one of these is not a new device. */
    val agentIds: Set<String> get() = agents.flatMap { listOfNotNull(it.id, it.workerId) }.toSet()

    companion object {
        val EMPTY = ZorgModel(emptyList())

        /** Roles in display order; a member is filed under the first it has. */
        val ROLE_ORDER = listOf("RouterHost", "HubHost", "WorkerHost", "ZMonitorHost", "ZorgBridge", "ZorgEdgeDevice", "ZorgClient", "ZorgPeer")

        fun build(
            engine: ZorgQueryEngine,
            pinned: String = "",
            overlaid: List<String> = emptyList(),
            driftSource: String? = null,
            driftProblem: String? = null,
        ): ZorgModel {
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

            val facts = engine.select(ZorgQueries.ENTITY_FACTS).maps()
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

            fun statusOf(p: Map<String, List<String>>) = when (p[Z.STATUS]?.firstOrNull()?.let(Z::local)) {
                "Assimilated" -> ZorgStatus.Assimilated
                "Candidate" -> ZorgStatus.Candidate
                "Retired" -> ZorgStatus.Retired
                else -> ZorgStatus.Unknown
            }
            val isAgent = facts.mapValues { (_, p) -> p[Z.TYPE].orEmpty().any { Z.AGENT in axisOf[it].orEmpty() } }
            val workers = engine.select(ZorgQueries.AGENT_WORKERS).maps().groupBy { it.getValue("a") }
            val agents = facts.filter { isAgent[it.key] == true }.map { (iri, p) ->
                val types = p[Z.TYPE].orEmpty()
                val w = workers[iri].orEmpty()
                val workerIri = p[Z.RUNS_AS_WORKER]?.firstOrNull() ?: w.firstOrNull()?.get("w")
                val keys = p[Z.LIVELINESS_KEY].orEmpty()
                val workerId = w.mapNotNull { it["workerId"]?.ifEmpty { null } }.minOrNull()
                    ?: keys.firstOrNull { it.startsWith(ZorgDevicesView.WORKERS_PREFIX) }?.removePrefix(ZorgDevicesView.WORKERS_PREFIX)?.substringBefore('/')
                    ?: workerIri?.let(Z::local)?.removePrefix("worker-")
                ZorgAgent(
                    iri = iri,
                    label = p[Z.LABEL]?.firstOrNull() ?: Z.local(iri),
                    kind = when {
                        types.any { Z.INTELLIGENT_AGENT in axisOf[it].orEmpty() } -> AgentKind.Intelligent
                        types.any { Z.TOOL_WORKER in axisOf[it].orEmpty() } -> AgentKind.Tool
                        else -> AgentKind.Other
                    },
                    host = p[Z.HOSTED_ON]?.firstOrNull(),
                    workerIri = workerIri,
                    workerId = workerId,
                    status = statusOf(p),
                    assimilatedOn = p[Z.ASSIMILATED_ON]?.firstOrNull(),
                    livelinessKeys = keys,
                    capabilities = p[Z.CAPABILITY].orEmpty().map(Z::local),
                    implementedBy = p[Z.IMPLEMENTED_BY]?.firstOrNull(),
                )
            }.sortedWith(compareBy({ it.host ?: "~" }, { it.kind.ordinal }, { it.id }))
            val agentIris = agents.map { it.iri }.toSet()

            val paths = engine.select(ZorgQueries.CONTROL_PATHS).maps()
                .groupBy { it.getValue("c") }
                .mapNotNull { (c, rows) ->
                    val p = rows.groupBy({ it.getValue("p") }, { it.getValue("o") }).mapValues { it.value.distinct().sorted() }
                    val from = p[Z.FROM]?.firstOrNull() ?: return@mapNotNull null
                    val target = p[Z.TARGET]?.firstOrNull() ?: return@mapNotNull null
                    ZorgControlPath(
                        iri = c, label = p[Z.LABEL]?.firstOrNull(), from = from, target = target,
                        via = p[Z.VIA]?.firstOrNull() ?: "", grants = p[Z.GRANTS].orEmpty(),
                        credentialRef = p[Z.CREDENTIAL_REF]?.firstOrNull(), accessEndpoint = p[Z.ACCESS_ENDPOINT]?.firstOrNull(),
                    )
                }.sortedWith(compareBy({ it.target }, { it.from }, { it.via }))
            val controllableBy = facts.mapNotNull { (iri, p) -> p[Z.CONTROLLABLE_BY]?.takeIf { it.isNotEmpty() }?.let { iri to it } }.toMap()

            val subjectLabels = engine.select(ZorgQueries.DRIFT_SUBJECT_LABELS).maps()
                .groupBy({ it.getValue("s") }, { it.getValue("label") }).mapValues { it.value.min() }
            val drift = ZorgDrift.findings(engine.select(ZorgQueries.DRIFT).maps(), subjectLabels)

            val members = facts.filter { isAgent[it.key] != true }.map { (iri, p) ->
                val types = p[Z.TYPE].orEmpty()
                val roles = types.filter { Z.MEMBER in axisOf[it].orEmpty() }
                    .sortedBy { ROLE_ORDER.indexOf(Z.local(it)).let { i -> if (i < 0) ROLE_ORDER.size else i } }.map(::cls)
                val deviceNatures = types.filter { t -> axisOf[t].orEmpty().any { it == Z.COMPUTING || it == Z.EMBEDDED } }.map(::cls)
                // vault:Camera is outside the computing/embedded axes; keep any existing device nature first.
                val natures = deviceNatures + (if (Z.CAMERA in types) listOf(ZorgClass(Z.CAMERA, "Camera")) else emptyList())
                val status = statusOf(p)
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
                    services = servicesByHost[iri].orEmpty().filter { it.iri !in agentIris },
                    power = chains.filter { it.device == iri }.minByOrNull { it.controller },
                    controls = chains.filter { it.board == iri }.sortedBy { it.device },
                    types = types,
                )
            }.sortedBy { it.id }
            return ZorgModel(
                members, engine.label, pinned, overlaid,
                agents = agents, controlPaths = paths, controllableBy = controllableBy, drift = drift,
                driftSource = driftSource, driftProblem = driftProblem,
            )
        }
    }
}
