package com.vaulthome.app.ask

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * A `ChatModel` node from a caps v3 `@graph` (ontology `vault:ChatModel`). [modelId] is the host allowlist id
 * used in a LlamaSwitch `switch <modelId>` body: the advertised `modelId`, else derived from the IRI
 * `id/<deviceId>-<modelId>`; `null` when neither gives a safe id (then the model is shown but cannot be picked).
 */
data class ChatModelInfo(
    /** Local name of the model IRI, e.g. `<device>-qwen3.5-9b-q5_k_m`. */
    val key: String,
    val device: String,
    val label: String,
    val modelId: String?,
    val fileName: String? = null,
    val configuredContext: Int? = null,
)

/** Model and command facts for one chat provider, read from its caps document. */
object CapsModels {
    private val MODEL_ID = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

    fun modelIdOk(id: String?): Boolean = id != null && MODEL_ID.matches(id) && ".." !in id

    /** Every `ChatModel` node in [json] (any device). Bad or v1 documents give an empty list. */
    fun parse(json: String): List<ChatModelInfo> = runCatching {
        val root = JSONObject(json)
        if (root.optInt("schemaVersion", -1) != ProviderManifest.SCHEMA) return emptyList()
        val arr = root.optJSONArray("@graph") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::node) }
    }.getOrDefault(emptyList())

    internal fun node(o: JSONObject): ChatModelInfo? {
        val type = types(o)
        if ("ChatModel" !in type) return null
        val key = ProviderManifest.localName(o.optString("@id")).takeIf { it.isNotBlank() } ?: return null
        val device = o.optJSONObject("hostedOn")?.optString("deviceId")?.takeIf { it.isNotBlank() } ?: return null
        val advertised = o.optString("modelId").takeIf { it.isNotBlank() }
        val derived = key.takeIf { it.startsWith("$device-") }?.removePrefix("$device-")
        val id = (advertised ?: derived)?.takeIf(::modelIdOk)
        return ChatModelInfo(
            key = key,
            device = device,
            label = o.optString("label").ifBlank { advertised ?: key },
            modelId = id,
            fileName = o.optString("fileName").ifBlank { null },
            configuredContext = o.optInt("configuredContext", 0).takeIf { it > 0 },
        )
    }

    private fun types(o: JSONObject): List<String> = when (val t = o.opt("@type")) {
        is JSONArray -> (0 until t.length()).map { ProviderManifest.localName(t.optString(it)) }
        null -> emptyList()
        else -> listOf(ProviderManifest.localName(t.toString()))
    }

    /** The path-free command: structured `launchCommand`, else the `Command: …` sentence of older agents' comment. */
    fun command(launchCommand: String?, comment: String): String? =
        launchCommand?.trim()?.takeIf(::commandOk) ?: commandFromComment(comment)

    fun commandFromComment(comment: String): String? {
        val at = comment.indexOf("Command: ")
        if (at < 0) return null
        return comment.substring(at + "Command: ".length).trim().removeSuffix(".").trim().takeIf(::commandOk)
    }

    /** Display only: one line, no `/` (no path ever shown as if it were advertised). */
    private fun commandOk(s: String): Boolean = s.isNotBlank() && '/' !in s && '\n' !in s && s.length <= 1024

    /** `Live model: <label>.` from the comment, for caps without a ChatModel node for `servesModel`. */
    fun liveLabelFromComment(comment: String): String? {
        val at = comment.indexOf("Live model: ")
        if (at < 0) return null
        val rest = comment.substring(at + "Live model: ".length)
        val end = rest.indexOf(". ").takeIf { it >= 0 } ?: rest.length
        return rest.substring(0, end).trim().removeSuffix(".").trim().ifBlank { null }
    }
}

/** A doorbell worker snapshot on `vault/workers/<workerId>` (ontology `vault:Worker`). */
data class WorkerSnapshot(
    val workerId: String,
    val device: String,
    val runnerKind: String,
    /** `Idle`, `Busy`, `QuietHours`; null when not advertised. */
    val status: String?,
    val requestKey: String,
) {
    val isLlamaSwitch: Boolean get() = runnerKind == RUNNER_LLAMA_SWITCH

    companion object {
        const val RUNNER_LLAMA_SWITCH = "LlamaSwitch"
        const val PREFIX = "vault/workers/"
        const val WILDCARD = "vault/workers/*"
        private val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

        fun slugOk(s: String): Boolean = s.length <= 64 && SLUG.matches(s)

        fun idOfKey(key: String): String? = key.removePrefix(PREFIX).takeIf { key.startsWith(PREFIX) && slugOk(it) }

        /** Parse a worker JSON-LD snapshot; `null` if it is not a Worker or a field is unsafe. */
        fun parse(json: String): WorkerSnapshot? = runCatching {
            val o = JSONObject(json)
            if (ProviderManifest.localName(o.optString("@type")) != "Worker") return null
            val id = o.optString("workerId").takeIf(::slugOk) ?: return null
            val device = o.optJSONObject("hostedOn")?.optString("deviceId")?.takeIf(::slugOk) ?: return null
            val kind = ProviderManifest.localName(o.optString("runnerKind")).ifBlank { return null }
            val status = ProviderManifest.localName(o.optString("status")).ifBlank { null }
            // Only the documented ingress key for this worker; never a wildcard or another worker's key.
            val expected = "vault/request/$id"
            val key = o.optString("requestKey").ifBlank { expected }
            if (key != expected) return null
            WorkerSnapshot(id, device, kind, status, key)
        }.getOrNull()
    }
}

/** A chat provider whose device runs a LlamaSwitch worker: what the Providers page shows and switches. */
data class SwitchTarget(val provider: Provider, val worker: WorkerSnapshot?) {
    val models: List<ChatModelInfo> get() = provider.availableModels
    val live: ChatModelInfo? get() = provider.liveModel
    val liveLabel: String? get() = live?.label ?: CapsModels.liveLabelFromComment(provider.description)
    val command: String? get() = provider.launchCommand
    val canSwitch: Boolean get() = worker?.isLlamaSwitch == true && models.any { it.modelId != null }
}

object LlamaSwitchJoin {
    /**
     * One target per chat provider that advertises a model, a model list or a command, joined to the LlamaSwitch
     * worker hosted on the same device (`hostedOn.deviceId`). Nothing here names a host.
     */
    fun targets(providers: List<Provider>, workers: Collection<WorkerSnapshot>): List<SwitchTarget> =
        providers.filter { it.isChat && !it.fromSettings }
            .filter { it.servesModel != null || it.availableModels.isNotEmpty() || it.launchCommand != null }
            .map { p -> SwitchTarget(p, workers.filter { it.isLlamaSwitch && it.device == p.device }.minByOrNull { it.workerId }) }

    fun forProvider(p: Provider, workers: Collection<WorkerSnapshot>): SwitchTarget? = targets(listOf(p), workers).firstOrNull()
}

/** Doorbell v1 request and callback for a LlamaSwitch worker. */
object Doorbell {
    const val CONTEXT = "https://pawelkat.github.io/vault-ontology/context/doorbell-v1.jsonld"
    const val ID_BASE = "https://pawelkat.github.io/vault-ontology/id/"
    /** Fixed doorbell sender and callback slug (design note decision, 2026-11-30); never the editable device name. */
    const val SENDER = "vaulthome"
    const val CALLBACK_KEY = "vault/callback/$SENDER"
    /** Worker default (health 300 s * 2 + 120 s); the worker caps it at 30 min. */
    const val TIMEOUT = "PT12M"
    const val TIMEOUT_MS = 12 * 60_000L
    private val ZURICH: ZoneId = ZoneId.of("Europe/Zurich")
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

    /** `vh-llama-<4 hex>-YYYYMMDD-HHMM` (Zurich): unique, a safe result file name, and the worker files it by month. */
    fun requestId(nowMs: Long, rand: Int): String {
        val t = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), ZURICH)
        return "vh-llama-%04x-%s".format(rand and 0xffff, STAMP.format(t))
    }

    fun switchBody(modelId: String): String {
        require(CapsModels.modelIdOk(modelId)) { "unsafe model id" }
        return "switch $modelId"
    }

    /**
     * Request JSON for [body]. `approved: true` only for a switch the user confirmed; `list` never carries it.
     */
    fun request(id: String, worker: WorkerSnapshot, body: String, approved: Boolean): String {
        val o = JSONObject()
            .put("@context", CONTEXT)
            .put("schemaVersion", 1)
            .put("@id", ID_BASE + id)
            .put("@type", "DoorbellRequest")
            .put("id", id)
            .put("from", SENDER)
            .put("to", worker.workerId)
            .put("mode", "Now")
            .put("timeout", TIMEOUT)
            .put("callback", SENDER)
        if (approved && body.startsWith("switch ")) o.put("approved", true)
        o.put("body", body)
        return o.toString()
    }

    data class Callback(
        val id: String,
        val from: String?,
        val status: String,
        val reason: String?,
        val resultRef: String?,
        val sessionRef: String? = null,
    )

    fun parseCallback(json: String): Callback? = runCatching {
        val o = JSONObject(json)
        if (ProviderManifest.localName(o.optString("@type")) != "DoorbellCallback") return null
        val id = o.optString("id").ifBlank { return null }
        val status = ProviderManifest.localName(o.optString("status")).ifBlank { return null }
        fun optStr(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k).ifBlank { null } else null
        Callback(id, optStr("from"), status, optStr("reason"), optStr("resultRef"), optStr("sessionRef"))
    }.getOrNull()
}
