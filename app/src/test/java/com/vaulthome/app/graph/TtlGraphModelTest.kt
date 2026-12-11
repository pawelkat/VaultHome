package com.vaulthome.app.graph

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MemBackend : TtlGraphBackend {
    override val label = "mem"
    val files = linkedMapOf<String, Long>()
    override fun loadFile(path: String, ttl: String): Long = ttl.lines().count { it.isNotBlank() }.toLong().also { files[path] = it }
    override fun removeFile(path: String) = files.remove(path) ?: 0
    override fun loadedFiles() = files.map { GraphFileInfo(it.key, it.value) }
    override fun totalTriples() = files.values.sum()
}

class TtlGraphModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun stop() = scope.cancel()

    private fun src(path: String, text: String) = TtlSource(path) { text }

    private fun TtlGraphModel.awaitIdle(): TtlGraphUiState = runBlocking {
        withTimeout(10_000) { state.first { !it.loading && (it.result != null || it.fatal != null) } }
    }

    @Test fun loadsAndPublishesTheResult() {
        val model = TtlGraphModel({ listOf(src("Ontology/b.ttl", "x\ny"), src("Ontology/a.ttl", "z")) }, { MemBackend() }, scope)
        model.loadIfNeeded()
        val s = model.awaitIdle()
        assertEquals(listOf("Ontology/a.ttl", "Ontology/b.ttl"), s.result!!.files.map { it.path })
        assertEquals(3, s.result!!.totalTriples)
        assertNull(s.fatal)
        assertNull(s.stage)
    }

    @Test fun aLoadSurvivesTheCallerGoingAway() {
        // The page used to run the load in its own coroutine; leaving it mid-load left loading=true forever.
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val model = TtlGraphModel({
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            listOf(src("Ontology/a.ttl", "x"))
        }, { MemBackend() }, scope)
        model.loadIfNeeded()
        assertTrue(started.await(10, TimeUnit.SECONDS))
        assertTrue(model.state.value.loading)
        model.loadIfNeeded() // the page reopened while the first load is running: no second load, no reset
        release.countDown()
        val s = model.awaitIdle()
        assertEquals(1, s.result!!.loadedCount)
        assertFalse(s.loading)
    }

    @Test fun aScanFailureShowsAnErrorAndCanBeRetried() {
        var fail = true
        val model = TtlGraphModel({ if (fail) throw IllegalStateException("reason=tree grant gone") else listOf(src("a.ttl", "x")) }, { MemBackend() }, scope)
        model.loadIfNeeded()
        val s = model.awaitIdle()
        assertEquals("tree grant gone", s.fatal)
        assertFalse(s.loading)
        assertNull(s.result)
        fail = false
        model.loadIfNeeded() // result is still null and nothing is loading, so opening the page again retries
        assertEquals(1, model.awaitIdleOk().result!!.loadedCount)
    }

    @Test fun aNativeLinkErrorIsReportedNotSwallowed() {
        val model = TtlGraphModel({ emptyList() }, { throw UnsatisfiedLinkError("dlopen failed: libvault_graph.so") }, scope)
        model.loadIfNeeded()
        val s = model.awaitIdle()
        assertTrue(s.fatal!!.contains("dlopen failed"))
        assertFalse(s.loading)
    }

    @Test fun filesAppearIncrementallyWhileLoading() {
        val seen = mutableListOf<Int>()
        val gate = CountDownLatch(1)
        lateinit var model: TtlGraphModel
        val sources = listOf(src("a.ttl", "x"), src("b.ttl", "y"), TtlSource("c.ttl") {
            seen += model.state.value.partial.size // what the page can show while c is still loading
            gate.countDown()
            "z"
        })
        model = TtlGraphModel({ sources }, { MemBackend() }, scope)
        model.loadIfNeeded()
        assertTrue(gate.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(2), seen)
        val s = model.awaitIdle()
        assertNotNull(s.result)
        assertEquals(3, s.result!!.loadedCount)
    }

    private fun TtlGraphModel.awaitIdleOk(): TtlGraphUiState = runBlocking {
        withTimeout(10_000) { state.first { !it.loading && it.result != null } }
    }
}
