package com.vaulthome.events

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Each side announces its own lease and sends a keepalive every lease / keep_alive when idle.
 * The peer uses that announced lease to declare this side dead.
 * Same rules as VaultSearch \`vault_common::lease\`.
 */
data class LeaseConfig(val leaseMs: Long = DEFAULT_LEASE_MS, val keepAlive: Int = DEFAULT_KEEP_ALIVE) {
    init {
        require(leaseMs in MIN_LEASE_MS..MAX_LEASE_MS) {
            "leaseMs must be an integer from $MIN_LEASE_MS to $MAX_LEASE_MS (got $leaseMs)"
        }
        require(keepAlive in MIN_KEEP_ALIVE..MAX_KEEP_ALIVE) {
            "keepAlive must be an integer from $MIN_KEEP_ALIVE to $MAX_KEEP_ALIVE (got $keepAlive)"
        }
    }

    val keepaliveIntervalMs: Long get() = leaseMs / keepAlive

    companion object {
        const val DEFAULT_LEASE_MS = 60_000L
        const val DEFAULT_KEEP_ALIVE = 4
        const val MIN_LEASE_MS = 1_000L
        const val MAX_LEASE_MS = 3_600_000L
        const val MIN_KEEP_ALIVE = 2L
        const val MAX_KEEP_ALIVE = 16L
        val FIELDS = listOf("leaseMs", "keepAlive")
        private val digits = Regex("[0-9]+")

        /**
         * Per field: devices.<device>, then the first routers[] entry with that id, then defaults.
         * Only the selected fields of this device are validated.
         */
        fun fromEndpoints(root: JsonObject?, device: String): LeaseConfig {
            if (root == null) return LeaseConfig()
            val d = (root["devices"] as? JsonObject)?.get(device) as? JsonObject
            val r = (root["routers"] as? JsonArray).orEmpty().firstOrNull { el ->
                val id = (el as? JsonObject)?.get("id") as? JsonPrimitive
                id != null && id.isString && id.content == device
            } as? JsonObject

            fun value(field: String, min: Long, max: Long, default: Long): Long {
                val (entry, name) = if (d != null && field in d) d to "devices.$device.$field"
                else r to "routers[$device].$field"
                val v = entry?.get(field) ?: return default
                val n = (v as? JsonPrimitive)?.takeIf { !it.isString && digits.matches(it.content) }?.content?.toLongOrNull()
                require(n != null && n in min..max) {
                    "endpoints.json: $name must be an integer from $min to $max (got $v)"
                }
                return n
            }
            return LeaseConfig(
                leaseMs = value("leaseMs", MIN_LEASE_MS, MAX_LEASE_MS, DEFAULT_LEASE_MS),
                keepAlive = value("keepAlive", MIN_KEEP_ALIVE, MAX_KEEP_ALIVE, DEFAULT_KEEP_ALIVE.toLong()).toInt(),
            )
        }

        /** Keep only the lease fields, so unrelated changes to the file do not look like lease changes. */
        internal fun extract(root: JsonObject): JsonObject {
            fun pick(o: JsonObject, includeId: Boolean) = JsonObject(buildMap {
                if (includeId) o["id"]?.let { put("id", it) }
                for (f in FIELDS) o[f]?.let { put(f, it) }
            })
            val routers = (root["routers"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonObject)?.let { o -> pick(o, true) }
            }
            val devices = (root["devices"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                (v as? JsonObject)?.let { k to pick(it, false) }
            }.toMap()
            return JsonObject(mapOf("routers" to JsonArray(routers), "devices" to JsonObject(devices)))
        }
    }
}
