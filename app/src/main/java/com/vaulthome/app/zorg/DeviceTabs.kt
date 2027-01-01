package com.vaulthome.app.zorg

import com.vaulthome.app.caps.CameraCapsBuilder
import com.vaulthome.app.caps.CatalogCamera
import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.ttl.TurtleDocument
import java.util.Locale

/** The class hierarchy read from the ontology. There are no built-in tab definitions. */
class DeviceClassHierarchy(
    private val parents: Map<String, Set<String>> = emptyMap(),
    private val labels: Map<String, List<Label>> = emptyMap(),
) {
    data class Label(val text: String, val language: String?)
    data class TabClass(val iri: String, val label: String, val camera: Boolean, val cameraFallback: Boolean = false)

    fun ancestors(type: String): Set<String> {
        val seen = LinkedHashSet<String>()
        val todo = ArrayDeque<String>()
        todo.add(type)
        while (todo.isNotEmpty()) {
            val x = todo.removeFirst()
            if (seen.add(x)) todo.addAll(parents[x].orEmpty())
        }
        return seen
    }

    fun isA(types: Collection<String>, cls: String): Boolean = types.any { cls == it || cls in ancestors(it) }

    private fun label(iri: String): String {
        val ls = labels[iri].orEmpty().filter { it.text.isNotBlank() }
        return (ls.firstOrNull { it.language.equals("en", true) || it.language?.lowercase(Locale.ROOT)?.startsWith("en-") == true }
            ?: ls.firstOrNull { it.language == null }
            ?: ls.firstOrNull())?.text ?: Z.local(iri)
    }

    /** Direct subclasses of vault:Device, sorted by their ontology label. */
    fun tabClasses(): List<TabClass> {
        val direct = parents.filter { (child, ps) -> DEVICE in ps && child != DEVICE }.keys
        val sorted = direct.sortedWith(compareBy<String>({ label(it).lowercase(Locale.ROOT) }, { it }))
        val cameraTabs = sorted.filter { isA(listOf(CAMERA), it) }
        val cameraTab = cameraTabs.firstOrNull { it == CAMERA } ?: cameraTabs.firstOrNull()
        val out = sorted.map { TabClass(it, label(it), camera = it == cameraTab) }.toMutableList()

        // FALLBACK (app only): in the current ontology vault:Camera is not an rdfs:subClassOf vault:Device.
        // Keep a Camera tab so cameras and their hosts remain visible. This branch stops adding anything
        // as soon as the ontology declares the relationship. No ontology term is created or changed.
        if (!isA(listOf(CAMERA), DEVICE)) {
            out += TabClass(CAMERA, label(CAMERA), camera = true, cameraFallback = true)
            out.sortWith(compareBy<TabClass>({ it.label.lowercase(Locale.ROOT) }, { it.iri }))
        }
        return out
    }

    companion object {
        const val DEVICE = Z.VAULT + "Device"
        const val CAMERA = Z.VAULT + "Camera"
        const val CAMERA_STREAM = Z.VAULT + "CameraStream"
        val EMPTY = DeviceClassHierarchy()

        fun parse(documents: List<String>): DeviceClassHierarchy =
            fromDocuments(documents.mapNotNull { t -> runCatching { Turtle.parse(t) }.getOrNull() })

        /** Earlier documents (the vault) win for labels. */
        fun fromDocuments(documents: List<TurtleDocument>): DeviceClassHierarchy {
            val parents = LinkedHashMap<String, MutableSet<String>>()
            val labels = LinkedHashMap<String, MutableList<Label>>()
            val classes = HashSet<String>()
            for (d in documents) for (t in d.triples) {
                val s = t.subject.resolvedIri ?: continue
                if (t.predicate.resolvedIri == Z.SUBCLASS) {
                    val o = t.obj.resolvedIri ?: continue
                    parents.getOrPut(s) { LinkedHashSet() } += o
                    classes += s
                    classes += o
                }
                if (t.predicate.resolvedIri == Z.TYPE &&
                    t.obj.resolvedIri in setOf("http://www.w3.org/2002/07/owl#Class", Z.RDFS + "Class")
                ) classes += s
            }
            for (d in documents) {
                val current = LinkedHashMap<String, MutableList<Label>>()
                for (t in d.triples) {
                    val s = t.subject.resolvedIri ?: continue
                    if (s !in classes || t.predicate.resolvedIri != Z.LABEL) continue
                    val display = t.obj.display
                    val end = maxOf(display.lastIndexOf(34.toChar()), display.lastIndexOf(39.toChar()))
                    val suffix = if (end >= 0) display.substring(end + 1) else ""
                    val lang = suffix.takeIf { it.startsWith("@") }?.removePrefix("@")
                    current.getOrPut(s) { ArrayList() } +=
                        Label(com.vaulthome.app.caps.OntologyTerms.literalText(display), lang)
                }
                for ((s, ls) in current) if (s !in labels) labels[s] = ls
            }
            return DeviceClassHierarchy(parents, labels)
        }
    }
}

data class DeviceTab(
    val key: String,
    val title: String,
    val cards: List<DeviceCard>,
    val newcomers: List<NewInZorg> = emptyList(),
    /** Camera entries rendered with stream details; null for a tab of ordinary device cards. */
    val cameras: List<CatalogCamera>? = null,
    val classIri: String = key,
) {
    val count: Int get() = cards.size + newcomers.size + cameras.orEmpty().size
    val label: String get() = title + " " + count
    fun isAll() = key == DeviceTabs.ALL
}

object DeviceTabs {
    const val ALL = "all"
    private fun n(id: String) = CameraCapsBuilder.normalize(id)

    fun build(
        cards: List<DeviceCard>,
        newcomers: List<NewInZorg>,
        registry: DeviceRegistry,
        cameras: List<CatalogCamera> = emptyList(),
        hierarchy: DeviceClassHierarchy = DeviceClassHierarchy.EMPTY,
        deviceTypes: Map<String, Set<String>> = emptyMap(),
    ): List<DeviceTab> {
        // Cache ancestor sets because many devices share the same types.
        val closureCache = HashMap<String, Set<String>>()
        fun closure(types: Collection<String>): Set<String> =
            types.flatMapTo(LinkedHashSet()) { t -> closureCache.getOrPut(t) { hierarchy.ancestors(t) } }
        fun extra(ids: Collection<String>): Set<String> =
            ids.flatMapTo(LinkedHashSet()) { deviceTypes[n(it)].orEmpty() }

        val cardTypes = cards.map { c ->
            closure(
                c.member.types + (c.member.natures + c.member.roles).map { it.iri } +
                    extra(listOf(c.id, c.member.iri)),
            )
        }
        val newcomerTypes = newcomers.map { closure(extra(listOf(it.id))) }

        val tabs = hierarchy.tabClasses().mapNotNull { cls ->
            fun related(ids: Collection<String>): Boolean =
                cls.camera && cameras.any { c -> ids.any { n(it) in c.cameraDevices } }

            val shownCameras = if (cls.camera) cameras else null
            val shownIds = shownCameras.orEmpty().map { n(it.id) }.toSet()
            val cs = cards.filterIndexed { i, c ->
                cls.iri in cardTypes[i] || related(listOf(c.id, c.member.iri))
            }.let { matching ->
                // A standalone camera is shown once, as a camera entry with its streams.
                if (!cls.camera) matching else matching.filterNot { c ->
                    n(c.id) in shownIds || n(c.member.iri) in shownIds
                }
            }
            val ns = newcomers.filterIndexed { i, x ->
                cls.iri in newcomerTypes[i] || related(listOf(x.id))
            }.let { matching ->
                if (!cls.camera) matching else matching.filterNot { n(it.id) in shownIds }
            }
            val tab = DeviceTab(cls.iri, cls.label, cs, ns, shownCameras, cls.iri)
            tab.takeIf { it.count > 0 }
        }
        return listOf(DeviceTab(ALL, "All", cards, newcomers)) + tabs
    }

    /** Index of the remembered tab; All when that type no longer exists. */
    fun indexOf(tabs: List<DeviceTab>, key: String): Int = tabs.indexOfFirst { it.key == key }.coerceAtLeast(0)
}
