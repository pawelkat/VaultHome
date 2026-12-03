package com.vaulthome.app.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory stand-in for the Oxigraph backend: a file "parses" unless its text contains `BAD`. One triple per non-blank line. */
private class FakeBackend : TtlGraphBackend {
    override val label = "fake"
    val files = linkedMapOf<String, Long>()
    val calls = mutableListOf<String>()

    override fun loadFile(path: String, ttl: String): Long {
        calls += "load $path"
        if ("BAD" in ttl) throw IllegalStateException("reason=Parser error at line 2 column 3: BAD")
        val n = ttl.lines().count { it.isNotBlank() }.toLong()
        files[path] = n // replaces, never adds up
        return n
    }

    override fun removeFile(path: String): Long {
        calls += "remove $path"
        return files.remove(path) ?: 0
    }

    override fun loadedFiles() = files.map { GraphFileInfo(it.key, it.value) }.sortedBy { it.path }
    override fun totalTriples() = files.values.sum()
}

class TtlGraphLoaderTest {
    private fun src(path: String, text: String?) = TtlSource(path) { text }

    @Test
    fun loadsEveryFileSortedWithCounts() {
        val b = FakeBackend()
        val r = TtlGraphLoader.reload(b, listOf(src("Ontology/z.ttl", "a\nb"), src("Ontology/a.ttl", "x")))
        assertEquals(listOf("Ontology/a.ttl", "Ontology/z.ttl"), r.files.map { it.path })
        assertEquals(listOf(1L, 2L), r.files.map { it.triples })
        assertEquals(3L, r.totalTriples)
        assertEquals(2, r.loadedCount)
        assertTrue(r.failed.isEmpty())
        assertTrue(TtlGraphLoader.summary(r).startsWith("2 files loaded · 3 triples · "))
    }

    @Test
    fun parseErrorIsReportedPerFileAndOthersStillLoad() {
        val b = FakeBackend()
        val r = TtlGraphLoader.reload(b, listOf(src("a.ttl", "x"), src("bad.ttl", "BAD"), src("c.ttl", "y")))
        val bad = r.files.single { it.path == "bad.ttl" }
        assertFalse(bad.ok)
        assertEquals("Parser error at line 2 column 3: BAD", bad.error) // "reason=" prefix stripped
        assertEquals(listOf("a.ttl", "c.ttl"), r.files.filter { it.ok }.map { it.path })
        assertEquals(2L, r.totalTriples)
        assertTrue(TtlGraphLoader.errorReport(r).startsWith("bad.ttl\nParser error"))
        assertTrue(TtlGraphLoader.summary(r).contains("1 failed"))
    }

    @Test
    fun failedReloadDropsTheStaleVersion() {
        val b = FakeBackend()
        TtlGraphLoader.reload(b, listOf(src("a.ttl", "x\ny")))
        assertEquals(2L, b.files["a.ttl"])
        val r = TtlGraphLoader.reload(b, listOf(src("a.ttl", "BAD")))
        assertNotNull(r.files.single().error)
        assertNull(b.files["a.ttl"])
        assertEquals(0L, r.totalTriples)
    }

    @Test
    fun unreadableFileIsAnErrorNotACrash() {
        val b = FakeBackend()
        val r = TtlGraphLoader.reload(b, listOf(src("big.ttl", null)))
        assertEquals(TtlGraphLoader.UNREADABLE, r.files.single().error)
        assertTrue(b.files.isEmpty())
    }

    @Test
    fun readerThatThrowsIsAnErrorNotACrash() {
        val b = FakeBackend()
        val r = TtlGraphLoader.reload(b, listOf(TtlSource("x.ttl") { throw java.io.IOException("permission denied") }))
        assertEquals("permission denied", r.files.single().error)
    }

    @Test
    fun filesRemovedFromTheVaultAreDropped() {
        val b = FakeBackend()
        TtlGraphLoader.reload(b, listOf(src("a.ttl", "x"), src("old.ttl", "y")))
        val r = TtlGraphLoader.reload(b, listOf(src("a.ttl", "x")))
        assertEquals(listOf("old.ttl"), r.removed)
        assertEquals(listOf("a.ttl"), b.files.keys.toList())
        assertEquals(1L, r.totalTriples)
    }

    @Test
    fun reloadingTheSameFilesIsIdempotent() {
        val b = FakeBackend()
        val s = listOf(src("a.ttl", "x\ny"), src("b.ttl", "z"))
        val first = TtlGraphLoader.reload(b, s)
        val second = TtlGraphLoader.reload(b, s)
        assertEquals(first.totalTriples, second.totalTriples)
        assertTrue(second.removed.isEmpty())
    }

    @Test
    fun duplicatePathsLoadOnce() {
        val b = FakeBackend()
        val r = TtlGraphLoader.reload(b, listOf(src("a.ttl", "x"), src("a.ttl", "x")))
        assertEquals(1, r.files.size)
        assertEquals(1, b.calls.count { it == "load a.ttl" })
    }

    @Test
    fun timingsUseTheInjectedClock() {
        val b = FakeBackend()
        var t = 0L
        val r = TtlGraphLoader.reload(b, listOf(src("a.ttl", "x")), nowNanos = { t += 2_000_000; t })
        assertTrue(r.elapsedMs > 0)
        assertTrue(r.files.single().ms > 0)
    }

    @Test
    fun summaryFormatsCountsAndSingular() {
        val one = TtlLoadResult(listOf(TtlFileStatus("a.ttl", 1234, null, 1.0)), emptyList(), 1234, 12.4)
        assertEquals("1 file loaded · 1,234 triples · 12 ms", TtlGraphLoader.summary(one))
    }

    @Test
    fun errorTextFallsBackToTheTypeName() {
        assertEquals("IllegalStateException", TtlGraphLoader.errorText(IllegalStateException()))
        assertEquals("plain", TtlGraphLoader.errorText(RuntimeException("plain")))
    }
}
