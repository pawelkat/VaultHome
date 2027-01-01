package com.vaulthome.app.caps

import android.content.Context
import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.zorg.ZorgOntologyAssets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Addresses VaultHome already knows for devices. No address is derived from a device id. */
class DeviceStreamHosts {
    private val data = LinkedHashMap<String, MutableList<String>>()

    fun add(device: String?, raw: String?) {
        if (device.isNullOrBlank() || raw.isNullOrBlank()) return
        val h = CameraCapsBuilder.cleanHost(raw)
        if (h == null) return
        val list = data.getOrPut(CameraCapsBuilder.normalize(device)) { ArrayList() }
        if (h !in list) list += h
    }

    fun merge(other: Map<String, List<String>>) {
        for ((k, vs) in other) for (v in vs) add(k, v)
    }

    fun map(): Map<String, List<String>> = data.mapValues { it.value.toList() }

    fun ontology(text: String) {
        val doc = runCatching { Turtle.parse(text) }.getOrNull() ?: return
        val routers = LinkedHashMap<String, MutableList<String>>()
        val routerHosts = LinkedHashMap<String, MutableList<String>>()
        val alias = LinkedHashMap<String, String>()
        for (t in doc.triples) {
            val s = t.subject.resolvedIri ?: continue
            val p = t.predicate.resolvedIri ?: continue
            if (!p.startsWith(VAULT_NS)) continue
            val prop = p.removePrefix(VAULT_NS)
            if (prop == "hostedOn") {
                t.obj.resolvedIri?.let { routerHosts.getOrPut(s) { ArrayList() } += it }
            } else if (prop == "locator") {
                routers.getOrPut(s) { ArrayList() } += OntologyTerms.literalText(t.obj.display)
            } else if (prop == "deviceId") {
                alias[s] = OntologyTerms.literalText(t.obj.display)
            } else if (prop in deviceFields) {
                add(s, OntologyTerms.literalText(t.obj.display))
            }
        }
        for ((r, locators) in routers) for (host in routerHosts[r].orEmpty()) for (l in locators) add(host, l)
        for ((s, d) in alias) {
            val values = data[CameraCapsBuilder.normalize(s)]?.toList().orEmpty()
            for (v in values) add(d, v)
        }
    }

    fun shared(text: String) {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return
        fun entry(fallback: String?, o: JSONObject) {
            val id = (o.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: fallback
            add(id, o.opt("tailnetName") as? String)
            add(id, o.opt("endpoint") as? String)
            strings(o.opt("listen")).forEach { add(id, it) }
            for (k in deviceFields) if (k != "tailnetName") strings(o.opt(k)).forEach { add(id, it) }
        }
        root.optJSONArray("routers")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { entry(null, it) }
        }
        root.optJSONObject("devices")?.let { d ->
            for (k in d.keys().asSequence().toList()) d.optJSONObject(k)?.let { entry(k, it) }
        }
    }

    /** Reads only the device's own address fields and its Zenoh listeners; connectEndpoints are remote routers. */
    fun caps(raw: String) {
        if (deviceFields.none { raw.contains(it) } && !raw.contains("listenEndpoints")) return
        val root: Any = runCatching { JSONObject(raw) }.getOrNull()
            ?: runCatching { JSONArray(raw) }.getOrNull() ?: return
        val arr = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("@graph") ?: JSONArray().put(root)
            else -> return
        }
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i) ?: continue
            val types = strings(n.opt("@type")).map { OntologyTerms.localName(it) }
            if ("ZenohSession" in types) {
                val h = listOf("hostedOn", "vault:hostedOn", VAULT_NS + "hostedOn").map { n.opt(it) }.firstOrNull { it != null }
                val hosted = if (h is JSONArray) (0 until h.length()).map { h.opt(it) } else listOf(h)
                val ids = hosted.flatMap { v ->
                    when (v) {
                        is String -> listOf(v)
                        is JSONObject -> listOfNotNull(v.opt("@id") as? String, v.opt("deviceId") as? String)
                        else -> emptyList()
                    }
                }
                for (id in ids) for (l in strings(n.opt("listenEndpoints"))) add(id, l)
            } else if ("CameraStream" !in types && ("Device" in types || "Camera" in types || n.has("deviceId"))) {
                val ids = listOfNotNull(n.opt("@id") as? String, n.opt("deviceId") as? String)
                for (k in deviceFields) for (v in strings(n.opt(k))) for (id in ids) add(id, v)
            }
        }
    }

    fun caps(doc: CapsDoc) {
        for (n in CapsRules.flatten(doc.nodes)) {
            val r = { key: String -> CameraCapsBuilder.refs(n, key) }
            if (n.hasType("ZenohSession")) {
                for (id in r("hostedOn")) for (l in r("listenEndpoints")) add(id, l)
            } else if (!n.hasType("CameraStream") && (n.hasType("Device") || n.hasType("Camera") || r("deviceId").isNotEmpty())) {
                val ids = listOfNotNull(n.id) + r("deviceId")
                for (k in deviceFields) for (v in r(k)) for (id in ids) add(id, v)
            }
        }
    }

    companion object {
        val deviceFields = listOf("tailnetName", "tailnetIp", "tailnetIP", "tailscaleIp", "ipAddress", "ipv4Address", "lanIp", "lanAddress")

        private fun strings(v: Any?): List<String> = when (v) {
            is String -> listOf(v)
            is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it) as? String }
            else -> emptyList()
        }

        /** MagicDNS, tailnet IP, LAN IP, then any other recorded host name. */
        fun rank(host: String): Int {
            val h = host.lowercase().removePrefix("[").removeSuffix("]").trimEnd('.')
            if (h.endsWith(".ts.net")) return 0
            val parts = h.split('.').map { it.toIntOrNull() }
            if (parts.size == 4 && parts.all { it != null && it in 0..255 }) {
                val a = parts[0]!!
                val b = parts[1]!!
                if (a == 100 && b in 64..127) return 1
                if (a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)) return 2
                return 4
            }
            if (h.startsWith("fd7a:115c:a1e0:")) return 1
            if (h.contains(':')) {
                return if (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) 2 else 4
            }
            return if (h.endsWith(".local") || h.endsWith(".lan")) 3 else 4
        }

        fun best(candidates: Collection<String>): String? {
            // minByOrNull keeps the first candidate when ranks are equal.
            return candidates.mapNotNull(CameraCapsBuilder::cleanHost).minByOrNull(::rank)
        }
    }
}

/** Loads address data from the bundled ontology, the vault's ontology and the vault's shared endpoint list. */
internal object DeviceStreamHostLoader {

    private val mutex = Mutex()
    private var cached: Map<String, List<String>>? = null
    private var cachedAt = 0L
    private var cachedRoot: String? = null

    fun current(): Map<String, List<String>> = cached.orEmpty()

    suspend fun load(context: Context): Map<String, List<String>> = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? com.vaulthome.app.VaultHomeApp ?: return@withContext emptyMap()
        mutex.withLock {
            val store = app.graph.store
            val root = store.treeUri()?.toString()
            val now = android.os.SystemClock.elapsedRealtime()
            val old = cached
            if (old != null && root == cachedRoot && now - cachedAt < 15_000L) return@withLock old
            val out = DeviceStreamHosts()
            val source = VaultOntologySource(app, store)
            val vaultFiles = runCatching { source.files() }.getOrDefault(emptyList())
                .filter { CapsOntologyLoader.isTermFile(it.path) }
                .sortedBy { it.path }
            for (f in vaultFiles) runCatching { f.read()?.let(out::ontology) }
            runCatching {
                source.readFile(listOf("app_settings", "VaultEvents", "endpoints.json"))?.let(out::shared)
            }
            for (f in ZorgOntologyAssets.ASK_INSTANCES) {
                runCatching {
                    app.assets.open("ontology/$f").use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()?.let(out::ontology)
            }
            out.map().also {
                cached = it
                cachedAt = now
                cachedRoot = root
            }
        }
    }
}
