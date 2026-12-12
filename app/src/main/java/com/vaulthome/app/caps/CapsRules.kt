package com.vaulthome.app.caps

enum class Severity { Info, Warn, Error }

data class CapsIssue(val ruleId: String, val severity: Severity, val message: String, val nodeId: String?)

/** One condition on a node's wire values, keyed on the caps JSON field name (the schema's `vault:jsonField`). */
sealed interface Cond {
    fun holds(node: CapsNode): Boolean

    data class Eq(val field: String, val value: String) : Cond {
        override fun holds(node: CapsNode) = value in node.values(field)
    }

    /** Field is absent or has no values (an empty array counts). */
    data class Empty(val field: String) : Cond {
        override fun holds(node: CapsNode) = node.values(field).isEmpty()
    }

    data class IsFalse(val field: String) : Cond {
        override fun holds(node: CapsNode) = node.values(field).let { it.isNotEmpty() && it.all { v -> v == "false" } }
    }

    /** [field] has a value that is not among the values of [listField] (which must be non-empty). */
    data class NotIn(val field: String, val listField: String) : Cond {
        override fun holds(node: CapsNode): Boolean {
            val list = node.values(listField)
            return list.isNotEmpty() && node.values(field).any { it !in list }
        }
    }
}

/** A mismatch rule that applies to nodes of [type] (a wire type, or null for any) when every condition holds. */
data class NodeRule(val id: String, val severity: Severity, val type: String?, val conds: List<Cond>, val message: String)

/** What the viewer knows outside the document itself. All optional: a missing input disables its rule. */
data class CapsContext(
    val device: String? = null,
    /** The monitor marked this copy stale (older than its refresh window). */
    val stale: Boolean = false,
    val atMs: Long? = null,
    val advertised: Boolean = true,
    /** Zenoh presence of the device: false = seen offline, null = unknown. */
    val presenceOnline: Boolean? = null,
    /** Last /health probe of the device's chat proxy. */
    val healthOk: Boolean? = null,
    val healthDetail: String? = null,
    val nowMs: Long = 0L,
)

object CapsRules {
    /** Small declarative table. Add a row for a new mismatch; no new code needed for plain field conditions. */
    val nodeRules: List<NodeRule> = listOf(
        NodeRule(
            "router-no-listener", Severity.Warn, "ZenohSession",
            listOf(Cond.Eq("zenohRole", "router"), Cond.Empty("listenEndpoints")),
            "Role is router but it listens on nothing, so no client can dial it.",
        ),
        NodeRule(
            "client-no-router", Severity.Warn, "ZenohSession",
            listOf(Cond.Eq("zenohRole", "client"), Cond.Empty("linkedRouters")),
            "Client is not linked to any router right now.",
        ),
        NodeRule(
            "not-ready", Severity.Warn, null,
            listOf(Cond.IsFalse("ready")),
            "Advertises ready = false.",
        ),
        NodeRule(
            "serves-unlisted-model", Severity.Warn, null,
            listOf(Cond.NotIn("servesModel", "availableModel")),
            "Serves a model that is not in its available-model list.",
        ),
    )

    fun evaluate(doc: CapsDoc, ctx: CapsContext, rules: List<NodeRule> = nodeRules): List<CapsIssue> {
        val out = ArrayList<CapsIssue>()
        if (ctx.stale) {
            val age = ctx.atMs?.let { " (received " + CapsTime.relative(it, ctx.nowMs) + ")" }.orEmpty()
            out += CapsIssue("stale-caps", Severity.Warn, "These caps are stale$age; the device may have stopped answering.", null)
        }
        if (!ctx.advertised) out += CapsIssue("not-advertised", Severity.Info, "Not advertised by the device: synthesized or taken from devices.json.", null)
        if (ctx.presenceOnline == false) out += CapsIssue("device-offline", Severity.Warn, "Device is offline in Zenoh presence; this is the last known caps copy.", null)
        for (node in flatten(doc.nodes)) {
            for (r in rules) {
                if (r.type != null && !node.hasType(r.type)) continue
                if (r.conds.all { it.holds(node) }) out += CapsIssue(r.id, r.severity, r.message, node.id ?: node.shortId)
            }
            val claimsReady = node.values("ready") == listOf("true")
            if (ctx.healthOk == false && claimsReady) {
                val d = ctx.healthDetail?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                out += CapsIssue("ready-but-down", Severity.Error, "Caps say ready but the last /health probe failed$d.", node.id ?: node.shortId)
            }
            val dev = ctx.device
            if (dev != null) for (h in node.hostedOnDevices()) if (h != dev) {
                out += CapsIssue("wrong-device", Severity.Warn, "Hosted on '$h' but published for '$dev'.", node.id ?: node.shortId)
            }
        }
        return out
    }

    fun flatten(nodes: List<CapsNode>): List<CapsNode> = nodes.flatMap { listOf(it) + flatten(it.children.map { c -> c.node }) }

    fun forNode(issues: List<CapsIssue>, node: CapsNode) = issues.filter { it.nodeId != null && (it.nodeId == node.id || it.nodeId == node.shortId) }

    /** Document-level issues (no node). */
    fun general(issues: List<CapsIssue>) = issues.filter { it.nodeId == null }
}

/** Device ids named by `hostedOn` objects of a node. */
fun CapsNode.hostedOnDevices(): List<String> =
    fields.filter { it.key == "hostedOn" }.flatMap { it.values }.mapNotNull { (it as? CapsValue.Embedded)?.props?.get("deviceId") }
