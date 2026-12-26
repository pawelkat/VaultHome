package com.vaulthome.app.graph

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClassDiagramCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val V = ClassDiagramExtractor.VAULT

    private fun diagram(extraClass: String? = null): ClassDiagram {
        val triples = buildList {
            for (c in listOfNotNull("Device", "Host", "Software", extraClass)) add(DiagramTriple(V + c, ClassDiagramExtractor.TYPE, ClassDiagramExtractor.OWL + "Class"))
            add(DiagramTriple(V + "Host", ClassDiagramExtractor.SUBCLASS, V + "Device"))
            add(DiagramTriple(V + "Device", ClassDiagramExtractor.LABEL, "Device", TermKind.LITERAL))
            add(DiagramTriple(V + "Device", ClassDiagramExtractor.COMMENT, "A physical device.", TermKind.LITERAL))
            add(DiagramTriple(V + "runs", ClassDiagramExtractor.TYPE, ClassDiagramExtractor.OWL + "ObjectProperty"))
            add(DiagramTriple(V + "runs", ClassDiagramExtractor.DOMAIN, V + "Host"))
            add(DiagramTriple(V + "runs", ClassDiagramExtractor.RANGE, V + "Software"))
            add(DiagramTriple(V + "deviceId", ClassDiagramExtractor.TYPE, ClassDiagramExtractor.OWL + "DatatypeProperty"))
            add(DiagramTriple(V + "deviceId", ClassDiagramExtractor.DOMAIN, V + "Device"))
            add(DiagramTriple(V + "deviceId", ClassDiagramExtractor.RANGE, ClassDiagramExtractor.XSD + "string"))
            add(DiagramTriple(V + "hostname", ClassDiagramExtractor.TYPE, ClassDiagramExtractor.OWL + "DatatypeProperty"))
            add(DiagramTriple(V + "hostname", ClassDiagramExtractor.DOMAIN, V + "Host"))
            add(DiagramTriple(V + "hostname", ClassDiagramExtractor.RANGE, ClassDiagramExtractor.XSD + "string"))
            add(DiagramTriple(V + "towerx", ClassDiagramExtractor.TYPE, V + "Host"))
        }
        return ClassDiagramExtractor.extract(triples)
    }

    private fun sizer(c: DiagramClass) = 230f to (60f + 17f * c.attributes.size)

    private val fpA = ClassDiagramFingerprint.of(listOf("Ontology/core.ttl" to "aaa", "Inventory/TowerX.md" to "bbb"))
    private val fpB = ClassDiagramFingerprint.of(listOf("Ontology/core.ttl" to "CHANGED", "Inventory/TowerX.md" to "bbb"))

    @Test fun fingerprintIsDeterministicAndOrderIndependent() {
        val a = ClassDiagramFingerprint.of(listOf("b.ttl" to "2", "a.ttl" to "1"))
        val b = ClassDiagramFingerprint.of(listOf("a.ttl" to "1", "b.ttl" to "2"))
        assertEquals(a, b)
        assertNotEquals(a, ClassDiagramFingerprint.of(listOf("a.ttl" to "1", "b.ttl" to "3")))
        assertNotEquals(a, ClassDiagramFingerprint.of(listOf("a.ttl" to "1")))
        assertNotEquals(a, ClassDiagramFingerprint.of(listOf("a.ttl" to "1", "b.ttl" to "2"), version = ClassDiagramCache.VERSION + 1))
    }

    @Test fun memoryHitOnUnchangedFingerprintDoesNotBuildAgain() {
        val cache = ClassDiagramCache(tmp.newFolder())
        var builds = 0
        val first = cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        assertEquals(ClassDiagramSource.BUILT, first.source)
        // Tab switch / leaving and re-entering the Graph page: same fingerprint.
        val second = cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        assertEquals(ClassDiagramSource.MEMORY, second.source)
        assertEquals(first.load.diagram, second.load.diagram)
        assertEquals(1, builds)
        assertEquals(1, cache.builds)
        assertEquals(1, cache.memoryHits)
    }

    @Test fun changedFileHashMissesAndRebuilds() {
        val cache = ClassDiagramCache(tmp.newFolder())
        var builds = 0
        cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        val changed = cache.getOrBuild(fpB) { builds++; ClassDiagramLoad(diagram("Project"), 12, 1.0) }
        assertEquals(ClassDiagramSource.BUILT, changed.source)
        assertEquals(2, builds)
        assertTrue(changed.load.diagram.classes.any { it.name == "Project" })
        // The new diagram is now the cached one.
        assertEquals(ClassDiagramSource.MEMORY, cache.getOrBuild(fpB) { builds++; ClassDiagramLoad(diagram(), 0, 0.0) }.source)
        assertEquals(2, builds)
    }

    @Test fun layoutIsComputedOncePerVisibleSetAndServedFromCache() {
        val cache = ClassDiagramCache(tmp.newFolder())
        val d = diagram()
        cache.getOrBuild(fpA) { ClassDiagramLoad(d, 11, 1.0) }
        var layouts = 0
        val compute = { layouts++; ClassDiagramLayout.layout(d, null) { sizer(it) } }
        val l1 = cache.layout(fpA, "ALL", compute)
        val l2 = cache.layout(fpA, "ALL", compute)
        assertEquals(l1, l2)
        assertEquals(1, layouts)
        cache.layout(fpA, "HARDWARE", compute)
        assertEquals(2, layouts)
        // A layout request for another fingerprint is computed but not stored under the cached diagram.
        cache.layout(fpB, "ALL", compute)
        assertEquals(3, layouts)
        assertEquals(3, cache.layoutBuilds)
    }

    @Test fun diskCacheSurvivesAColdStartWithDiagramAndLayouts() {
        val dir = tmp.newFolder()
        val d = diagram()
        val warm = ClassDiagramCache(dir)
        warm.getOrBuild(fpA) { ClassDiagramLoad(d, 11, 42.0) }
        val laid = warm.layout(fpA, "ALL") { ClassDiagramLayout.layout(d, null) { sizer(it) } }
        assertTrue(File(dir, ClassDiagramCache.FILE).isFile)

        // Cold start: a new process-level cache over the same folder.
        val cold = ClassDiagramCache(dir)
        var builds = 0
        val hit = cold.getOrBuild(fpA) { builds++; ClassDiagramLoad(ClassDiagram.EMPTY, 0, 0.0) }
        assertEquals(ClassDiagramSource.DISK, hit.source)
        assertEquals(0, builds)
        assertEquals(d, hit.load.diagram)
        assertEquals(11, hit.load.triples)
        assertEquals(42.0, hit.load.elapsedMs, 0.0)
        var layouts = 0
        val restored = cold.layout(fpA, "ALL") { layouts++; ClassDiagramLayout.layout(d, null) { sizer(it) } }
        assertEquals(0, layouts)
        assertEquals(laid, restored)

        // Cold start with a changed graph: disk entry ignored, rebuilt.
        val cold2 = ClassDiagramCache(dir)
        val miss = cold2.getOrBuild(fpB) { builds++; ClassDiagramLoad(diagram("Project"), 12, 1.0) }
        assertEquals(ClassDiagramSource.BUILT, miss.source)
        assertEquals(1, builds)
    }

    @Test fun diskRoundTripKeepsEveryField() {
        val d = diagram("Project")
        val layouts = mapOf(
            "ALL" to ClassDiagramLayout.layout(d, null) { sizer(it) },
            "HOSTS" to ClassDiagramLayout.layout(d, setOf(V + "Host")) { sizer(it) },
        )
        val bytes = ClassDiagramCacheCodec.encode(ClassDiagramCache.VERSION, fpA, ClassDiagramLoad(d, 11, 3.5), layouts)
        val (fp, load, back) = ClassDiagramCacheCodec.decode(bytes, ClassDiagramCache.VERSION)
        assertEquals(fpA, fp)
        assertEquals(d, load.diagram)
        assertEquals(d.instancesByClass, load.diagram.instancesByClass)
        assertEquals(11, load.triples)
        assertEquals(3.5, load.elapsedMs, 0.0)
        assertEquals(layouts, back)
        assertTrue(d.classes.any { it.comment != null })
        assertTrue(d.classes.any { c -> c.attributes.any { it.inheritedFrom != null } })
    }

    @Test fun versionMismatchOrCorruptDiskCacheIsIgnored() {
        val d = diagram()
        val bytes = ClassDiagramCacheCodec.encode(ClassDiagramCache.VERSION + 1, fpA, ClassDiagramLoad(d, 11, 1.0), emptyMap())
        assertTrue(runCatching { ClassDiagramCacheCodec.decode(bytes, ClassDiagramCache.VERSION) }.isFailure)

        val dir = tmp.newFolder()
        File(dir, ClassDiagramCache.FILE).writeBytes(bytes)
        val cache = ClassDiagramCache(dir)
        var builds = 0
        assertEquals(ClassDiagramSource.BUILT, cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(d, 11, 1.0) }.source)
        assertEquals(1, builds)

        val dir2 = tmp.newFolder()
        File(dir2, ClassDiagramCache.FILE).writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(ClassDiagramSource.BUILT, ClassDiagramCache(dir2).getOrBuild(fpA) { ClassDiagramLoad(d, 11, 1.0) }.source)
    }

    @Test fun errorsAndEmptyDiagramsAreNotCached() {
        val cache = ClassDiagramCache(tmp.newFolder())
        var builds = 0
        cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(ClassDiagram.EMPTY, 0, 0.0, "boom") }
        cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        assertEquals(2, builds)
        assertNull(ClassDiagramCache(tmp.newFolder()).peek())
    }

    @Test fun invalidateClearsMemoryAndDisk() {
        val dir = tmp.newFolder()
        val cache = ClassDiagramCache(dir)
        cache.getOrBuild(fpA) { ClassDiagramLoad(diagram(), 11, 1.0) }
        assertNotNull(cache.peek())
        assertTrue(File(dir, ClassDiagramCache.FILE).isFile)
        cache.invalidate()
        assertNull(cache.peek())
        assertTrue(!File(dir, ClassDiagramCache.FILE).exists())
        var builds = 0
        // Same fingerprint after Rebuild: still rebuilt, even from a fresh (cold) cache.
        assertEquals(ClassDiagramSource.BUILT, cache.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }.source)
        assertEquals(ClassDiagramSource.BUILT, ClassDiagramCache(dir).also { it.invalidate() }.let { ClassDiagramCache(dir) }.getOrBuild(fpA) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }.source)
        assertEquals(2, builds)
    }

    // --- Through VaultGraphSync: fingerprint from the store, Rebuild clears the shared cache. ---

    private class FakeGraph : VaultGraphBackend {
        override val label = "fake"
        val texts = linkedMapOf<String, String>()
        override fun loadFile(path: String, ttl: String): Long { texts[path] = ttl; return 1 }
        override fun loadNote(path: String, markdown: String): Long = loadFile(path, markdown)
        override fun removeFile(path: String): Long = if (texts.remove(path) != null) 1 else 0
        override fun loadedFiles() = texts.map { GraphFileInfo(it.key, 1) }
        override fun totalTriples() = texts.size.toLong()
        override fun fileHash(path: String) = texts[path]?.let { sha256Hex(it) }
        override fun snapshot() = GraphSnapshotData("", "")
        override fun restore(snap: GraphSnapshotData) {}
        override fun resolveLinks() = GraphResolveInfo(0, 0, 0, emptyList())
        override fun query(sparql: String): List<List<String>> = emptyList()
        override fun linkMismatches() = emptyList<GraphLinkMismatch>()
    }

    @Test fun syncFingerprintTracksFileChangesAndRebuildClearsTheSharedCache() {
        val dir = tmp.newFolder("vault-graph")
        val vault = linkedMapOf("Ontology/core.ttl" to ("a" to 1L), "Notes/x.md" to ("b" to 1L))
        val sync = VaultGraphSync(
            { vault.map { (p, v) -> GraphSource(p, VaultGraphSync.kindOf(p)!!, v.second) { v.first } } },
            { FakeGraph() },
            File(dir, VaultGraphSync.FILE),
        )
        assertNull(sync.diagramFingerprint())
        sync.sync()
        val fp1 = sync.diagramFingerprint()
        assertNotNull(fp1)
        sync.sync()
        assertEquals(fp1, sync.diagramFingerprint())

        val shared = ClassDiagramCache.shared(sync.cacheDir!!)
        var builds = 0
        shared.getOrBuild(fp1!!) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        assertEquals(ClassDiagramSource.MEMORY, shared.getOrBuild(sync.diagramFingerprint()!!) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }.source)

        // Reload after a file change: fingerprint changes, so the diagram is rebuilt.
        vault["Ontology/core.ttl"] = "a changed" to 2L
        sync.sync()
        val fp2 = sync.diagramFingerprint()!!
        assertNotEquals(fp1, fp2)
        assertEquals(ClassDiagramSource.BUILT, shared.getOrBuild(fp2) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }.source)
        assertEquals(2, builds)

        // Deleted file also changes the fingerprint.
        vault.remove("Notes/x.md")
        sync.sync()
        assertNotEquals(fp2, sync.diagramFingerprint())

        // Rebuild with unchanged files: same fingerprint, but the cache is cleared, so it rebuilds.
        val fp3 = sync.diagramFingerprint()!!
        shared.getOrBuild(fp3) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }
        assertTrue(File(dir, ClassDiagramCache.FILE).isFile)
        sync.rebuild()
        assertEquals(fp3, sync.diagramFingerprint())
        assertNull(shared.peek())
        assertTrue(!File(dir, ClassDiagramCache.FILE).exists())
        assertEquals(ClassDiagramSource.BUILT, shared.getOrBuild(fp3) { builds++; ClassDiagramLoad(diagram(), 11, 1.0) }.source)
        assertEquals(4, builds)
    }
}
