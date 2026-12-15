package com.vaulthome.app.ask

import org.json.JSONArray
import org.json.JSONObject

/** Skill names in caps v3 (ontology local names). Settings still accept the old `vault`/`code` aliases. */
object Skills {
    const val VAULT = "VaultSkill"
    const val CODE = "CodeSkill"
    const val SEARCH = "SearchSkill"

    /** Maps a caps or settings token to a skill name; unknown tokens are dropped. */
    fun normalize(raw: String): String? = when (raw.trim()) {
        VAULT, "vault" -> VAULT
        CODE, "code" -> CODE
        SEARCH, "search" -> SEARCH
        else -> null
    }

    /** Ask settings only store vault and code; search is an index skill, not a chat request skill. */
    fun normalizeAsk(raw: String): String? = normalize(raw)?.takeIf { it == VAULT || it == CODE }
}

/**
 * One Ask provider (vault-ontology `zorg:AskProvider`, caps v3): a row of `ask-providers.rq` ([AskProviderRow]) joined
 * with the live caps node's operational values (ready, nCtx, ...). [id] is the provider's worker id
 * (`zorg:runsAsWorker`/`vault:workerId`), which keys pins and "Don't use for Ask". Nothing here names a preferred host:
 * ordering is [askPriority] from the ontology, then [id] ([ProviderRouting]).
 */
data class Provider(
    val id: String,
    val device: String,
    /** The provider class's caps v3 `@type` ([TYPE_CHAT], [TYPE_CODING]; [TYPE_SEARCH_INDEX] for the on-device index). */
    val kind: String,
    val title: String,
    val description: String,
    val skills: List<String>,
    val endpoint: String,
    val transport: String,
    val scope: String,
    val access: String,
    val ready: Boolean,
    val nCtx: Int?,
    val maxTokensSuggest: Int?,
    /** True when synthesised from the bundled ontology / registry (no manifest seen); readiness is then decided by `/health`. */
    val fromSettings: Boolean = false,
    /** LAN chat-proxy URL from devices.json `endpoints.lan`, if any; never a hardcoded address. Tried after [baseUrl]. */
    val lanUrl: String? = null,
    /**
     * Optional helper-only field: URL prefix of vault file links this provider emits
     * (e.g. `https://towerx.tailf52603.ts.net/vault/`). Not in the ontology; ignored if absent.
     */
    val linkBase: String? = null,
    /** Where these capabilities came from; [CapsSource.Registry] when synthesised with [fromSettings]. */
    val capsSource: CapsSource = CapsSource.Registry,
    /** Wall-clock millis when [capsSource] last fetched this document; null for static registry defaults. */
    val capsAtMs: Long? = null,
    /** True when this is last-known caps (device left, session down, or Zenoh missed and cache was used). */
    val capsStale: Boolean = false,
    /** `servesModel` (model loaded now), as the IRI local name; null when not advertised. */
    val servesModel: String? = null,
    /** `availableModel` allowlist, resolved against the document's `ChatModel` nodes, in advertised order. */
    val availableModels: List<ChatModelInfo> = emptyList(),
    /** The [servesModel] node (or a minimal stand-in when the document has none). */
    val liveModel: ChatModelInfo? = null,
    /** Path-free `llama-server …` line: `launchCommand`, else the comment's `Command:` sentence. */
    val launchCommand: String? = null,
    /** Device name from devices.json / the built-in registry (display only); null when the registry does not list it. */
    val deviceName: String? = null,
    /** `zorg:askPriority` from the bundled ontology (lower first); null sorts last. */
    val askPriority: Int? = null,
    /** The provider's IRI (`vid:agent-<workerId>`), when it came from the graph. */
    val iri: String? = null,
) {
    val isChat: Boolean get() = kind == TYPE_CHAT && transport == TRANSPORT_PROXY

    /** An Ask provider (chat provider or coding agent), not the on-device search index. */
    val isAskProvider: Boolean get() = kind != TYPE_SEARCH_INDEX

    /** Chat proxy root: the manifest endpoint without `/v1/chat/completions`. */
    val baseUrl: String get() = AskSettings.normalizeBaseUrl(endpoint.removeSuffix("/").removeSuffix("/chat/completions"))

    /** URLs to probe and call: tailnet/manifest first, then a registry lan endpoint if one was listed. */
    fun urls(): List<String> = listOf(baseUrl) + listOfNotNull(lanUrl?.takeIf { it != baseUrl })

    /** Short host name for badges and the answer header. */
    val hostLabel: String get() = deviceName?.takeIf { it.isNotBlank() } ?: device

    fun hasSkills(wanted: Set<String>): Boolean = skills.containsAll(wanted)

    companion object {
        /** Caps v3 `@type` values (the classes' `vault:jsonValue`). */
        const val TYPE_CHAT = "ChatProvider"
        const val TYPE_CODING = "CodingAgent"
        const val TYPE_SEARCH_INDEX = "SearchIndex"
        const val TRANSPORT_PROXY = "ChatProxy"
        const val TRANSPORT_INDEX = "LocalIndex"
        const val SCOPE_TAILNET = "Tailnet"
        const val SCOPE_LOCAL = "Local"
        const val ACCESS_READ_ONLY = "ReadOnly"
        const val DEFAULT_MAX_TOKENS = 1024
    }
}

/**
 * Parses caps v3 JSON-LD on `vault/caps/<device>`. The `@context` URL is ignored (the app bundles a copy). The Ask
 * providers come from [AskProviderGraph] (`ask-providers.rq` over the bundled ontology plus this document), so a node
 * is a provider because its type is below `zorg:AskProvider`, not because its type name is listed here. A document that
 * is not schemaVersion 3 fails with [CapsOutdatedException]: no providers, an "update needed" marker instead.
 */
object ProviderManifest {
    const val SCHEMA = 3

    fun key(device: String) = "vault/caps/$device"

    /** Wildcard GET used when a per-device key misses, or when the reply keyexpr is the query selector. */
    const val WILDCARD = "vault/caps/**"

    /**
     * Providers in [json] hosted on [device], identified by `hostedOn.deviceId` — not the Zenoh reply key
     * (a GET of [WILDCARD] may come back with the query selector as the reply key).
     */
    fun forDevice(json: String, device: String): List<Provider>? =
        parse(json).getOrNull()?.filter { it.device == device }?.takeIf { it.isNotEmpty() }

    /** The [CapsOutdatedException] for a JSON caps document that is not schemaVersion 3, else null. */
    fun outdated(json: String): CapsOutdatedException? {
        val root = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return null
        if (!root.has("schemaVersion") && !root.has("@graph")) return null
        return if (root.optInt("schemaVersion", -1) == SCHEMA) null else CapsOutdatedException(root.opt("schemaVersion")?.toString() ?: "?")
    }

    fun parse(json: String): Result<List<Provider>> = runCatching {
        val root = JSONObject(json)
        outdated(json)?.let { throw it }
        val arr = root.optJSONArray("@graph") ?: JSONArray()
        val nodes = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val models = nodes.mapNotNull(CapsModels::node).associateBy { it.key }
        val byIri = nodes.associateBy { CapsTriples.idIri(stringOrFirst(it, "@id")) }
        AskProviderGraph.liveRows(json).mapNotNull { row -> provider(row, byIri[row.iri], models) }
    }

    private fun provider(row: AskProviderRow, node: JSONObject?, models: Map<String, ChatModelInfo>): Provider? {
        val device = row.device.takeIf { it.isNotBlank() } ?: return null
        val o = node ?: JSONObject()
        val comment = o.optString("comment")
        fun model(key: String) = models[key]?.takeIf { it.device == device } ?: CapsModels.node(
            JSONObject().put("@id", key).put("@type", "ChatModel").put("hostedOn", JSONObject().put("deviceId", device)),
        )
        val serves = row.servesModel?.let(::localName)
        // Advertised order when the node lists them, else the graph's (sorted) set.
        val listed = strings(o.optJSONArray("availableModel")).map(::localName)
        val fromGraph = row.availableModels.map(::localName)
        val available = (listed.filter { it in fromGraph } + fromGraph).distinct().mapNotNull(::model)
        val live = serves?.let(::model)?.let { m ->
            if (models[m.key] == null) CapsModels.liveLabelFromComment(comment)?.let { m.copy(label = it) } ?: m else m
        }
        return Provider(
            id = row.workerId,
            device = device,
            kind = row.kind,
            title = row.label ?: row.workerId,
            description = comment,
            // Advertised order when the node lists them (the graph gives a set).
            skills = row.skills.map(::localName).let { set ->
                (strings(o.optJSONArray("providesSkill")).map(::localName).filter { it in set } + set).distinct()
            },
            endpoint = row.endpoint.orEmpty(),
            transport = row.transport?.let(::localName).orEmpty(),
            scope = localName(o.optString("scope")),
            access = localName(o.optString("accessMode")),
            ready = o.optBoolean("ready", false),
            nCtx = positive(o, "nCtx"),
            maxTokensSuggest = positive(o, "maxTokensSuggest"),
            linkBase = o.optString("linkBase").ifBlank { null },
            servesModel = serves,
            availableModels = available,
            liveModel = live,
            launchCommand = CapsModels.command(o.optString("launchCommand").ifBlank { null }, comment),
            askPriority = row.askPriority,
            iri = row.iri,
        )
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }

    private fun positive(o: JSONObject, key: String): Int? = if (o.isNull(key)) null else o.optInt(key, 0).takeIf { it > 0 }

    /** Compact name, or the last path / fragment segment of an IRI. */
    internal fun localName(raw: String): String {
        val s = raw.trim()
        val cut = maxOf(s.lastIndexOf('#'), s.lastIndexOf('/'))
        return if (cut >= 0 && cut < s.length - 1) s.substring(cut + 1) else s
    }

    private fun stringOrFirst(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        val v = o.get(key)
        return when (v) {
            is JSONArray -> if (v.length() == 0) "" else v.optString(0)
            else -> v.toString()
        }
    }
}

/** Availability of one provider right now. [routable] ones are tried by Ask (Unknown still gets a `/health` check). */
enum class Availability(val label: String, val routable: Boolean) {
    Available("available", true),
    Unknown("unknown", true),
    Offline("offline", false),
    Disabled("disabled", false),
    NoSkill("no skill", false),
}

/** Last `/health` result for a device, with the time it was taken. */
data class HealthSample(val ok: Boolean, val detail: String, val atMs: Long)

/**
 * Pluggable availability source: `null` = no opinion, so the next source decides. Temporary S24 sources are
 * hardcoded below (per-provider "Don't use for Ask", TowerX/Nitro5 presence + `/health`); a Zenoh caps manifest overrides them.
 */
fun interface AvailabilitySource {
    fun availability(p: Provider): Availability?
}

object ProviderAvailability {
    /** A health result older than this says nothing any more. */
    const val HEALTH_TTL_MS = 60_000L

    /** On-device providers need nothing from the network. */
    val local = AvailabilitySource { p -> if (p.scope == Provider.SCOPE_LOCAL) Availability.Available else null }

    /** Providers the user turned off with "Don't use for Ask" (keyed by provider id). */
    fun settingsSwitch(s: AskSettings) = AvailabilitySource { p ->
        if (p.id in s.excludedProviderIds) Availability.Disabled else null
    }

    /** Zenoh presence token `vault/presence/<device>`: a token known gone means offline; alive says nothing more. */
    fun presence(alive: (String) -> Boolean?) = AvailabilitySource { p -> if (alive(p.device) == false) Availability.Offline else null }

    /** The device's own caps manifest (`ready`) overrides the temporary probes below it. */
    val manifest = AvailabilitySource { p -> if (p.fromSettings) null else if (p.ready) Availability.Available else Availability.Offline }

    /** Temporary S24 logic: the last `/health` probe (TowerX and Nitro5 alike), if still fresh. */
    fun health(sample: (String) -> HealthSample?, now: () -> Long) = AvailabilitySource { p ->
        sample(p.device)?.takeIf { now() - it.atMs <= HEALTH_TTL_MS }?.let { if (it.ok) Availability.Available else Availability.Offline }
    }

    /** Standard chain, strongest first. */
    fun chain(
        s: AskSettings,
        alive: (String) -> Boolean? = { null },
        sample: (String) -> HealthSample? = { null },
        now: () -> Long = System::currentTimeMillis,
    ): List<AvailabilitySource> = listOf(local, settingsSwitch(s), presence(alive), manifest, health(sample, now))

    fun of(p: Provider, wanted: Set<String>, sources: List<AvailabilitySource>): Availability {
        val base = sources.firstNotNullOfOrNull { it.availability(p) } ?: Availability.Unknown
        return if (base.routable && p.kind == Provider.TYPE_CHAT && !p.hasSkills(wanted)) Availability.NoSkill else base
    }
}


/** Why a provider is not in the try-list. */
data class Skipped(val provider: Provider, val reason: String)

/** Ordered chat providers to try, plus the ones left out and why. */
data class Routing(val order: List<Provider>, val skipped: List<Skipped>)

/**
 * Provider choice without a host order in code (note: "do not prefer any LLM provider").
 *  1. A provider the user pinned in the panel goes first.
 *  2. Then every available chat provider by `zorg:askPriority` (bundled ontology; lower first, none last), then by id.
 * Providers whose [Availability] is not routable (offline, disabled, no skill) are never tried; a pinned provider that
 * goes offline is simply skipped. Unknown ones are tried, since `/health` still runs before each chat.
 */
object ProviderRouting {
    /**
     * Device whose provider gets the 1024-token cap when neither `maxTokensSuggest` nor `nCtx` is known ([options]).
     * A device hardcode kept from before caps v3 (sizing only, not routing order).
     */
    const val NITRO_DEVICE = "nitro5"

    /** TowerX: its /health results also feed the TowerX power monitor (not a routing preference). */
    const val TOWERX_DEVICE = "towerx"

    /**
     * Chat providers for devices without a caps manifest: the bundled ontology's static Ask providers (worker id,
     * skills, priority), with the URL from [devices] ([DeviceUrls]) when the registry lists the host, else the
     * ontology's endpoint. A registry chat host the ontology has no provider for gets a generic `<device>-qwen` entry.
     */
    fun fromRegistry(
        devices: List<com.vaulthome.app.devices.RegDevice>,
        suffix: String = TailnetUrls.FALLBACK_SUFFIX,
        rows: List<AskProviderRow> = AskProviderGraph.staticRows(),
    ): List<Provider> {
        val chat = rows.filter { it.kind == Provider.TYPE_CHAT && it.device.isNotBlank() }
        val fromRows = chat.map { r ->
            val d = devices.firstOrNull { it.id == r.device }
            val urls = d?.takeIf(DeviceUrls::isChatHost)?.let { DeviceUrls.resolve(it.id, suffix, it) }
            Provider(
                id = r.workerId, device = r.device, kind = r.kind, title = r.label ?: "${d?.name?.ifBlank { null } ?: r.device} chat proxy",
                description = if (urls != null) "From ${urls.source.name.lowercase()} URL (no caps manifest yet)" else "From the bundled ontology (no caps manifest yet)",
                skills = r.skills.map(ProviderManifest::localName),
                endpoint = urls?.let { "${it.primary}/v1/chat/completions" } ?: r.endpoint.orEmpty(),
                transport = r.transport?.let(ProviderManifest::localName) ?: Provider.TRANSPORT_PROXY,
                scope = Provider.SCOPE_TAILNET, access = Provider.ACCESS_READ_ONLY,
                ready = true, nCtx = null, maxTokensSuggest = null, fromSettings = true, lanUrl = urls?.lan,
                capsSource = CapsSource.Registry, capsAtMs = null, capsStale = false, deviceName = d?.name?.ifBlank { null },
                servesModel = r.servesModel?.let(ProviderManifest::localName), askPriority = r.askPriority, iri = r.iri,
            )
        }
        val covered = chat.map { it.device }.toSet()
        val generic = devices.filter(DeviceUrls::isChatHost).filter { it.id !in covered }.map { d ->
            val urls = DeviceUrls.resolve(d.id, suffix, d)
            Provider(
                id = "${d.id}-qwen", device = d.id, kind = Provider.TYPE_CHAT, title = "${d.name.ifBlank { d.id }} chat proxy",
                description = "From ${urls.source.name.lowercase()} URL (no caps manifest yet)",
                skills = listOf(Skills.VAULT), endpoint = "${urls.primary}/v1/chat/completions",
                transport = Provider.TRANSPORT_PROXY, scope = Provider.SCOPE_TAILNET, access = Provider.ACCESS_READ_ONLY,
                ready = true, nCtx = null, maxTokensSuggest = null, fromSettings = true, lanUrl = urls.lan,
                capsSource = CapsSource.Registry, capsAtMs = null, capsStale = false, deviceName = d.name.ifBlank { null },
            )
        }
        return fromRows + generic
    }

    /**
     * Manifest providers win per device; the bundled ontology / registry fills devices without a manifest, except
     * [outdated] ones (caps v2: they get no providers until updated); the on-device index is always listed.
     */
    fun all(
        manifests: Map<String, List<Provider>>,
        s: AskSettings = AskSettings(),
        localDevice: String = "s24",
        registry: List<com.vaulthome.app.devices.RegDevice> = com.vaulthome.app.devices.DeviceRegistryJson.bundled().devices,
        suffix: String = TailnetUrls.FALLBACK_SUFFIX,
        outdated: Set<String> = emptySet(),
    ): List<Provider> {
        val settings = fromRegistry(registry, suffix).filter { it.device !in manifests && it.device !in outdated }
        val localGemma = Provider(
            id = "$localDevice-gemma", device = localDevice, kind = Provider.TYPE_SEARCH_INDEX, title = "Local EmbeddingGemma index",
            description = "On-device embedding search only", skills = listOf(Skills.SEARCH), endpoint = "", transport = Provider.TRANSPORT_INDEX,
            scope = Provider.SCOPE_LOCAL, access = Provider.ACCESS_READ_ONLY, ready = true, nCtx = null, maxTokensSuggest = null,
        )
        val names = registry.associate { it.id to it.name }
        return ((manifests.filterKeys { it !in outdated }.values.flatten() + settings).filter { it.device != localDevice || it.isAskProvider } + localGemma)
            .map { p -> if (p.deviceName == null) names[p.device]?.takeIf { it.isNotBlank() }?.let { p.copy(deviceName = it) } ?: p else p }
    }

    /** Ids of the remote chat providers (what "Remote" in the Ask switch can reach). */
    fun remoteChatIds(providers: List<Provider>): Set<String> =
        providers.filter { it.isChat && it.scope != Provider.SCOPE_LOCAL }.map { it.id }.toSet()

    fun route(
        providers: List<Provider>,
        pinnedId: String?,
        wanted: Set<String> = setOf(Skills.VAULT),
        availability: (Provider) -> Availability = { Availability.Unknown },
    ): Routing {
        val skipped = mutableListOf<Skipped>()
        val usable = providers.filter { it.isChat }.filter { p ->
            val a = availability(p)
            if (!a.routable) skipped += Skipped(p, if (a == Availability.NoSkill) "no ${(wanted - p.skills.toSet()).joinToString("/")} skill" else a.label)
            a.routable
        }.sortedWith(compareBy<Provider>({ it.askPriority ?: Int.MAX_VALUE }, { it.id }))
        val first = usable.firstOrNull { it.id == pinnedId }
        val order = if (first == null) usable else listOf(first) + usable.filter { it !== first }
        return Routing(order, skipped)
    }

    /**
     * Request sizing. [Provider.maxTokensSuggest] always wins when present.
     * If `nCtx` is unknown and no suggest is given, only the [NITRO_DEVICE] provider gets today's 1024 cap (and the UI
     * note); every other provider omits `max_tokens` so the server decides.
     */
    fun options(p: Provider, wanted: Set<String>): Pair<ChatOptions, String?> {
        val skills = if (wanted == setOf(Skills.VAULT)) null else wanted.sorted()
        val appliedFallback = p.maxTokensSuggest == null && p.nCtx == null && p.device == NITRO_DEVICE
        val max = p.maxTokensSuggest ?: if (appliedFallback) Provider.DEFAULT_MAX_TOKENS else null
        val note = if (appliedFallback) "nCtx unknown: using ${Provider.DEFAULT_MAX_TOKENS} tokens" else null
        return ChatOptions(max, skills) to note
    }
}
