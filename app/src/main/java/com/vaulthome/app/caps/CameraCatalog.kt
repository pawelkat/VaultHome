package com.vaulthome.app.caps

import android.content.Context
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.ttl.TurtleTermKind
import com.vaulthome.app.zorg.ZorgMember
import com.vaulthome.app.zorg.ZorgOntologyAssets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class CameraStatus(val label: String) {
    Live("Live"),
    Planned("Planned"),
    Offline("Offline"),
}

data class CatalogStream(val info: CameraStreamInfo, val status: CameraStatus, val kind: String)

data class CatalogCamera(
    val id: String,
    val name: String,
    val host: String,
    val hostIds: List<String>,
    val proxies: List<String>,
    val streams: List<CatalogStream>,
    val types: Set<String> = emptySet(),
    val streamTypes: Set<String> = emptySet(),
    val hostedBy: List<String> = emptyList(),
    val isHosted: Boolean = false,
    /** Devices linked by vault:builtInto, vault:hostedOn, vault:servedBy or vault:proxiedBy. */
    val cameraDevices: Set<String> = emptySet(),
) {
    val status: CameraStatus get() {
        val media = streams.filter { it.kind != "ONVIF" }.ifEmpty { streams }
        return when {
            media.any { it.status == CameraStatus.Live } -> CameraStatus.Live
            media.any { it.status == CameraStatus.Planned } -> CameraStatus.Planned
            else -> CameraStatus.Offline
        }
    }
}

/** Every camera and stream in the ontology and caps, deduplicated by ontology id. */
object CameraCatalog {
    class Node internal constructor(val id: String) {
        internal val types = LinkedHashSet<String>()
        internal val typeIris = LinkedHashSet<String>()
        internal val fields = LinkedHashMap<String, Any>()
    }

    class Ontology internal constructor(internal val nodes: Map<String, Node>, internal val typeIndex: Map<String, Set<String>> = emptyMap(),
    internal val hierarchy: com.vaulthome.app.zorg.DeviceClassHierarchy = com.vaulthome.app.zorg.DeviceClassHierarchy.EMPTY)

    private val refKeys = setOf("streamOf", "builtInto", "servedBy", "proxiedBy", "locatedIn", "withinPlace", "streamSoftware", "streamRelease", "hostedOn")
    private val liveFields = setOf(
        "streamProtocol", "streamScheme", "streamPort", "streamPath", "streamHost", "streamUrl", "url",
        "streamFormat", "videoFormat", "streamCodec", "codec", "mimeType", "streamWidth", "width",
        "streamHeight", "height", "streamResolution", "videoResolution", "resolution", "streamFps", "fps",
        "frameRate", "framesPerSecond", "servedBy", "proxiedBy",
    )
    private val keep = liveFields + refKeys + DeviceStreamHosts.deviceFields + setOf(
        "label", "comment", "deviceId", "cameraMount", "modelNumber", "modelAlias", "recordedFirmware",
        "streamState", "softwareVersion", "listenEndpoints",
    )

    private fun n(id: String) = CameraCapsBuilder.normalize(id)
    private fun local(s: String): String = when (s) {
        "http://www.w3.org/2000/01/rdf-schema#label", "rdfs:label" -> "label"
        "http://www.w3.org/2000/01/rdf-schema#comment", "rdfs:comment" -> "comment"
        else -> s.removePrefix(VAULT_NS).removePrefix("vault:")
    }
    private fun typeName(s: String) = OntologyTerms.localName(s.removePrefix("vault:").removePrefix("zorg:"))
    private fun canonical(id: String): String {
        val t = id.trim()
        return if (t.startsWith("vid:")) VAULT_ID_NS + t.removePrefix("vid:") else t
    }

    private fun values(v: Any?): List<Any> = when (v) {
        null, JSONObject.NULL -> emptyList()
        is JSONArray -> (0 until v.length()).flatMap { values(v.opt(it)) }
        else -> listOf(v)
    }

    private fun text(v: Any?): String? = when (v) {
        null, JSONObject.NULL -> null
        is JSONArray -> values(v).firstNotNullOfOrNull { text(it) }
        is JSONObject -> (v.opt("@id") as? String)?.takeIf { it.isNotBlank() }
            ?: (v.opt("deviceId") as? String)?.takeIf { it.isNotBlank() }
            ?: v.opt("@value")?.takeIf { it != JSONObject.NULL }?.toString()
        else -> v.toString().takeIf { it.isNotBlank() }
    }

    private fun refs(node: Node?, key: String): List<String> =
        if (node == null) emptyList() else values(node.fields[key]).mapNotNull { text(it) }

    private fun merge(into: MutableMap<String, Node>, from: Node) {
        val k = n(from.id)
        val old = into[k]
        if (old == null) {
            into[k] = Node(from.id).also { it.types.addAll(from.types); it.typeIris.addAll(from.typeIris); it.fields.putAll(from.fields) }
        } else {
            old.types.addAll(from.types); old.typeIris.addAll(from.typeIris)
            for ((f, v) in from.fields) if (f !in old.fields) old.fields[f] = v
        }
    }

    /** Earlier ontology documents win; the caller passes the vault before bundled assets. */
    fun ontology(documents: List<String>, hierarchyDocuments: List<String>? = null): Ontology {
        val parsed = LinkedHashMap<String, com.vaulthome.app.ttl.TurtleDocument>()
        documents.forEach { t -> runCatching { Turtle.parse(t) }.getOrNull()?.let { parsed[t] = it } }
        val docs = documents.mapNotNull { parsed[it] }
        val parents = HashMap<String, MutableSet<String>>()
        for (d in docs) for (t in d.triples) {
            if (t.predicate.resolvedIri == "http://www.w3.org/2000/01/rdf-schema#subClassOf") {
                val s = t.subject.resolvedIri
                val o = t.obj.resolvedIri
                if (s != null && o != null) parents.getOrPut(s) { HashSet() } += o
            }
        }
        fun ancestors(t: String): Set<String> {
            val seen = LinkedHashSet<String>()
            val todo = ArrayDeque<String>()
            todo.add(t)
            while (todo.isNotEmpty()) {
                val x = todo.removeFirst()
                if (seen.add(x)) todo.addAll(parents[x].orEmpty())
            }
            return seen
        }
        val out = LinkedHashMap<String, Node>()
        docs.forEachIndexed { di, d ->
            val current = LinkedHashMap<String, Node>()
            val fields = HashMap<String, LinkedHashMap<String, MutableList<Any>>>()
            for (t in d.triples) {
                val subject = t.subject.resolvedIri
                    ?: if (t.subject.kind == TurtleTermKind.Blank) "urn:vaulthome:blank:" + di + ":" + t.subject.display else continue
                val p = t.predicate.resolvedIri ?: continue
                if (p == Turtle.RDF_TYPE) {
                    val type = t.obj.resolvedIri ?: continue
                    val node = current.getOrPut(n(subject)) { Node(canonical(subject)) }
                    for (a in ancestors(type)) {
                        node.types += typeName(a)
                        node.typeIris += a
                    }
                } else {
                    val k = local(p)
                    if (k !in keep) continue
                    val obj = t.obj
                    val value: Any = when {
                        obj.resolvedIri != null && k in setOf("streamProtocol", "streamState", "cameraMount") ->
                            obj.resolvedIri.removePrefix(VAULT_NS)
                        obj.resolvedIri != null -> obj.resolvedIri
                        obj.kind == TurtleTermKind.Literal -> CameraCredentials.redact(OntologyTerms.literalText(obj.display))
                        else -> continue
                    }
                    current.getOrPut(n(subject)) { Node(canonical(subject)) }
                    val list = fields.getOrPut(n(subject)) { LinkedHashMap() }.getOrPut(k) { ArrayList() }
                    if (value !in list) list += value
                }
            }
            for ((k, f) in fields) for ((name, list) in f) {
                current[k]?.fields?.put(name, if (list.size == 1) list[0] else JSONArray(list))
            }
            for (node in current.values) {
                if (node.types.any { it in setOf("Class", "ObjectProperty", "DatatypeProperty") } &&
                    node.types.none { it == "Camera" || it == "CameraStream" }
                ) continue
                merge(out, node)
            }
        }
        val aliases = HashMap<String, String>()
        for ((k, node) in out) refs(node, "deviceId").firstOrNull()?.let { aliases.putIfAbsent(n(it), k) }
        val todo = ArrayDeque<String>()
        for ((k, node) in out) {
            if (node.types.any { it == "Camera" || it == "CameraStream" || it == "Device" || it == "ZenohSession" } ||
                "deviceId" in node.fields
            ) todo.add(k)
        }
        val visited = LinkedHashSet<String>()
        while (todo.isNotEmpty()) {
            val k = todo.removeFirst()
            val key = if (k in out) k else aliases[k] ?: continue
            if (!visited.add(key)) continue
            val node = out[key] ?: continue
            for (f in refKeys) for (r in refs(node, f)) todo.add(n(r))
        }
        val index = LinkedHashMap<String, MutableSet<String>>()
        for ((k, node) in out) {
            index.getOrPut(k) { LinkedHashSet() }.addAll(node.typeIris)
            for (d in refs(node, "deviceId")) index.getOrPut(n(d)) { LinkedHashSet() }.addAll(node.typeIris)
        }
        val hierarchy = if (hierarchyDocuments == null) {
            com.vaulthome.app.zorg.DeviceClassHierarchy.fromDocuments(docs)
        } else {
            com.vaulthome.app.zorg.DeviceClassHierarchy.fromDocuments(
                hierarchyDocuments.mapNotNull { t ->
                    parsed[t] ?: runCatching { Turtle.parse(t) }.getOrNull()
                },
            )
        }
        return Ontology(out.filterKeys { it in visited }, index, hierarchy)
    }

    private data class Cap(val publisher: String, val nodes: List<Node>, val unavailable: Boolean)

    private fun expandType(t: String, terms: OntologyTerms): String = when {
        t.startsWith("http://") || t.startsWith("https://") -> t
        t.startsWith("vault:") -> VAULT_NS + t.removePrefix("vault:")
        t.startsWith("zorg:") -> "https://pawelkat.github.io/vault-ontology/zorg#" + t.removePrefix("zorg:")
        else -> terms.termForJsonValue(t) ?: (VAULT_NS + t)
    }

    private fun caps(key: String, e: CapsEvidence, terms: OntologyTerms): List<Node> {
        val clean = CameraCredentials.sanitize(e.rawJson).trim()
        val root: Any = runCatching {
            if (clean.startsWith("[")) JSONArray(clean) else JSONObject(clean)
        }.getOrNull() ?: return emptyList()
        val out = ArrayList<Node>()
        var anonymous = 0
        fun visit(v: Any?) {
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) visit(v.opt(i))
                is JSONObject -> {
                    val rawTypes = values(v.opt("@type")).mapNotNull { text(it) }
                    val types = rawTypes.map(::typeName)
                    val rawId = (v.opt("@id") as? String)?.takeIf { it.isNotBlank() }
                    val camera = types.any { it == "Camera" || it == "CameraStream" }
                    if (rawId != null || camera) {
                        val node = Node(canonical(rawId ?: ("urn:vaulthome:" + key + ":" + anonymous++)))
                        node.types.addAll(types)
                        node.typeIris.addAll(rawTypes.map { expandType(it, terms) })
                        for (k in v.keys().asSequence().toList()) {
                            val name = local(k)
                            if (name !in keep) continue
                            val vals = values(v.opt(k))
                            val mapped: List<Any> = vals.mapNotNull { x ->
                                when (x) {
                                    is Number, is Boolean -> x
                                    else -> text(x)?.let(CameraCredentials::redact)
                                }
                            }
                            if (mapped.isNotEmpty()) {
                                node.fields.putIfAbsent(name, if (mapped.size == 1) mapped[0] else JSONArray(mapped))
                            }
                        }
                        out += node
                    }
                    for (k in v.keys().asSequence().toList()) {
                        val child = v.opt(k)
                        if (child is JSONObject || child is JSONArray) visit(child)
                    }
                }
            }
        }
        visit(root)
        return out
    }

    private fun unavailable(key: String, e: CapsEvidence, alive: Map<String, Boolean>): Boolean =
        e.stale || alive[key] == false || alive[e.device] == false

    fun build(
        ontology: Ontology,
        evidence: Map<String, CapsEvidence>,
        alive: Map<String, Boolean> = emptyMap(),
        terms: OntologyTerms = CapsOntologyLoader.bundledTerms,
        members: List<ZorgMember> = emptyList(),
        registry: List<RegDevice> = emptyList(),
        recordedHosts: Map<String, List<String>> = emptyMap(),
        deviceTypes: MutableMap<String, Set<String>>? = null,
    ): List<CatalogCamera> {
        val caps = evidence.entries
            .filter { it.value.source != CapsSource.Registry && it.value.source != CapsSource.HealthProps }
            .sortedWith(compareBy<Map.Entry<String, CapsEvidence>>(
                { if (unavailable(it.key, it.value, alive)) 1 else 0 },
                { -(it.value.atMs ?: 0L) },
            ))
            .map { (key, e) ->
                val relevant = CameraCapsBuilder.relevant(e.rawJson) ||
                    DeviceStreamHosts.deviceFields.any { e.rawJson.contains(it) } || e.rawJson.contains("listenEndpoints") ||
                    (deviceTypes != null && e.rawJson.contains("@type"))
                Cap(
                    key,
                    if (relevant) runCatching { caps(key, e, terms) }.getOrDefault(emptyList()) else emptyList(),
                    unavailable(key, e, alive),
                )
            }

        val merged = LinkedHashMap<String, Node>()
        for (node in ontology.nodes.values) merge(merged, node)
        for (c in caps) for (node in c.nodes) merge(merged, node)
        if (deviceTypes != null) {
            fun addTypes(k: String, ts: Collection<String>) {
                deviceTypes[k] = deviceTypes[k].orEmpty() + ts
            }
            for ((k, ts) in ontology.typeIndex) addTypes(k, ts)
            for ((k, x) in merged) {
                addTypes(k, x.typeIris)
                for (d in refs(x, "deviceId")) addTypes(n(d), x.typeIris)
            }
        }
        if (merged.values.none { "Camera" in it.types || "CameraStream" in it.types }) return emptyList()

        // Fresh caps describe the stream as it is currently advertised.
        for (c in caps.asReversed()) {
            if (c.unavailable) continue
            for (node in c.nodes) if ("CameraStream" in node.types) {
                val target = merged[n(node.id)] ?: continue
                for ((k, v) in node.fields) if (k in liveFields) target.fields[k] = v
            }
        }

        val aliases = LinkedHashMap<String, Node>()
        aliases.putAll(merged)
        for (node in merged.values) if ("Device" in node.types || "Camera" in node.types) {
            refs(node, "deviceId").firstOrNull()?.let { aliases.putIfAbsent(n(it), node) }
        }
        fun node(ref: String?): Node? = ref?.let { aliases[n(it)] }
        fun name(ref: String): String {
            val label = text(node(ref)?.fields?.get("label"))
            if (!label.isNullOrBlank()) return CameraCredentials.redact(label)
            val member = members.firstOrNull { n(it.id) == n(ref) || n(it.iri) == n(ref) }
            val reg = registry.firstOrNull { n(it.id) == n(ref) }
            return CameraCredentials.redact(member?.label ?: reg?.name ?: terms.label(ref) ?: n(ref))
        }
        val publishers = HashMap<String, String>()
        for (c in caps) for (x in c.nodes) publishers.putIfAbsent(n(x.id), c.publisher.removeSuffix("-hub"))

        val statuses = HashMap<String, CameraStatus>()
        for ((key, s) in merged) {
            if ("CameraStream" !in s.types) continue
            val publications = caps.mapNotNull { c -> c.nodes.firstOrNull { n(it.id) == key }?.let { c to it } }
            val reported = publications.firstOrNull { text(it.second.fields["streamState"]) != null }
            val publication = reported ?: publications.firstOrNull()
            val raw = reported?.second?.fields?.get("streamState")?.let { text(it) } ?: text(s.fields["streamState"])
            val state = raw?.let(CameraCapsBuilder::vocab)?.lowercase()?.removePrefix("stream")
            var status = when (state) {
                "planned" -> CameraStatus.Planned
                "observed", "live", "running", "online", "active", "streaming" ->
                    if (publication != null && !publication.first.unavailable) CameraStatus.Live else CameraStatus.Offline
                else -> CameraStatus.Offline
            }
            if (status == CameraStatus.Live) {
                val camera = node(refs(s, "streamOf").firstOrNull())
                val targets = refs(s, "proxiedBy").ifEmpty { refs(s, "servedBy") }.ifEmpty { refs(camera, "builtInto") }
                val offline = targets.isNotEmpty() && targets.all { t ->
                    val ids = listOf(n(t)) + refs(node(t), "deviceId").map(::n) + listOfNotNull(node(t)?.id?.let(::n))
                    ids.any { alive[it] == false }
                }
                if (offline) status = CameraStatus.Offline
            }
            statuses[key] = status
        }

        val graph = JSONArray()
        for ((key, x) in merged) {
            val o = JSONObject()
            o.put("@id", x.id)
            o.put("@type", JSONArray(x.types.toList()))
            for ((k, v) in x.fields) o.put(k, v)
            if ("CameraStream" in x.types && x.fields["servedBy"] == null && x.fields["proxiedBy"] == null) {
                val camera = node(refs(x, "streamOf").firstOrNull())
                val implicit = camera != null && (camera.fields["builtInto"] != null || "Device" in camera.types)
                if (!implicit) publishers[key]?.let { o.put("servedBy", canonical(it)) }
            }
            graph.put(o)
        }
        val doc = CapsParser(terms, CapsOntologyLoader.bundledContext)
            .parse(CameraCredentials.sanitize(JSONObject().put("@graph", graph).toString())) ?: return emptyList()

        val ontologyHosts = DeviceStreamHosts()
        ontologyHosts.caps(doc)
        val hosts = DeviceStreamHosts()
        hosts.merge(recordedHosts)
        hosts.merge(ontologyHosts.map())
        val data = com.vaulthome.app.ui.deviceCameraCaps(
            devices = listOf("*"),
            evidence = evidence,
            terms = terms,
            members = members,
            registry = registry,
            own = doc,
            recordedHosts = hosts.map(),
            includeAll = true,
        )

        fun stream(s: CameraStreamInfo): CatalogStream {
            val x = merged[n(s.id)]
            val path = text(x?.fields?.get("streamPath"))?.substringBefore('?')
                ?: s.openUrl?.let { runCatching { java.net.URI(it).path }.getOrNull() }
            val protocols = refs(x, "streamProtocol").map(CameraCapsBuilder::vocab)
            val kind = when {
                protocols.isNotEmpty() && protocols.all { it == "ProtocolOnvif" } -> "ONVIF"
                path?.trimEnd('/')?.endsWith("/sub") == true -> "Sub"
                else -> "Main"
            }
            return CatalogStream(s, statuses[n(s.id)] ?: CameraStatus.Offline, kind)
        }

        fun camera(id: String, title: String, streams: List<CameraStreamInfo>): CatalogCamera {
            val c = node(id)
            val streamNodes = streams.mapNotNull { merged[n(it.id)] }
            val cameraHosts = refs(c, "builtInto").ifEmpty { refs(c, "hostedOn") }.ifEmpty {
                when {
                    c != null && "Device" in c.types -> listOf(c.id)
                    else -> streamNodes.flatMap { refs(it, "servedBy") }.distinct()
                        .ifEmpty { listOfNotNull(publishers[n(id)] ?: streams.firstNotNullOfOrNull { publishers[n(it.id)] }) }
                        .ifEmpty { streamNodes.flatMap { refs(it, "proxiedBy") }.distinct() }
                }
            }
            val proxies = streamNodes.flatMap { refs(it, "proxiedBy") }.distinct()
                .filter { p -> cameraHosts.none { n(node(it)?.id ?: it) == n(node(p)?.id ?: p) } }
            val ordered = streams.map(::stream).sortedBy {
                when (it.kind) { "Main" -> 0; "Sub" -> 1; else -> 2 }
            }
            val ids = (listOf(id) + listOfNotNull(c?.id) + cameraHosts + proxies).flatMap { h ->
                listOf(n(h)) + refs(node(h), "deviceId").map(::n)
            }.distinct()
            val ownTypes = c?.typeIris?.toSet().orEmpty()
            val streamTypes = streamNodes.flatMap { it.typeIris }.toSet()
            val hosted = c != null && (c.fields["builtInto"] != null || c.fields["hostedOn"] != null)
            val hostRefs = if (hosted) refs(c, "builtInto") + refs(c, "hostedOn")
                else if (c != null && "Camera" in c.types && "Device" in c.types) emptyList()
                else cameraHosts
            val links = refs(c, "builtInto") + refs(c, "hostedOn") +
                streamNodes.flatMap { refs(it, "servedBy") + refs(it, "proxiedBy") }
            val cameraDevices = links.flatMap { h ->
                listOf(n(h)) + listOfNotNull(node(h)?.id?.let(::n)) + refs(node(h), "deviceId").map(::n)
            }.toSet()
            return CatalogCamera(
                cameraDevices = cameraDevices,
                types = if (c == null || ownTypes.isEmpty()) {
                    if (c != null && "Camera" in c.types) setOf(VAULT_NS + "Camera") else emptySet()
                } else ownTypes,
                streamTypes = streamTypes,
                hostedBy = hostRefs.flatMap { h -> listOf(n(h)) + refs(node(h), "deviceId").map(::n) }.distinct(),
                isHosted = hosted || (c?.let { "Camera" in it.types && "Device" !in it.types } ?: true),
                id = CameraCredentials.redact(c?.id ?: id),
                name = CameraCredentials.redact(title),
                host = cameraHosts.map(::name).distinct().joinToString(", ").ifEmpty { "Unknown" },
                hostIds = ids,
                proxies = proxies.map(::name).distinct(),
                streams = ordered,
            )
        }

        val result = data.cameras.map { camera(it.id, it.title, it.streams) }.toMutableList()
        val orphans = data.otherStreams.groupBy { s ->
            val parent = refs(merged[n(s.id)], "streamOf").firstOrNull()
            if (parent != null) n(node(parent)?.id ?: parent) else n(s.id)
        }
        for ((key, ss) in orphans) {
            val existing = result.indexOfFirst { n(it.id) == key }
            if (existing >= 0) {
                val old = result[existing]
                result[existing] = old.copy(streams = old.streams + ss.map(::stream))
            } else {
                val parent = refs(merged[n(ss.first().id)], "streamOf").firstOrNull()
                val orphanId = parent?.trim()?.let { if (it.startsWith("vid:")) VAULT_ID_NS + it.removePrefix("vid:") else it }
                ?: ss.first().id
            result += camera(orphanId, parent?.let(::name) ?: ss.first().title, ss)
            }
        }
        return result
    }

    /** Ids to query so cameras described only by the ontology get fresh caps too. */
    fun devicesToQuery(ontology: Ontology): List<String> {
        val nodes = ontology.nodes
        fun deviceId(ref: String): String = refs(nodes[n(ref)], "deviceId").firstOrNull() ?: n(ref)
        val out = LinkedHashSet<String>()
        for (node in nodes.values) {
            if ("Camera" in node.types) {
                val hosts = refs(node, "builtInto").ifEmpty { refs(node, "hostedOn") }
                if (hosts.isNotEmpty()) hosts.forEach { out += deviceId(it) }
                else if ("Device" in node.types) out += deviceId(node.id)
            }
            if ("CameraStream" in node.types) {
                (refs(node, "proxiedBy") + refs(node, "servedBy")).forEach { out += deviceId(it) }
            }
        }
        return out.filter { it.isNotBlank() }.toList()
    }
}

/** Vault ontology first; a bundled schema file is used only when the vault has no readable copy of it. */
internal fun hierarchyDocuments(vault: Map<String, String>, bundled: List<Pair<String, String>>): List<String> {
    val out = ArrayList(vault.values)
    for ((name, text) in bundled) {
        if ("Ontology/ontology/" + name !in vault && "Ontology/" + name !in vault) out += text
    }
    return out
}

internal object CameraCatalogLoader {
    private data class Cached(val stamp: Long, val text: String)
    private val files = HashMap<String, Cached>()
    private var lastDocs: List<String>? = null
    private var last: CameraCatalog.Ontology? = null
    private val mutex = Mutex()

    @Volatile var latest: CameraCatalog.Ontology? = null
        private set

    suspend fun load(context: Context): CameraCatalog.Ontology = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = context.applicationContext as? VaultHomeApp
                ?: return@withLock CameraCatalog.ontology(emptyList())
            val source = VaultOntologySource(app, app.graph.store)
            val root = app.graph.store.treeUri()?.toString().orEmpty()
            val docs = ArrayList<String>()
            val vaultDocs = LinkedHashMap<String, String>()
            val vault = runCatching { source.files() }.getOrDefault(emptyList())
                .filter { CapsOntologyLoader.isTermFile(it.path) && !it.path.startsWith("Ontology/shapes/") }
                .sortedBy { it.path }
            val keepKeys = HashSet<String>()
            for (f in vault) {
                val k = root + "|" + f.path
                keepKeys += k
                val old = if (f.stamp > 0) files[k] else null
                val cached = if (old != null && old.stamp == f.stamp) old
                else runCatching { f.read() }.getOrNull()?.let { Cached(f.stamp, it) }?.also { files[k] = it }
                cached?.text?.let {
                    docs += it
                    vaultDocs[f.path] = it
                }
            }
            files.keys.retainAll(keepKeys)
            for (f in ZorgOntologyAssets.ASK_INSTANCES) {
                runCatching {
                    app.assets.open("ontology/" + f).use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()?.let(docs::add)
            }
            runCatching { CapsOntologyLoader.resourceText("caps/cameras.ttl") }.getOrNull()?.let(docs::add)
            val bundledSchema = listOf("core.ttl", "zorg.ttl").mapNotNull { name ->
                runCatching {
                    app.assets.open("ontology/ontology/" + name).use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()?.let { name to it }
            } + listOfNotNull(
                runCatching { CapsOntologyLoader.resourceText("caps/cameras.ttl") }.getOrNull()?.let { "cameras.ttl" to it },
            )
            val hierarchyDocs = hierarchyDocuments(vaultDocs, bundledSchema)
            // Separate the two lists in the cache key by their lengths as well.
            val cacheKey = listOf(docs.size.toString(), hierarchyDocs.size.toString()) + docs + hierarchyDocs
            val previous = last
            if (previous != null && cacheKey == lastDocs) previous
            else CameraCatalog.ontology(docs, hierarchyDocs).also {
                lastDocs = cacheKey
                last = it
                latest = it
            }
        }
    }
}
