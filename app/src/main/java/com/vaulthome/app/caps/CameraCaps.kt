package com.vaulthome.app.caps

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class CameraLine(val label: String, val value: String)

data class CameraStreamInfo(
    val id: String,
    val title: String,
    val lines: List<CameraLine>,
    /** A complete credential-free URL, or the endpoint parts published when no host is known. */
    val address: String?,
    val isFullUrl: Boolean,
    /** Complete URL that an external player can open. */
    val openUrl: String?,
    val state: String?,
    val stateLabel: String?,
    /** Why only endpoint parts are shown. */
    val addressNote: String? = null,
    val resolution: String? = null,
    val codec: String? = null,
    val protocol: String? = null,
)

data class CameraInfo(
    val id: String,
    val title: String,
    val lines: List<CameraLine>,
    val streams: List<CameraStreamInfo>,
)

data class CameraCaps(
    val cameras: List<CameraInfo> = emptyList(),
    /** Streams whose camera is absent from the document. */
    val otherStreams: List<CameraStreamInfo> = emptyList(),
) {
    val isEmpty: Boolean get() = cameras.isEmpty() && otherStreams.isEmpty()
    val streams: List<CameraStreamInfo> get() = cameras.flatMap { it.streams } + otherStreams

    fun summary(): String = buildList {
        if (cameras.isNotEmpty()) add(cameras.size.toString() + if (cameras.size == 1) " camera" else " cameras")
        if (streams.isNotEmpty()) add(streams.size.toString() + if (streams.size == 1) " stream" else " streams")
    }.joinToString(" · ")
}

/** Removes credentials from camera-related caps. Credential-free documents are returned unchanged. */
object CameraCredentials {
    private val userInfo = Regex("""(?i)\b([a-z][a-z0-9+.-]*://)[^\s/?#]*@""")
    private val bareUserInfo = Regex("""(?i)(?<![\w@/])[^\s/:@?#]+:[^\s/@?#]+@(?=[\w\[])""")
    private val sensitiveParam = Regex(
        """(?i)(^|[?&;#\s])(password|passwd|pwd|pass|token|access_token|key|api_key|apikey|secret|auth|username|user)=[^&#;\s]*""",
    )
    private val sensitiveKey = Regex("""(?i)^(password|passwd|pwd|pass|token|access_token|api_key|apikey|secret|auth|credentials|username)$""")

    fun isSensitiveKey(key: String): Boolean = sensitiveKey.matches(OntologyTerms.localName(key))

    fun redact(s: String): String {
        var out = userInfo.replace(s) { it.groupValues[1] }
        out = bareUserInfo.replace(out, "")
        return sensitiveParam.replace(out) { m ->
            val sep = m.groupValues[1]
            if (sep.isEmpty() || sep[0].isWhitespace()) "" else sep
        }
    }

    private val cameraTypes = setOf("Camera", "CameraStream", "Place", "Software", "SoftwareRelease", "Device")

    private fun types(o: JSONObject): List<String> = when (val t = o.opt("@type")) {
        is String -> listOf(OntologyTerms.localName(t))
        is JSONArray -> (0 until t.length()).map { OntologyTerms.localName(t.optString(it)) }
        else -> emptyList()
    }

    private fun hasCamera(n: JSONObject) = types(n).any { it in cameraTypes }

    private fun clean(v: Any?): Any? = when (v) {
        is String -> redact(v)
        is JSONArray -> JSONArray().also { out -> for (i in 0 until v.length()) out.put(clean(v.opt(i)) ?: JSONObject.NULL) }
        is JSONObject -> JSONObject().also { out ->
            for (k in v.keys().asSequence().toList()) if (!isSensitiveKey(k)) out.put(k, clean(v.opt(k)) ?: JSONObject.NULL)
        }
        else -> v
    }

    /** Sanitizes camera-related nodes before a caps document is kept in memory or persisted. */
    fun sanitize(raw: String): String {
        if (!raw.contains("Camera") && !cameraTypes.any { raw.contains(it) }) return raw
        val root: Any = runCatching { JSONObject(raw.trim()) }.getOrNull()
            ?: runCatching { JSONArray(raw.trim()) }.getOrNull()
            ?: return raw
        val graph: JSONArray? = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("@graph")
            else -> null
        }
        if (graph == null) {
            val o = root as JSONObject
            if (!hasCamera(o)) return raw
            val c = clean(o)
            return if (same(c, o)) raw else c.toString()
        }
        var changed = false
        for (i in 0 until graph.length()) {
            val o = graph.optJSONObject(i) ?: continue
            if (!hasCamera(o)) continue
            val c = clean(o)
            if (!same(c, o)) {
                graph.put(i, c)
                changed = true
            }
        }
        return if (changed) root.toString() else raw
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is JSONObject && b is JSONObject -> {
            val ka = a.keys().asSequence().toSet()
            val kb = b.keys().asSequence().toSet()
            ka == kb && ka.all { same(a.opt(it), b.opt(it)) }
        }
        a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { same(a.opt(it), b.opt(it)) }
        else -> a == b
    }
}

/** Cameras and streams for one device, gathered from its own caps and from caps published by other devices. */
object CameraCapsBuilder {
    /** [publisher] is the device whose caps these are. */
    data class Source(val publisher: String?, val doc: CapsDoc)

    fun normalize(id: String): String = id.trim().removePrefix(VAULT_ID_NS).removePrefix("vid:")

    fun vocab(v: String): String {
        val s = v.trim().removePrefix(VAULT_NS).removePrefix("vault:")
        return if (s.startsWith("http")) OntologyTerms.localName(s) else s
    }

    fun relevant(raw: String): Boolean = raw.contains("Camera")

    private fun matches(actual: String, key: String) =
        actual == key || actual == "vault:" + key || actual == VAULT_NS + key

    private fun wire(v: CapsValue): String = when (v) {
        is CapsValue.Link -> v.iri
        is CapsValue.Term -> v.wire
        else -> v.text
    }

    fun refs(n: CapsNode, key: String): List<String> {
        val out = ArrayList<String>()
        val fields = n.fields.filter { matches(it.key, key) || it.iri == VAULT_NS + key }
        for (f in fields) for (v in f.values) {
            val s = if (v is CapsValue.Embedded) v.props["@id"] ?: v.props["deviceId"]?.let { VAULT_ID_NS + it } else wire(v)
            if (!s.isNullOrBlank()) out += s
        }
        // The parser removes list fields it nests under a node; the wire values remain.
        for ((k, values) in n.wire) {
            if (!matches(k, key)) continue
            val embedded = fields.filter { it.key == k }.flatMap { it.values }.filterIsInstance<CapsValue.Embedded>()
            for (s in values) if (s.isNotBlank() && embedded.none { it.text == s }) out += s
        }
        return out.distinct()
    }

    private fun id(n: CapsNode): String = n.id ?: n.shortId.ifEmpty { n.title }

    fun of(
        sources: List<Source>,
        devices: Collection<String>,
        terms: OntologyTerms = CapsOntologyLoader.bundledTerms,
        hosts: Map<String, String> = emptyMap(),
        deviceHosts: Map<String, List<String>> = emptyMap(),
        includeAll: Boolean = false,
    ): CameraCaps {
        val wanted = devices.filter { it.isNotBlank() }.map(::normalize).toSet()
        val cameras = LinkedHashMap<String, CameraInfo>()
        val others = LinkedHashMap<String, CameraStreamInfo>()
        val seenStreams = HashSet<String>()
        val known = DeviceStreamHosts()
        known.merge(deviceHosts)
        for ((k, v) in hosts) known.add(k, v)
        if (sources.isNotEmpty()) for (src in sources) runCatching { known.caps(src.doc) }
        val addresses = known.map()
        // Sources are in priority order: the first copy of a node wins.
        for (src in sources) {
            val part = runCatching { one(src, wanted, terms, addresses, includeAll) }.getOrDefault(CameraCaps())
            for (c in part.cameras) {
                val ck = cameras.keys.firstOrNull { normalize(it) == normalize(c.id) } ?: c.id
                val fresh = c.streams.filter { seenStreams.add(normalize(it.id)) }
                val old = cameras[ck]
                cameras[ck] = if (old == null) c.copy(streams = fresh) else old.copy(streams = old.streams + fresh)
            }
            for (s in part.otherStreams) if (seenStreams.add(normalize(s.id))) others[s.id] = s
        }
        return CameraCaps(cameras.values.toList(), others.values.toList())
    }

    private fun one(src: Source, wanted: Set<String>, terms: OntologyTerms, hosts: Map<String, List<String>>, includeAll: Boolean = false): CameraCaps {
        val nodes = CapsRules.flatten(src.doc.nodes)
        if (nodes.none { it.hasType("Camera") || it.hasType("CameraStream") }) return CameraCaps()
        val byId = LinkedHashMap<String, CapsNode>()
        nodes.forEach { n -> n.id?.let { byId[normalize(it)] = n } }
        val aliases = LinkedHashMap(byId)
        nodes.filter { it.hasType("Device") || it.hasType("Camera") }.forEach { n ->
            refs(n, "deviceId").firstOrNull()?.let { aliases.putIfAbsent(normalize(it), n) }
        }
        fun node(ref: String?): CapsNode? = ref?.let { byId[normalize(it)] ?: aliases[normalize(it)] }
        fun R(s: String) = CameraCredentials.redact(s)
        fun first(n: CapsNode, key: String): String? = refs(n, key).firstOrNull()
        fun cap(s: String) = s.replaceFirstChar { it.titlecase() }
        fun label(key: String, fallback: String = key): String =
            cap(terms.propertyForJsonField(key)?.let(terms::label) ?: terms.label(VAULT_NS + key) ?: fallback)
        fun termLabel(v: String, fallback: String = v): String {
            val local = vocab(v)
            return terms.label(VAULT_NS + local) ?: terms.termForJsonValue(local)?.let(terms::label) ?: fallback
        }
        fun name(ref: String): String = R(
            node(ref)?.let { n ->
                val typeLabels = n.types.map { it.label }
                if (n.title in typeLabels) terms.label(n.id ?: "") ?: n.title else n.title
            } ?: terms.label(ref) ?: normalize(ref),
        )
        fun names(n: CapsNode, key: String): String? =
            refs(n, key).map(::name).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { null }

        val expanded = HashSet(wanted)
        for (w in wanted) {
            val n = aliases[w] ?: continue
            n.id?.let { expanded += normalize(it) }
            refs(n, "deviceId").forEach { expanded += normalize(it) }
        }
        fun mine(ref: String?): Boolean {
            if (ref == null) return false
            if (normalize(ref) in expanded) return true
            val n = aliases[normalize(ref)] ?: return false
            return (n.id != null && normalize(n.id) in expanded) || refs(n, "deviceId").any { normalize(it) in expanded }
        }
        fun anyMine(n: CapsNode, key: String) = refs(n, key).any(::mine)
        val publisher = normalize(src.publisher.orEmpty()).let { p ->
            if (p !in expanded && p.endsWith("-hub")) p.removeSuffix("-hub") else p
        } in expanded

        fun ownCamera(c: CapsNode): Boolean =
            (c.id != null && mine(c.id)) ||
                (c.hasType("Device") && refs(c, "deviceId").any(::mine)) ||
                anyMine(c, "builtInto")

        val streamNodes = nodes.filter { s ->
            if (!s.hasType("CameraStream")) return@filter false
            if (includeAll) return@filter true
            val cameraRef = first(s, "streamOf")
            val camera = node(cameraRef)
            anyMine(s, "servedBy") || anyMine(s, "proxiedBy") || mine(cameraRef) ||
                (camera != null && ownCamera(camera)) ||
                (publisher && refs(s, "servedBy").isEmpty() && refs(s, "proxiedBy").isEmpty() && camera == null)
        }

        val selected = LinkedHashMap<String, CapsNode>()
        for (c in nodes.filter { it.hasType("Camera") }) {
            if (includeAll || ownCamera(c) || (publisher && c.id == null && refs(c, "builtInto").isEmpty())) selected[normalize(id(c))] = c
        }
        for (s in streamNodes) {
            val c = node(first(s, "streamOf")) ?: continue
            if (c.hasType("Camera")) selected.putIfAbsent(normalize(id(c)), c)
        }

        fun location(start: String?): String? {
            if (start == null) return null
            val chain = ArrayList<String>()
            val seen = HashSet<String>()
            var cur: String? = start
            while (cur != null && seen.add(normalize(cur))) {
                chain += name(cur)
                cur = node(cur)?.let { first(it, "withinPlace") }
            }
            // Most general place first.
            return chain.reversed().joinToString(" › ").ifEmpty { null }
        }

        fun valueTexts(n: CapsNode, keys: List<String>): String? {
            for (k in keys) {
                val vals = refs(n, k)
                if (vals.isNotEmpty()) return vals.joinToString(", ") { v ->
                    val f = n.fields.firstOrNull { matches(it.key, k) }
                    R(f?.values?.firstOrNull { wire(it) == v }?.text ?: terms.label(v) ?: v)
                }
            }
            return null
        }

        fun targets(s: CapsNode): List<String> {
            val proxies = refs(s, "proxiedBy")
            if (proxies.isNotEmpty()) return proxies
            val servers = refs(s, "servedBy")
            if (servers.isNotEmpty()) return servers
            val camera = node(first(s, "streamOf"))
            val cameraDevice = camera?.let { first(it, "builtInto") ?: if (it.hasType("Device")) it.id else null }
            return listOfNotNull(cameraDevice ?: src.publisher?.takeIf { it.isNotBlank() })
        }

        fun hostFor(s: CapsNode): String? {
            first(s, "streamHost")?.let(::cleanHost)?.let { return it }
            for (target in targets(s)) {
                val sn = node(target)
                val keys = LinkedHashSet<String>()
                keys += normalize(target)
                sn?.id?.let { keys += normalize(it) }
                sn?.let { refs(it, "deviceId").forEach { d -> keys += normalize(d) } }
                // Collected listeners are the device's own; connectEndpoints name remote routers.
                DeviceStreamHosts.best(keys.flatMap { hosts[it].orEmpty() })?.let { return it }
            }
            // No fallback from a proxy to the server: the proxy is the machine the client connects to.
            return null
        }

        fun stream(s: CapsNode): CameraStreamInfo {
            val lines = ArrayList<CameraLine>()
            fun add(l: String, v: String?) { if (!v.isNullOrBlank()) lines += CameraLine(l, R(v)) }

            val protocols = refs(s, "streamProtocol").joinToString(", ") { p ->
                termLabel(p, vocab(p).removePrefix("Protocol").uppercase())
            }
            val format = valueTexts(s, listOf("streamFormat", "videoFormat", "streamCodec", "codec", "mimeType"))
            add(
                if (protocols.isEmpty()) "Format" else label("streamProtocol", "Protocol"),
                listOf(protocols, format.orEmpty()).filter { it.isNotBlank() }.distinct().joinToString(" · "),
            )

            val w = first(s, "streamWidth") ?: first(s, "width")
            val h = first(s, "streamHeight") ?: first(s, "height")
            val resolution = valueTexts(s, listOf("streamResolution", "videoResolution", "resolution"))
                ?: if (w != null && h != null) "$w × $h" else null
            val fps = first(s, "streamFps") ?: first(s, "fps") ?: first(s, "frameRate") ?: first(s, "framesPerSecond")
            add(
                if (fps == null) "Resolution" else if (resolution == null) "Frame rate" else "Resolution / frame rate",
                listOfNotNull(resolution, fps?.let { "$it fps" }).joinToString(" · "),
            )

            add(label("servedBy", "Served by"), names(s, "servedBy"))
            add(label("proxiedBy", "Proxied by"), names(s, "proxiedBy"))

            val releaseRef = first(s, "streamRelease")
            val release = node(releaseRef)
            val softwareRef = first(s, "streamSoftware") ?: release?.let { first(it, "releaseOf") }
            val software = softwareRef?.let(::name)
            val releaseLabel = releaseRef?.let(::name)
            val version = release?.let { first(it, "softwareVersion") }
            val combined = when {
                software == null && releaseLabel == null -> null
                software == null ->
                    if (version != null && releaseLabel != null && version !in releaseLabel) "$releaseLabel · $version" else releaseLabel
                version != null -> "$software · $version"
                releaseLabel != null && releaseLabel != software -> "$software · $releaseLabel"
                else -> software
            }
            add(if (software != null) "Software" else label("streamRelease", "Software release"), combined)

            val explicit = first(s, "streamUrl") ?: first(s, "url")
            val scheme = first(s, "streamScheme")?.trim()?.lowercase()
            val portText = first(s, "streamPort")
            val port = portText?.toIntOrNull()?.takeIf { it in 1..65535 }
            val path = first(s, "streamPath")?.let { R(it) }
            var full: String? = null
            var partial: String? = null
            var note: String? = null
            if (explicit != null) {
                val cleaned = cleanUrl(explicit)
                if (cleaned.substringBefore("://", "").lowercase() in SCHEMES) full = cleaned
            } else if (scheme != null || portText != null || path != null) {
                val host = hostFor(s)
                val safePath = path == null || (path.startsWith("/") && path.none { it.isWhitespace() || it == '@' || it == '#' })
                if (scheme != null && scheme in SCHEMES && host != null && safePath && (portText == null || port != null)) {
                    val hh = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                    full = cleanUrl("$scheme://$hh" + (port?.let { ":$it" } ?: "") + (path ?: ""))
                } else {
                    note = if (host == null) {
                        val ts = targets(s)
                        if (ts.isEmpty()) "No address known for this stream" else "No address known for " + ts.map(::name).distinct().joinToString(", ")
                    } else {
                        "The published endpoint parts do not form a complete stream URL."
                    }
                    partial = buildList {
                        if (scheme != null && scheme in SCHEMES) add(scheme)
                        if (port != null) add("port $port")
                        if (!path.isNullOrBlank()) add(path)
                    }.joinToString(" · ").ifEmpty { null }
                }
            }

            val rawState = first(s, "streamState")
            val state = rawState?.let(::vocab)
            val stateText = rawState?.let {
                cap(termLabel(it, when (state) {
                    "StreamPlanned" -> "Planned"
                    "StreamObserved" -> "Observed"
                    else -> state ?: it
                }))
            }
            s.comment?.let { add("Note", it) }
            val onvifOnly = refs(s, "streamProtocol").let { p -> p.isNotEmpty() && p.all { vocab(it) == "ProtocolOnvif" } }
            return CameraStreamInfo(
                id = R(id(s)),
                title = R(s.title),
                lines = lines,
                address = full ?: partial?.let { R(it) },
                isFullUrl = full != null,
                openUrl = full?.takeIf { playable(it) && !onvifOnly },
                state = state,
                stateLabel = stateText?.let { R(it) },
                addressNote = if (full == null) note?.let { R(it) } else null,
                resolution = listOfNotNull(resolution, fps?.let { it + " fps" }).joinToString(" · ").ifEmpty { null }?.let { R(it) },
                codec = format?.let { R(it) },
                protocol = protocols.ifEmpty { null }?.let { R(it) },
            )
        }

        val used = HashSet<String>()
        val cameras = selected.map { (key, c) ->
            val lines = ArrayList<CameraLine>()
            fun add(l: String, v: String?) { if (!v.isNullOrBlank()) lines += CameraLine(l, R(v)) }
            val mount = first(c, "cameraMount")
            val built = first(c, "builtInto")
            val m = mount ?: when {
                built != null -> "BuiltInCamera"
                c.hasType("Device") -> "StandaloneCamera"
                else -> null
            }
            if (m != null) {
                val text = cap(termLabel(m, when (vocab(m)) {
                    "BuiltInCamera" -> "built-in camera"
                    "StandaloneCamera" -> "standalone camera"
                    else -> m
                }))
                add(label("cameraMount", "Camera mount"), if (built != null) text + " · " + name(built) else text)
            }
            val loc = first(c, "locatedIn") ?: built?.let { b -> node(b)?.let { first(it, "locatedIn") } }
            add(label("locatedIn", "Location"), location(loc))
            add("Model", (refs(c, "modelNumber") + refs(c, "modelAlias")).distinct().joinToString(" · "))
            add(label("recordedFirmware", "Firmware"), first(c, "recordedFirmware"))
            c.comment?.let { add("Note", it) }
            val ss = streamNodes.filter { s ->
                val ref = first(s, "streamOf")
                ref != null && normalize(node(ref)?.let(::id) ?: ref) == key
            }
            ss.forEach { used += id(it) }
            CameraInfo(R(id(c)), R(c.title), lines, ss.map(::stream))
        }
        return CameraCaps(cameras, streamNodes.filter { id(it) !in used }.map(::stream))
    }

    private val LOOPBACK = Regex("127" + "[.][0-9]+[.][0-9]+[.][0-9]+")
    private val SCHEMES = setOf("rtsp", "rtsps", "http", "https")

    fun cleanUrl(raw: String): String {
        val s = CameraCredentials.redact(raw.trim())
        val q = s.indexOf('?')
        if (q < 0) return s
        val base = s.substring(0, q)
        val rest = s.substring(q + 1)
        val frag = if ('#' in rest) "#" + rest.substringAfter('#') else ""
        val query = rest.substringBefore('#').split('&', ';').filter { it.isNotEmpty() }.joinToString("&")
        return base + (if (query.isNotEmpty()) "?$query" else "") + frag
    }

    fun playable(s: String): Boolean = runCatching {
        val u = URI(s)
        u.scheme?.lowercase() in SCHEMES && !u.host.isNullOrBlank() && u.rawUserInfo == null &&
            CameraCredentials.redact(s) == s
    }.getOrDefault(false)

    /** Host from a bare host name or a tcp/http(s) endpoint. Wildcards are not usable addresses. */
    fun cleanHost(raw: String): String? {
        val clean = CameraCredentials.redact(raw.trim())
        if (clean.isEmpty()) return null
        val host = when {
            clean.contains("://") -> runCatching { URI(clean).host }.getOrNull()
            clean.startsWith("tcp/") || clean.startsWith("udp/") || clean.startsWith("tls/") || clean.startsWith("quic/") ->
                com.vaulthome.app.ask.TailnetUrls.hostOf(clean)
            clean.startsWith("[") -> clean.substringBefore(']').removePrefix("[")
            else -> clean
        }?.removePrefix("[")?.removeSuffix("]") ?: return null
        if (host.isBlank()) return null
        val lower = host.lowercase().trimEnd('.')
        if (lower in setOf("0", "0.0.0.0", "::", "0:0:0:0:0:0:0:0", "localhost", "::1", "0:0:0:0:0:0:0:1")) return null
        if (lower.endsWith(".localhost") || LOOPBACK.matches(lower)) return null
        if (host.contains(':')) return host.takeIf { h -> h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' } }
        return host.takeIf { h -> h.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' } }
    }
}
