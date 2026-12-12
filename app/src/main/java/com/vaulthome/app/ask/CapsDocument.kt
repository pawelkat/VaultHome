package com.vaulthome.app.ask

import org.json.JSONArray
import org.json.JSONObject

/**
 * Which device a caps v2 document describes, independent of whether it lists a chat or embedding provider.
 *
 * [ProviderManifest.forDevice] only recognises provider nodes (`hostedOn.deviceId`). Since vault-ontology #20 a
 * device can answer `vault/caps/<device>` with no provider at all: the S24 (VaultHome) answers with
 * AgentSyncStatus + SoftwareInventory, the hub on `vault/caps/<hub>-hub` with HubSyncStatus, and an agent
 * without `--caps-endpoint` (latitude) with a ZenohSession plus the sync and software nodes. Those documents
 * name their device through `publishedOn` (and `hostedOn` for the ZenohSession).
 */
object CapsDocument {
    private const val ID_BASE = "https://pawelkat.github.io/vault-ontology/id/"

    /** Devices the document is about: every `publishedOn` and `hostedOn.deviceId` in its graph. */
    fun devices(json: String): Set<String> {
        val root = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptySet()
        if (root.optInt("schemaVersion", -1) != ProviderManifest.SCHEMA) return emptySet()
        val arr = root.optJSONArray("@graph") ?: return emptySet()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i) ?: continue
            deviceIdOf(n.opt("publishedOn"))?.let(out::add)
            when (val h = n.opt("hostedOn")) {
                is JSONObject -> h.optString("deviceId").takeIf { it.isNotBlank() }?.let(out::add)
                is String -> deviceIdOf(h)?.let(out::add)
                else -> {}
            }
        }
        return out
    }

    /** True when [json] is a caps v2 document about [device]. */
    fun describes(json: String, device: String): Boolean = device.isNotBlank() && device in devices(json)

    /** True when the graph has a HubSyncStatus node (the hub's own document on vault/caps/<hub>-hub). */
    fun isHubStatus(json: String): Boolean {
        val root = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return false
        val arr = root.optJSONArray("@graph") ?: return false
        return (0 until arr.length()).any { i ->
            when (val t = arr.optJSONObject(i)?.opt("@type")) {
                is String -> t == "HubSyncStatus" || t.endsWith("#HubSyncStatus")
                is JSONArray -> (0 until t.length()).any { t.optString(it) == "HubSyncStatus" }
                else -> false
            }
        }
    }

    private fun deviceIdOf(v: Any?): String? {
        val s = when (v) {
            is String -> v
            is JSONObject -> v.optString("@id")
            is JSONArray -> if (v.length() > 0) v.optString(0) else ""
            else -> ""
        }.trim()
        if (s.isEmpty()) return null
        return s.removePrefix(ID_BASE).removePrefix("vid:").substringAfterLast('/').takeIf { it.isNotBlank() }
    }
}
