package com.vaulthome.events

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Engine against an in-memory bus that behaves like the Rust hub (keeps the stamp that beats) and,
 * like zenoh-kotlin without `Locality::Remote`, delivers every put to *all* subscribers including
 * the publisher's own session.
 */
class SyncEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    class Bus {
        val stored = HashMap<String, NoteEvent>()
        val history = HashMap<String, ArrayList<NoteEvent>>()
        val subs = CopyOnWriteArrayList<(String, ByteArray) -> Unit>()
        val blobServers = CopyOnWriteArrayList<Pair<String, (String, Long, Long) -> ByteArray?>>()
        var puts = 0
        var maxPut = 0
        var chunkRequests = 0
        val configs = CopyOnWriteArrayList<LinkConfig>()
        val acks = CopyOnWriteArrayList<Triple<String, String, TransferAck>>()

        fun link(device: String = "") = object : EventLink {
            override fun subscribe(onSample: (String, ByteArray) -> Unit) { subs += onSample }
            override fun publish(ev: NoteEvent) {
                synchronized(this@Bus) {
                    puts++
                    maxPut = maxOf(maxPut, ev.encode().size)
                    val cur = stored[ev.path]
                    if (cur == null || ev.stamp.beats(cur.stamp)) stored[ev.path] = ev
                    history.getOrPut(ev.path) { ArrayList() }.add(ev)
                }
                subs.forEach { it(ev.key(), ev.encode()) }
            }
            override fun fetchIndex(timeoutMs: Long) = synchronized(this@Bus) { IndexReply(1, "fake", stored.values.map { it.stamp }) }
            override fun fetchNote(path: String, timeoutMs: Long) = synchronized(this@Bus) { stored[path] }
            override fun fetchHistory(path: String, limit: Int, timeoutMs: Long) = synchronized(this@Bus) {
                val ents = (history[path] ?: emptyList()).asReversed().take(limit).map { HistoryEntry(it.stamp.sha256, it.stamp.prevSha256) }
                HistoryReply(1, "fake", path, ents)
            }
            override fun routerCount() = 1
            override fun peerCount() = 0
            override fun serveBlobs(
                device: String,
                provider: (String, Long, Long) -> ByteArray?,
                describe: (String) -> BlobLabel?,
                log: (String) -> Unit,
            ) { blobServers += device to provider }
            override fun fetchChunk(sha: String, index: Long, chunkSize: Long, timeoutMs: Long, src: String): ByteArray? {
                synchronized(this@Bus) { chunkRequests++ }
                return blobServers.filter { Blob.agentAnswers(it.first, src) }.firstNotNullOfOrNull { it.second(sha, index, chunkSize) }
            }
            override fun publishAck(sha256: String, ack: TransferAck) {
                acks += Triple(device, sha256, ack)
            }
            override fun close() {}
        }
    }

    private fun engine(bus: Bus, dir: File, dev: String) = SyncEngine(
        SyncCore(FileVaultTree(dir), dev, AgentState(dev, dir.path)),
        LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
        openLink = { bus.configs += it; bus.link(it.device) },
        options = EngineOptions(
            rescanIntervalMs = 100, catchupIntervalMs = 60_000, linkCheckMs = 1_000,
            partialDir = File(tmp.root, "partial-$dev"), hubWaitMs = 0,
        ),
    )

    private fun waitFor(ms: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(20)
        }
    }

    @Test
    fun linkOpensWithDeviceIdentity() {
        val bus = Bus()
        val e = engine(bus, tmp.newFolder("id"), "s24")
        e.start()
        waitFor { bus.configs.isNotEmpty() && bus.blobServers.isNotEmpty() }
        assertEquals("s24", bus.configs.first().device)
        assertEquals("s24", bus.blobServers.first().first)
        e.stop(); e.awaitStopped(5_000)
    }

    @Test
    fun twoEnginesSyncWithoutEchoLoops() {
        val bus = Bus()
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        File(a, "Notes").mkdirs(); File(a, "Notes/one.md").writeText("1")
        File(b, "Daily").mkdirs(); File(b, "Daily/2026-11-18.md").writeText("d")
        val ea = engine(bus, a, "box").also { it.start() }
        waitFor { bus.stored.containsKey("Notes/one.md") }
        val eb = engine(bus, b, "s24").also { it.start() }
        // B catches up A's note from the store; A gets B's note live.
        waitFor { File(b, "Notes/one.md").exists() && File(a, "Daily/2026-11-18.md").exists() }
        waitFor {
            val sha = sha256Hex("1".toByteArray())
            bus.acks.count { it.second == sha && it.third.status == AckStatus.OK } >= 2
        }
        val sha = sha256Hex("1".toByteArray())
        val who = bus.acks.filter { it.second == sha && it.third.status == AckStatus.OK }.map { it.first }.toSet()
        assertEquals(setOf("box", "s24"), who)
        // Edit on B propagates to A through the rescan poll.
        Thread.sleep(50)
        File(b, "Notes/one.md").writeText("1 edited on s24")
        waitFor { File(a, "Notes/one.md").readText() == "1 edited on s24" }
        assertEquals(2L, bus.stored["Notes/one.md"]!!.stamp.version)
        // Quiet period: no echo ping-pong, the put counter stays put.
        Thread.sleep(500)
        val puts = bus.puts
        Thread.sleep(500)
        assertEquals(puts, bus.puts)
        assertTrue(ea.status.applied >= 1 && eb.status.published >= 1)
        ea.stop(); eb.stop()
        assertTrue(ea.awaitStopped(2_000) && eb.awaitStopped(2_000))
    }

    @Test
    fun largeFileTravelsAsBlobReferencePlusChunks() {
        val bus = Bus()
        val a = tmp.newFolder("ba"); val b = tmp.newFolder("bb")
        File(a, "Daily").mkdirs(); File(b, "Daily").mkdirs()
        val ea = engine(bus, a, "s24").also { it.start() }
        val eb = engine(bus, b, "box").also { it.start() }
        Thread.sleep(200)
        val photo = ByteArray(3_000_000) { (it * 7 % 253).toByte() }
        File(a, "Daily/photo.jpg").writeBytes(photo)
        waitFor(10_000) { File(b, "Daily/photo.jpg").let { it.isFile && it.length() == photo.size.toLong() && sha256Hex(it.readBytes()) == sha256Hex(photo) } }
        val stored = bus.stored["Daily/photo.jpg"]!!
        assertTrue("stored as a reference", stored.isBlobRef)
        assertEquals(12L, stored.blob!!.chunks)
        assertTrue("no put carried the photo (max ${bus.maxPut} B)", bus.maxPut < 4096)
        assertTrue(bus.chunkRequests >= 12)
        assertTrue("partial files cleaned up", File(tmp.root, "partial-box").listFiles().orEmpty().isEmpty())
        // A late joiner gets it through catch-up.
        val c = tmp.newFolder("bc")
        val ec = engine(bus, c, "nitro5").also { it.start() }
        waitFor(10_000) { File(c, "Daily/photo.jpg").let { it.isFile && sha256Hex(it.readBytes()) == sha256Hex(photo) } }
        listOf(ea, eb, ec).forEach { it.stop() }
    }

    @Test
    fun catchUpDoesNotConflictOnStaleAncestor() {
        val bus = Bus()
        val a = tmp.newFolder("sa"); val b = tmp.newFolder("sb")
        File(a, "Notes").mkdirs(); File(b, "Notes").mkdirs()
        val stateB = File(tmp.root, "sb-state.json")
        val ea = engine(bus, a, "box").also { it.start() }
        val eb = SyncEngine(
            SyncCore(FileVaultTree(b), "towerx", AgentState("towerx", b.path), stateB),
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = { bus.link(it.device) },
            options = EngineOptions(
                rescanIntervalMs = 100, catchupIntervalMs = 60_000, linkCheckMs = 1_000,
                partialDir = File(tmp.root, "partial-towerx"), hubWaitMs = 0,
            ),
        ).also { it.start() }
        File(a, "Notes/story.md").writeText("v1\n")
        waitFor { File(b, "Notes/story.md").let { it.isFile && it.readText() == "v1\n" } }
        eb.stop(); eb.awaitStopped(2_000)
        File(a, "Notes/story.md").writeText("v2\n")
        waitFor { bus.stored["Notes/story.md"]?.stamp?.version == 2L }
        File(a, "Notes/story.md").writeText("v3\n")
        waitFor { bus.stored["Notes/story.md"]?.stamp?.version == 3L }
        val eb2 = SyncEngine(
            SyncCore(FileVaultTree(b), "towerx", AgentState.loadOrNew(stateB, "towerx", b.path), stateB),
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = { bus.link(it.device) },
            options = EngineOptions(
                rescanIntervalMs = 100, catchupIntervalMs = 60_000, linkCheckMs = 1_000,
                partialDir = File(tmp.root, "partial-towerx2"), hubWaitMs = 0,
            ),
        ).also { it.start() }
        waitFor { File(b, "Notes/story.md").readText() == "v3\n" }
        assertTrue(
            "stale v1 must not become a conflict copy: ${b.walkTopDown().filter { it.name.contains("conflict") }.toList()}",
            b.walkTopDown().none { it.name.contains("conflict") },
        )
        ea.stop(); eb2.stop()
    }

    @Test
    fun fileOverEightMibRoundTrips() {
        val bus = Bus()
        val a = tmp.newFolder("biga"); val b = tmp.newFolder("bigb")
        File(a, "Daily").mkdirs(); File(b, "Daily").mkdirs()
        val ea = engine(bus, a, "box").also { it.start() }
        val eb = engine(bus, b, "towerx").also { it.start() }
        Thread.sleep(200)
        val bytes = ByteArray(20_000_000) { (it * 13 % 251).toByte() }
        File(a, "Daily/big.bin").writeBytes(bytes)
        waitFor(40_000) {
            File(b, "Daily/big.bin").let { it.isFile && it.length() == bytes.size.toLong() && sha256File(it) == sha256Hex(bytes) }
        }
        assertTrue(b.walkTopDown().none { it.name.contains("conflict") })
        ea.stop(); eb.stop()
    }

    /** P1: RouterSetTracker catches 2 -> 1 -> 2 flaps as well as 0 -> 1. */
    @Test
    fun routerSetTrackerDetectsMultiRouterFlap() {
        val tracker = RouterSetTracker(setOf("r1", "r2"))
        val steady = tracker.update(setOf("r1", "r2"))
        assertTrue(steady.added.isEmpty() && !steady.allLost)
        val dropped = tracker.update(setOf("r1"))
        assertTrue(dropped.added.isEmpty() && !dropped.allLost)
        val back = tracker.update(setOf("r1", "r2"))
        assertEquals(setOf("r2"), back.added)
        assertTrue(!back.allLost)
        val allDown = tracker.update(emptySet())
        assertTrue(allDown.added.isEmpty() && allDown.allLost)
        val up = tracker.update(setOf("r1"))
        assertEquals(setOf("r1"), up.added)
    }

    /** P1: SyncEngine triggers a single debounced catch-up on 2 -> 1 -> 2 router flap (no storm). */
    @Test
    fun routerFlapTwoToOneToTwoTriggersDebouncedCatchUp() {
        val bus = Bus()
        val zids = java.util.concurrent.atomic.AtomicReference(setOf("r1", "r2"))
        val indexCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val dir = tmp.newFolder("p1-flap")
        val e = SyncEngine(
            SyncCore(FileVaultTree(dir), "s24", AgentState("s24", dir.path)),
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = {
                val base = bus.link(it.device)
                object : EventLink by base {
                    override fun routerCount() = zids.get().size
                    override fun routerZids() = zids.get()
                    override fun fetchIndex(timeoutMs: Long): IndexReply? {
                        indexCalls.incrementAndGet()
                        return base.fetchIndex(timeoutMs)
                    }
                }
            },
            options = EngineOptions(
                rescanIntervalMs = 60_000,
                catchupIntervalMs = 60_000,
                linkCheckMs = 40,
                catchupDebounceMs = 150,
                partialDir = File(tmp.root, "partial-p1"),
                hubWaitMs = 0,
            ),
        )
        e.start()
        waitFor { indexCalls.get() >= 1 }
        val before = indexCalls.get()

        // Flap 2 -> 1 -> 2 -> 1 -> 2 quickly; debounce should coalesce into a catch-up.
        zids.set(setOf("r1"))
        Thread.sleep(60)
        zids.set(setOf("r1", "r2"))
        Thread.sleep(60)
        zids.set(setOf("r1"))
        Thread.sleep(60)
        zids.set(setOf("r1", "r2"))

        waitFor { indexCalls.get() > before }
        Thread.sleep(250)
        val added = indexCalls.get() - before
        assertTrue("expected debounced catch-up (1..2), got $added", added in 1..2)
        e.stop(); e.awaitStopped(5_000)
    }

    /** P0 + P2 + P3 end-to-end in SyncEngine: relays foreign descendant, warns & counts skipped, scans external edit. */
    @Test
    fun catchUpRelaysDescendantWarnsOnSkippedAndScansExternalEdit() {
        val bus = Bus()
        val v1 = NoteEvent.put("Notes/oled.md", "v1".toByteArray(), "latitude", 1, null, 1_000)
            .by("latitude/grok", Cause.LOCAL_EDIT)
        val ext1 = NoteEvent.put("Notes/ext.md", "ext-v1".toByteArray(), "s24", 1, null, 1_000)
            .by("s24/vaulthome", Cause.LOCAL_EDIT)
        bus.stored[v1.path] = v1
        bus.stored[ext1.path] = ext1

        val dir = tmp.newFolder("p0-p2-p3")
        val state = AgentState("s24", dir.path)
        val core = SyncCore(FileVaultTree(dir), "s24", state)
        val v2 = NoteEvent.put("Notes/oled.md", "v2".toByteArray(), "latitude", 2, v1.stamp.sha256, 2_000)
            .by("latitude/grok", Cause.LOCAL_EDIT)
        val unknown = NoteEvent.put("Notes/unknown.md", "nope".toByteArray(), "latitude", 1, null, 2_500)
        core.onIncoming(v1)
        core.onIncoming(v2)
        core.onIncoming(unknown)
        core.onIncoming(ext1)
        core.seeding = false

        // External disk edit to Notes/ext.md (state == hub) before catch-up.
        Thread.sleep(5)
        File(dir, "Notes/ext.md").writeText("ext-v2-external")
        File(dir, "Notes/ext.md").setLastModified(System.currentTimeMillis() + 2_000)

        val logs = CopyOnWriteArrayList<String>()
        val e = SyncEngine(
            core,
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = { bus.link(it.device) },
            log = { logs += it },
            options = EngineOptions(
                rescanIntervalMs = 60_000,
                catchupIntervalMs = 60_000,
                linkCheckMs = 60_000,
                partialDir = File(tmp.root, "partial-p023"),
                hubWaitMs = 0,
            ),
        )
        e.start()
        waitFor {
            bus.stored["Notes/oled.md"]?.stamp?.version == 2L &&
                bus.stored["Notes/ext.md"]?.stamp?.version == 2L &&
                e.syncStatus.snapshot().skippedDivergence == 1L
        }

        // P0: relayed with original origin & writer and cause = catchup-relay.
        val relayed = bus.stored["Notes/oled.md"]!!
        assertEquals("latitude", relayed.stamp.origin)
        assertEquals("latitude/grok", relayed.stamp.writer)
        assertEquals(Cause.CATCHUP_RELAY, relayed.stamp.cause)

        // Anti-resurrection: unknown foreign file not relayed.
        assertTrue("unknown.md must not be relayed", "Notes/unknown.md" !in bus.stored)

        // P2: WARN logged + SyncStatus & EngineStatus counters updated.
        assertTrue("expected WARN log, got $logs", logs.any { it.contains("WARN catch-up: skipping divergence") })
        assertEquals(1L, e.syncStatus.snapshot().skippedDivergence)
        assertEquals(1, e.status.skippedDivergence)

        // P3: external edit converged in the same catch-up pass.
        assertEquals("ext-v2-external", String(bus.stored["Notes/ext.md"]!!.content!!))

        e.stop(); e.awaitStopped(5_000)
    }

    @Test fun deleteNotesRemovesFilesPublishesTombstonesAndBypassesMassDeleteGuard() {
        val bus = Bus()
        val dirA = tmp.newFolder("del-a")
        val dirB = tmp.newFolder("del-b")
        val paths = (1..6).map { "Agents/Threads/old-$it.md" }
        for (p in paths) {
            File(dirA, p).apply { parentFile!!.mkdirs(); writeText("thread $p") }
        }
        val aCore = SyncCore(FileVaultTree(dirA), "a", AgentState("a", dirA.path), maxDelete = 2)
        val aChanged = CopyOnWriteArrayList<String>()
        val a = SyncEngine(
            aCore,
            LinkConfig(LinkMode.CLIENT, listOf("tcp/127.0.0.1:1")),
            openLink = { bus.configs += it; bus.link(it.device) },
            options = EngineOptions(rescanIntervalMs = 100, catchupIntervalMs = 60_000, linkCheckMs = 1_000, partialDir = File(tmp.root, "partial-del-a"), hubWaitMs = 0),
            onVaultChanged = { aChanged += it },
        )
        val b = engine(bus, dirB, "b")
        a.start()
        b.start()
        try {
            waitFor { paths.all { File(dirB, it).isFile } }
            val res = a.deleteNotes(paths)
            assertEquals(paths, res.deleted)
            assertEquals(paths.size, res.published)
            assertTrue(res.failed.isEmpty())
            assertTrue(paths.all { !File(dirA, it).exists() })
            assertTrue(aChanged.containsAll(paths))
            waitFor { paths.all { !File(dirB, it).exists() } }
            for (p in paths) {
                val ev = bus.stored[p]!!
                assertTrue(ev.stamp.deleted)
                assertEquals("a/vaulthome", ev.stamp.writer)
                assertEquals(Cause.DELETE, ev.stamp.cause)
            }
            // Catch-up must not resurrect explicitly deleted notes.
            a.catchUpNow()
            Thread.sleep(200)
            assertTrue(paths.all { !File(dirA, it).exists() })
        } finally {
            a.stop(); b.stop()
            a.awaitStopped(3_000); b.awaitStopped(3_000)
        }
    }
}
