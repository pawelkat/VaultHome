package com.vaulthome.app.graph

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** Where a class diagram came from. */
enum class ClassDiagramSource {
    /** Built now from the graph (SPARQL extraction + extraction). */
    BUILT,
    /** Served from the process-level memory cache. */
    MEMORY,
    /** Loaded from the disk cache after a cold start. */
    DISK,
}

/** A class diagram plus the fingerprint of the graph it was built from. */
data class CachedClassDiagram(
    val fingerprint: String,
    val load: ClassDiagramLoad,
    val source: ClassDiagramSource,
)

/**
 * Fingerprint of the graph state the class diagram is built from: the sorted `path -> sha256` manifest of every
 * file loaded in the store, plus [ClassDiagramCache.VERSION] (bump it when extraction or layout changes, so old
 * caches are ignored). Any added, changed or deleted graph file changes the fingerprint.
 */
object ClassDiagramFingerprint {
    fun of(files: List<Pair<String, String>>, version: Int = ClassDiagramCache.VERSION): String {
        val manifest = buildString {
            append("class-diagram-cache-v").append(version).append('\n')
            files.sortedBy { it.first }.forEach { (path, hash) -> append(path).append('\t').append(hash).append('\n') }
        }
        return sha256Hex(manifest)
    }
}

/**
 * Process-level + disk cache of the built class diagram and its layouts, so the Diagram view is not rebuilt every
 * time it is shown (tab switch, leaving and re-entering the Graph page, cold start with unchanged files).
 *
 * - Memory: the latest entry (diagram + layouts per visible set) keyed by fingerprint.
 * - Disk: one file `class-diagram.cache` in [dir] (the graph snapshot's cache folder), holding the fingerprint,
 *   the diagram and its layouts. Read once per process on the first miss.
 * - Invalidation: a different fingerprint misses; [invalidate] (Rebuild) drops memory and disk.
 */
class ClassDiagramCache(private val dir: File?) {
    private class Entry(
        val fingerprint: String,
        val load: ClassDiagramLoad,
        val layouts: MutableMap<String, DiagramLayoutResult> = HashMap(),
    )

    private val lock = Any()
    private var memory: Entry? = null
    private var diskChecked = false
    /** Bumped by [invalidate]; a build that started before an invalidation is not stored. */
    private var generation = 0

    // Counters for tests / diagnostics.
    var builds = 0; private set
    var memoryHits = 0; private set
    var diskHits = 0; private set
    var layoutBuilds = 0; private set

    private val diskFile: File? get() = dir?.let { File(it, FILE) }

    /** The cached diagram without checking the graph (to paint immediately); null when nothing is cached in memory. */
    fun peek(): CachedClassDiagram? = synchronized(lock) {
        memory?.let { CachedClassDiagram(it.fingerprint, it.load, ClassDiagramSource.MEMORY) }
    }

    /**
     * The diagram for [fingerprint]: memory hit, else disk hit, else [build]. Results with an error or without
     * classes are returned but not cached.
     */
    fun getOrBuild(fingerprint: String, build: () -> ClassDiagramLoad): CachedClassDiagram = synchronized(lock) {
        memory?.let {
            if (it.fingerprint == fingerprint) {
                memoryHits++
                return CachedClassDiagram(fingerprint, it.load, ClassDiagramSource.MEMORY)
            }
        }
        if (!diskChecked) {
            diskChecked = true
            readDisk()?.let { e ->
                memory = e
                if (e.fingerprint == fingerprint) {
                    diskHits++
                    return CachedClassDiagram(fingerprint, e.load, ClassDiagramSource.DISK)
                }
            }
        }
        val gen = generation
        builds++
        val load = build()
        if (gen == generation && load.error == null && load.diagram.classes.isNotEmpty()) {
            val e = Entry(fingerprint, load)
            memory = e
            writeDisk(e)
        }
        CachedClassDiagram(fingerprint, load, ClassDiagramSource.BUILT)
    }

    /**
     * Layout of the cached diagram [fingerprint] for the visible set [layoutKey]; computed with [compute] once and
     * kept in memory and on disk. Without a matching cached diagram the layout is just computed.
     */
    fun layout(fingerprint: String?, layoutKey: String, compute: () -> DiagramLayoutResult): DiagramLayoutResult =
        synchronized(lock) {
            val e = memory
            if (fingerprint == null || e == null || e.fingerprint != fingerprint) {
                layoutBuilds++
                return compute()
            }
            e.layouts[layoutKey]?.let { return it }
            layoutBuilds++
            val l = compute()
            e.layouts[layoutKey] = l
            writeDisk(e)
            l
        }

    /** Drop the memory and disk caches (explicit Rebuild). */
    fun invalidate() = synchronized(lock) {
        generation++
        memory = null
        diskChecked = true
        diskFile?.let { f -> runCatching { f.delete() } }
        Unit
    }

    private fun readDisk(): Entry? {
        val f = diskFile ?: return null
        if (!f.isFile) return null
        return try {
            ClassDiagramCacheCodec.decode(f.readBytes(), VERSION)
        } catch (t: Throwable) {
            GraphLog.i("class diagram cache unreadable (${TtlGraphLoader.errorText(t)}); ignoring")
            runCatching { f.delete() }
            null
        }?.let { (fp, load, layouts) -> Entry(fp, load, layouts.toMutableMap()) }
    }

    private fun writeDisk(e: Entry) {
        val f = diskFile ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeBytes(ClassDiagramCacheCodec.encode(VERSION, e.fingerprint, e.load, e.layouts))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (t: Throwable) {
            GraphLog.e("class diagram cache save failed", t)
        }
    }

    companion object {
        /** Cache format + extraction/layout version. Bump to invalidate every stored class diagram. */
        const val VERSION = 1
        const val FILE = "class-diagram.cache"

        @Volatile
        private var shared: ClassDiagramCache? = null

        /** The process-wide cache stored in [dir] (the graph snapshot folder in the app cache). */
        fun shared(dir: File): ClassDiagramCache = synchronized(this) {
            shared?.takeIf { it.dir == dir } ?: ClassDiagramCache(dir).also { shared = it }
        }

        /** Rebuild: clear the shared cache, and the disk file in [dir] even if the cache was never opened. */
        fun invalidateShared(dir: File?) = synchronized(this) {
            val s = shared
            if (s != null) s.invalidate()
            else if (dir != null) runCatching { File(dir, FILE).delete() }
            Unit
        }
    }
}

/** Binary codec of the disk cache: magic, version, fingerprint, diagram, layouts. */
internal object ClassDiagramCacheCodec {
    private const val MAGIC = "VHCD"

    fun encode(
        version: Int,
        fingerprint: String,
        load: ClassDiagramLoad,
        layouts: Map<String, DiagramLayoutResult>,
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { o ->
            o.writeUTF(MAGIC)
            o.writeInt(version)
            o.writeUTF(fingerprint)
            o.writeInt(load.triples)
            o.writeDouble(load.elapsedMs)
            val d = load.diagram
            o.writeInt(d.classes.size)
            for (c in d.classes) {
                o.writeUTF(c.iri); o.writeUTF(c.name); o.writeUTF(c.label)
                o.writeNullable(c.comment)
                o.writeInt(c.namespace.ordinal); o.writeInt(c.axis.ordinal)
                o.writeStrings(c.superClasses); o.writeStrings(c.subClasses)
                o.writeInt(c.attributes.size)
                for (a in c.attributes) {
                    o.writeUTF(a.property); o.writeUTF(a.name); o.writeUTF(a.range); o.writeNullable(a.inheritedFrom)
                }
                o.writeInt(c.instanceCount)
            }
            o.writeInt(d.edges.size)
            for (e in d.edges) {
                o.writeUTF(e.from); o.writeUTF(e.to); o.writeInt(e.kind.ordinal); o.writeUTF(e.label); o.writeNullable(e.property)
            }
            o.writeInt(d.instancesByClass.size)
            for ((cls, list) in d.instancesByClass.entries.sortedBy { it.key }) {
                o.writeUTF(cls)
                o.writeInt(list.size)
                for (i in list) {
                    o.writeUTF(i.iri); o.writeUTF(i.label); o.writeStrings(i.types); o.writeNullable(i.notePath)
                }
            }
            o.writeInt(layouts.size)
            for ((key, l) in layouts.entries.sortedBy { it.key }) {
                o.writeUTF(key)
                o.writeInt(l.boxes.size)
                for ((iri, r) in l.boxes.entries.sortedBy { it.key }) {
                    o.writeUTF(iri); o.writeFloat(r.x); o.writeFloat(r.y); o.writeFloat(r.w); o.writeFloat(r.h)
                }
                o.writeInt(l.layers.size)
                for ((iri, n) in l.layers.entries.sortedBy { it.key }) { o.writeUTF(iri); o.writeInt(n) }
            }
        }
        return bos.toByteArray()
    }

    /** Throws on corrupt data or a version other than [expectedVersion]. */
    fun decode(bytes: ByteArray, expectedVersion: Int): Triple<String, ClassDiagramLoad, Map<String, DiagramLayoutResult>> {
        DataInputStream(ByteArrayInputStream(bytes)).use { i ->
            require(i.readUTF() == MAGIC) { "not a class diagram cache" }
            val version = i.readInt()
            require(version == expectedVersion) { "class diagram cache version $version, expected $expectedVersion" }
            val fp = i.readUTF()
            val triples = i.readInt()
            val elapsed = i.readDouble()
            val classes = List(i.count()) {
                val iri = i.readUTF(); val name = i.readUTF(); val label = i.readUTF()
                val comment = i.readNullable()
                val ns = DiagramNamespace.entries[i.readInt()]
                val axis = DiagramAxis.entries[i.readInt()]
                val supers = i.readStrings(); val subs = i.readStrings()
                val attrs = List(i.count()) { DiagramAttribute(i.readUTF(), i.readUTF(), i.readUTF(), i.readNullable()) }
                DiagramClass(iri, name, label, comment, ns, axis, supers, subs, attrs, i.readInt())
            }
            val edges = List(i.count()) {
                DiagramEdge(i.readUTF(), i.readUTF(), DiagramEdgeKind.entries[i.readInt()], i.readUTF(), i.readNullable())
            }
            val instances = HashMap<String, List<DiagramInstance>>()
            repeat(i.count()) {
                val cls = i.readUTF()
                instances[cls] = List(i.count()) { DiagramInstance(i.readUTF(), i.readUTF(), i.readStrings(), i.readNullable()) }
            }
            val layouts = HashMap<String, DiagramLayoutResult>()
            repeat(i.count()) {
                val key = i.readUTF()
                val boxes = HashMap<String, DiagramRect>()
                repeat(i.count()) { boxes[i.readUTF()] = DiagramRect(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat()) }
                val layers = HashMap<String, Int>()
                repeat(i.count()) { layers[i.readUTF()] = i.readInt() }
                layouts[key] = DiagramLayoutResult(boxes, layers)
            }
            require(i.read() < 0) { "trailing data in class diagram cache" }
            return Triple(fp, ClassDiagramLoad(ClassDiagram(classes, edges, instances), triples, elapsed), layouts)
        }
    }

    private fun DataInputStream.count(): Int = readInt().also { require(it in 0..5_000_000) { "bad count $it" } }
    private fun DataOutputStream.writeNullable(s: String?) { writeBoolean(s != null); if (s != null) writeUTF(s) }
    private fun DataInputStream.readNullable(): String? = if (readBoolean()) readUTF() else null
    private fun DataOutputStream.writeStrings(l: List<String>) { writeInt(l.size); l.forEach { writeUTF(it) } }
    private fun DataInputStream.readStrings(): List<String> = List(count()) { readUTF() }
}
