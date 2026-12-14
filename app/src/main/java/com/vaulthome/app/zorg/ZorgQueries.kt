package com.vaulthome.app.zorg

import com.vaulthome.app.ttl.Turtle

/** Namespaces and terms the Devices view reads (vault-ontology slice 9, ontology/zorg.ttl). */
object Z {
    const val VAULT = "https://pawelkat.github.io/vault-ontology/ns#"
    const val ZORG = "https://pawelkat.github.io/vault-ontology/zorg#"
    const val VID = "https://pawelkat.github.io/vault-ontology/id/"
    const val RDFS = "http://www.w3.org/2000/01/rdf-schema#"
    const val TYPE = Turtle.RDF_TYPE
    const val LABEL = RDFS + "label"
    const val SUBCLASS = RDFS + "subClassOf"

    const val MEMBER = ZORG + "ZorgMember"
    const val COMPUTING = ZORG + "ComputingDevice"
    const val EMBEDDED = ZORG + "EmbeddedDevice"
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

    /** Member properties [ZorgQueries.MEMBER_FACTS] returns. */
    val MEMBER_PROPS = listOf(
        TYPE, LABEL, DEVICE_ID, TAILNET, VAULT_NOTE, STATUS, ASSIMILATED_ON, LIVELINESS_KEY, CAPABILITY, BRIDGED_BY, POWERED_VIA,
    )
    val AXES = listOf(MEMBER, COMPUTING, EMBEDDED)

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

    /** Every member (any asserted type at or below zorg:ZorgMember) with the properties the cards show. */
    val MEMBER_FACTS = ZorgQuery(
        "member facts", listOf("m", "p", "o"),
        PREFIXES + "\n" + """
        SELECT DISTINCT ?m ?p ?o WHERE {
          ?m a ?t . ?t rdfs:subClassOf* zorg:ZorgMember .
          VALUES ?p { ${iris(Z.MEMBER_PROPS)} }
          ?m ?p ?o .
        }
        """.trimIndent(),
    ) { g ->
        val members = g.instancesOf(g.subClassesOf(Z.MEMBER))
        members.flatMap { m -> g.about(m).filter { it.p in Z.MEMBER_PROPS }.map { listOf(m, it.p, it.o) } }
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

    val ALL = listOf(MEMBER_FACTS, CLASS_AXES, SERVICES, POWER)

    /** OPTIONAL with no match keeps the row with the variable unbound (""). */
    private fun opt(xs: List<String>): List<String> = xs.ifEmpty { listOf("") }
}
