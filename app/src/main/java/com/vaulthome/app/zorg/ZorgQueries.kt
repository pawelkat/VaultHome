package com.vaulthome.app.zorg

import com.vaulthome.app.ttl.Turtle

/** Namespaces and terms the Devices view reads (vault-ontology slices 9 and 10, ontology/zorg.ttl). */
object Z {
    const val VAULT = "https://pawelkat.github.io/vault-ontology/ns#"
    const val ZORG = "https://pawelkat.github.io/vault-ontology/zorg#"
    const val VID = "https://pawelkat.github.io/vault-ontology/id/"
    const val RDFS = "http://www.w3.org/2000/01/rdf-schema#"
    const val TYPE = Turtle.RDF_TYPE
    const val LABEL = RDFS + "label"
    const val SUBCLASS = RDFS + "subClassOf"

    const val ENTITY = ZORG + "ZorgEntity"
    const val MEMBER = ZORG + "ZorgMember"
    const val AGENT = ZORG + "ZorgAgent"
    const val INTELLIGENT_AGENT = ZORG + "IntelligentAgent"
    const val TOOL_WORKER = ZORG + "ToolWorker"
    const val COMPUTING = ZORG + "ComputingDevice"
    const val EMBEDDED = ZORG + "EmbeddedDevice"
    const val CAMERA = VAULT + "Camera"
    const val POWER_CONTROLLER = ZORG + "PowerController"
    const val HOSTED_ON = VAULT + "hostedOn"
    const val WORKER_ID = VAULT + "workerId"
    const val DEVICE_ID = VAULT + "deviceId"
    const val TAILNET = VAULT + "tailnetName"
    const val VAULT_NOTE = VAULT + "vaultNote"
    const val STATUS = ZORG + "assimilationStatus"
    const val ASSIMILATED_ON = ZORG + "assimilatedOn"
    const val CAPABILITY = ZORG + "hasCapability"
    const val CONTROLS = ZORG + "controls"
    const val POWERED_VIA = ZORG + "poweredVia"
    const val LIVELINESS_KEY = ZORG + "livelinessKey"
    const val BRIDGED_BY = ZORG + "bridgedBy"
    const val RUNS_AS_WORKER = ZORG + "runsAsWorker"
    const val IMPLEMENTED_BY = ZORG + "implementedBy"
    const val CONTROLLABLE_BY = ZORG + "controllableBy"
    const val MAINTENANCE = ZORG + "Maintenance"

    const val CONTROL_PATH = ZORG + "ControlPath"
    const val FROM = ZORG + "from"
    const val TARGET = ZORG + "target"
    const val VIA = ZORG + "via"
    const val GRANTS = ZORG + "grants"
    const val CREDENTIAL_REF = ZORG + "credentialRef"
    const val ACCESS_ENDPOINT = ZORG + "accessEndpoint"

    const val DRIFT_FINDING = ZORG + "DriftFinding"
    const val DRIFT_TARGET = ZORG + "driftTarget"
    const val DRIFT_SUBJECT = ZORG + "driftSubject"
    const val OBSERVED_VERSION = ZORG + "observedVersion"
    const val EXPECTED_VERSION = ZORG + "expectedVersion"
    const val DETECTED_AT = ZORG + "detectedAt"
    const val DRIFT_STATE = ZORG + "driftState"
    const val COMMITS_BEHIND = ZORG + "commitsBehind"
    const val RECOMMENDED_AGENT = ZORG + "recommendedAgent"
    const val RECOMMENDATION = ZORG + "recommendation"

    /** Entity (member and agent) properties [ZorgQueries.ENTITY_FACTS] returns. */
    val ENTITY_PROPS = listOf(
        TYPE, LABEL, DEVICE_ID, TAILNET, VAULT_NOTE, STATUS, ASSIMILATED_ON, LIVELINESS_KEY, CAPABILITY, BRIDGED_BY, POWERED_VIA,
        HOSTED_ON, RUNS_AS_WORKER, IMPLEMENTED_BY, CONTROLLABLE_BY,
    )
    /** zorg:ControlPath properties [ZorgQueries.CONTROL_PATHS] returns. */
    val PATH_PROPS = listOf(LABEL, FROM, TARGET, VIA, GRANTS, CREDENTIAL_REF, ACCESS_ENDPOINT)
    /** zorg:DriftFinding properties [ZorgQueries.DRIFT] returns. */
    val DRIFT_PROPS = listOf(
        LABEL, DRIFT_TARGET, DRIFT_SUBJECT, OBSERVED_VERSION, EXPECTED_VERSION, DETECTED_AT, DRIFT_STATE, COMMITS_BEHIND,
        RECOMMENDED_AGENT, RECOMMENDATION,
    )
    /** Role and nature axes, plus the agent kinds (IntelligentAgent, ToolWorker), so subclasses such as zorg:AutonomousAgent count. */
    val AXES = listOf(MEMBER, AGENT, COMPUTING, EMBEDDED, CAMERA, INTELLIGENT_AGENT, TOOL_WORKER)

    fun local(iri: String): String = iri.substringAfterLast('#').substringAfterLast('/')
}

/** A SELECT result flattened to strings, like Oxigraph's `QueryRows` (an unbound variable is ""). */
data class ZorgRows(val vars: List<String>, val rows: List<List<String>>) {
    fun maps(): List<Map<String, String>> = rows.map { r -> vars.zip(r).toMap() }

    /** Order-free comparison key (tests compare the Oxigraph and Kotlin results). */
    fun asSet(): Set<Map<String, String>> = maps().toSet()
}

/**
 * One of the Devices view's queries: the SPARQL text Oxigraph runs, and the same query written out in Kotlin for
 * builds without Oxigraph. `testDebug/ZorgOxigraphParityTest` runs both on the bundled graph and expects equal rows.
 */
class ZorgQuery(val name: String, val vars: List<String>, val sparql: String, val kotlin: (ZorgTriples) -> List<List<String>>) {
    fun evalKotlin(g: ZorgTriples): ZorgRows = ZorgRows(vars, kotlin(g).distinct())
}

object ZorgQueries {
    private val PREFIXES = """
        PREFIX rdf:   <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
        PREFIX rdfs:  <http://www.w3.org/2000/01/rdf-schema#>
        PREFIX vault: <${Z.VAULT}>
        PREFIX zorg:  <${Z.ZORG}>
    """.trimIndent()

    private fun iris(xs: List<String>) = xs.joinToString(" ") { "<$it>" }

    /**
     * Every Zorg entity (any asserted type at or below zorg:ZorgEntity: members and agents) with the properties the
     * cards show. [ZorgModel.build] splits them by axis: zorg:ZorgAgent types are agents, the rest members.
     */
    val ENTITY_FACTS = ZorgQuery(
        "entity facts", listOf("m", "p", "o"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?m ?p ?o WHERE {
          ?m a ?t . ?t rdfs:subClassOf* zorg:ZorgEntity .
          VALUES ?p { ${iris(Z.ENTITY_PROPS)} }
          ?m ?p ?o .
        }
        """.trimIndent(),
    ) { g ->
        val entities = g.instancesOf(g.subClassesOf(Z.ENTITY))
        entities.flatMap { m -> g.about(m).filter { it.p in Z.ENTITY_PROPS }.map { listOf(m, it.p, it.o) } }
    }

    /** Which axis (role: ZorgMember; nature: ComputingDevice / EmbeddedDevice) each class belongs to, with its label. */
    val CLASS_AXES = ZorgQuery(
        "class axes", listOf("t", "axis", "label"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?t ?axis ?label WHERE {
          VALUES ?axis { ${iris(Z.AXES)} }
          ?t rdfs:subClassOf* ?axis .
          FILTER(isIRI(?t))
          OPTIONAL { ?t rdfs:label ?label }
        }
        """.trimIndent(),
    ) { g ->
        Z.AXES.flatMap { axis ->
            g.subClassesOf(axis).filter { !it.startsWith("_:") }.flatMap { t ->
                opt(g.objects(t, Z.LABEL)).map { listOf(t, axis, it) }
            }
        }
    }

    /** Services hosted on a member (routers, hub, agents, workers, bridge, zMonitor, power controller). */
    val SERVICES = ZorgQuery(
        "hosted services", listOf("s", "host", "type", "typeLabel", "label", "workerId"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?s ?host ?type ?typeLabel ?label ?workerId WHERE {
          ?host a ?ht . ?ht rdfs:subClassOf* zorg:ZorgMember .
          ?s vault:hostedOn ?host ; a ?type .
          OPTIONAL { ?type rdfs:label ?typeLabel }
          OPTIONAL { ?s rdfs:label ?label }
          OPTIONAL { ?s vault:workerId ?workerId }
        }
        """.trimIndent(),
    ) { g ->
        val members = g.instancesOf(g.subClassesOf(Z.MEMBER))
        g.withPredicate(Z.HOSTED_ON).filter { it.o in members }.flatMap { h ->
            val s = h.s
            g.objects(s, Z.TYPE).flatMap { type ->
                opt(g.objects(type, Z.LABEL)).flatMap { tl ->
                    opt(g.objects(s, Z.LABEL)).flatMap { l ->
                        opt(g.objects(s, Z.WORKER_ID)).map { w -> listOf(s, h.o, type, tl, l, w) }
                    }
                }
            }
        }
    }

    /** The power chain: device -> controller (zorg:controls or zorg:poweredVia) -> board it runs on -> bridge -> bridge host. */
    val POWER = ZorgQuery(
        "power chain", listOf("device", "controller", "controllerLabel", "board", "key", "bridge", "bridgeHost"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?device ?controller ?controllerLabel ?board ?key ?bridge ?bridgeHost WHERE {
          ?controller a zorg:PowerController ; vault:hostedOn ?board .
          { ?controller zorg:controls ?device } UNION { ?device zorg:poweredVia ?controller }
          OPTIONAL { ?controller rdfs:label ?controllerLabel }
          OPTIONAL { ?board zorg:livelinessKey ?key }
          OPTIONAL { ?board zorg:bridgedBy ?bridge . OPTIONAL { ?bridge vault:hostedOn ?bridgeHost } }
        }
        """.trimIndent(),
    ) { g ->
        g.subjects(Z.TYPE, Z.POWER_CONTROLLER).flatMap { c ->
            val devices = (g.objects(c, Z.CONTROLS) + g.subjects(Z.POWERED_VIA, c)).distinct()
            g.objects(c, Z.HOSTED_ON).flatMap { board ->
                devices.flatMap { d ->
                    opt(g.objects(c, Z.LABEL)).flatMap { cl ->
                        opt(g.objects(board, Z.LIVELINESS_KEY)).flatMap { key ->
                            val bridges = g.objects(board, Z.BRIDGED_BY)
                            if (bridges.isEmpty()) listOf(listOf(d, c, cl, board, key, "", ""))
                            else bridges.flatMap { b -> opt(g.objects(b, Z.HOSTED_ON)).map { bh -> listOf(d, c, cl, board, key, b, bh) } }
                        }
                    }
                }
            }
        }
    }

    /** An agent's doorbell worker and its vault:workerId (when the worker node has one). */
    val AGENT_WORKERS = ZorgQuery(
        "agent workers", listOf("a", "w", "workerId"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?a ?w ?workerId WHERE {
          ?a zorg:runsAsWorker ?w .
          OPTIONAL { ?w vault:workerId ?workerId }
        }
        """.trimIndent(),
    ) { g ->
        g.withPredicate(Z.RUNS_AS_WORKER).flatMap { t -> opt(g.objects(t.o, Z.WORKER_ID)).map { listOf(t.s, t.o, it) } }
    }

    /** Every zorg:ControlPath with its from, target, via, grants, credential name and endpoint. */
    val CONTROL_PATHS = ZorgQuery(
        "control paths", listOf("c", "p", "o"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?c ?p ?o WHERE {
          ?c a zorg:ControlPath .
          VALUES ?p { ${iris(Z.PATH_PROPS)} }
          ?c ?p ?o .
        }
        """.trimIndent(),
    ) { g ->
        g.subjects(Z.TYPE, Z.CONTROL_PATH).flatMap { c -> g.about(c).filter { it.p in Z.PATH_PROPS }.map { listOf(c, it.p, it.o) } }
    }

    /** Every zorg:DriftFinding (from the vault's Ontology/findings/zorg-drift.ttl, loaded next to the ontology). */
    val DRIFT = ZorgQuery(
        "drift findings", listOf("f", "p", "o"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?f ?p ?o WHERE {
          ?f a zorg:DriftFinding .
          VALUES ?p { ${iris(Z.DRIFT_PROPS)} }
          ?f ?p ?o .
        }
        """.trimIndent(),
    ) { g ->
        g.subjects(Z.TYPE, Z.DRIFT_FINDING).flatMap { f -> g.about(f).filter { it.p in Z.DRIFT_PROPS }.map { listOf(f, it.p, it.o) } }
    }

    /** Labels of the software drift findings name (vid:vault-events -> "vault-events"). */
    val DRIFT_SUBJECT_LABELS = ZorgQuery(
        "drift subject labels", listOf("s", "label"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?s ?label WHERE {
          ?f a zorg:DriftFinding ; zorg:driftSubject ?s .
          ?s rdfs:label ?label .
        }
        """.trimIndent(),
    ) { g ->
        g.subjects(Z.TYPE, Z.DRIFT_FINDING).flatMap { f -> g.objects(f, Z.DRIFT_SUBJECT) }.distinct()
            .flatMap { s -> g.objects(s, Z.LABEL).map { listOf(s, it) } }
    }

    val ALL = listOf(ENTITY_FACTS, CLASS_AXES, SERVICES, POWER, AGENT_WORKERS, CONTROL_PATHS, DRIFT, DRIFT_SUBJECT_LABELS)

    /** OPTIONAL with no match keeps the row with the variable unbound (""). */
    private fun opt(xs: List<String>): List<String> = xs.ifEmpty { listOf("") }
}
