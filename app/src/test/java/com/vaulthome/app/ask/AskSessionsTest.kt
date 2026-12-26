package com.vaulthome.app.ask

import com.vaulthome.app.search.HistoryCache
import com.vaulthome.app.search.HistoryEntry
import com.vaulthome.app.search.HistoryItem
import com.vaulthome.app.search.HistoryItems
import com.vaulthome.app.search.QueryMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class) // org.json needs Android classes
class AskSessionsTest {
    private val nitro = AskOutcome.Nitro("A1", "m", listOf(Citation("n.md", "H", "s")), null, host = "TowerX", sizingNote = null)
    private val local = AskOutcome.Local("A2", NitroSkip.Down, "down", emptyList(), "err")
    private val only = AskOutcome.SearchOnly(NitroSkip.Disabled, "off", "none", emptyList(), null)

    private class Mem(var raw: String? = null) : HistoryCache {
        override fun load() = raw
        override fun save(raw: String) { this.raw = raw }
    }

    private fun repo(cache: Mem = Mem(), t: LongArray = longArrayOf(1000)): AskSessionRepo {
        var n = 0
        return AskSessionRepo(cache, { t[0] }, { "s${++n}" })
    }

    @Test fun firstQuestionCreatesSessionWithTrimmedTitle() {
        val r = repo()
        val doc = r.append(AskTurn("  what   is\nESP32?  ", nitro))
        val s = doc.active!!
        assertEquals("s1", s.id)
        assertEquals("what is ESP32?", s.title)
        assertEquals(1, s.turnCount)
        assertEquals(1000L, s.createdAt)
    }

    @Test fun followUpAppendsToActiveSession() {
        val t = longArrayOf(1000)
        val r = repo(t = t)
        r.append(AskTurn("q1", nitro)); t[0] = 2000
        val s = r.append(AskTurn("q2", local)).active!!
        assertEquals(listOf("q1", "q2"), s.turns.map { it.question })
        assertEquals(1000L, s.createdAt); assertEquals(2000L, s.updatedAt)
        assertEquals(1, r.state.value.sessions.size)
    }

    @Test fun newSessionThenReopen() {
        val r = repo()
        r.append(AskTurn("q1", nitro))
        assertNull(r.startNew().activeId)
        val second = r.append(AskTurn("other", nitro)).active!!
        assertEquals("s2", second.id)
        assertEquals(2, r.state.value.sessions.size)
        r.reopen("s1")
        val s1 = r.append(AskTurn("q1b", nitro)).active!!
        assertEquals("s1", s1.id); assertEquals(2, s1.turnCount)
        assertEquals("s1", r.reopen("missing").activeId)
    }

    @Test fun priorContextComesFromReopenedSession() {
        val r = repo()
        r.append(AskTurn("q1", nitro))
        val ui = AskSessionView.open(r.state.value.active!!)
        assertEquals(listOf("user", "assistant"), AskThread.priorMessages(ui.turns).map { it.role })
        assertEquals("s1", ui.sessionId)
    }

    @Test fun persistsAcrossRestart() {
        val cache = Mem()
        repo(cache).apply { append(AskTurn("q1", nitro)); append(AskTurn("q2", local)); append(AskTurn("q3", only)) }
        val doc = repo(cache).state.value
        assertEquals("s1", doc.activeId)
        assertEquals(listOf<AskOutcome?>(nitro, local, only), doc.active!!.turns.map { it.outcome })
    }

    @Test fun deleteAndClear() {
        val r = repo()
        r.append(AskTurn("q1", nitro))
        assertTrue(r.delete("s1").sessions.isEmpty()); assertNull(r.state.value.activeId)
        r.append(AskTurn("q2", nitro))
        assertTrue(r.clear().sessions.isEmpty())
    }

    @Test fun decodeGarbageDoesNotCrash() {
        assertTrue(AskSessionCodec.decode("not json").sessions.isEmpty())
        assertTrue(AskSessionCodec.decode("""{"sessions":[{"id":"x","turns":[{"q":"a","out":{"t":"weird"}}]},{"nope":1}]}""").sessions.single().turns.single().outcome == null)
    }

    @Test fun migrationTurnsOldAsksIntoSingleTurnSessionsOnce() {
        val legacy = listOf(
            HistoryEntry("old ask", QueryMode.Ask, 10), HistoryEntry("a search", QueryMode.Search, 20),
            HistoryEntry("older ask", QueryMode.Ask, 5),
        )
        val r = repo()
        val doc = r.migrate(legacy)
        assertEquals(listOf("old ask", "older ask"), doc.sessions.map { it.title })
        assertTrue(doc.sessions.all { it.turnCount == 1 && it.turns[0].outcome == null })
        assertEquals(10L, doc.sessions[0].updatedAt)
        assertEquals(doc, r.migrate(legacy + HistoryEntry("new", QueryMode.Ask, 30)))
        assertTrue(AskSessionView.open(doc.sessions[0]).turns.isEmpty())
    }

    @Test fun reaskingMigratedSessionFillsItsTurn() {
        val r = repo()
        val id = r.migrate(listOf(HistoryEntry("old ask", QueryMode.Ask, 10))).sessions[0].id
        r.reopen(id)
        val s = r.append(AskTurn("old ask", nitro)).active!!
        assertEquals(id, s.id); assertEquals(1, s.turnCount); assertEquals(nitro, s.turns[0].outcome)
    }

    @Test fun historyShowsSearchesAndSessionsNotOldAsks() {
        val r = repo(t = longArrayOf(50))
        r.append(AskTurn("q1", nitro)); r.append(AskTurn("q2", nitro))
        val items = HistoryItems.merge(
            listOf(HistoryEntry("s", QueryMode.Search, 100), HistoryEntry("old", QueryMode.Ask, 60), HistoryEntry("s0", QueryMode.Search, 10)),
            r.state.value.sessions, r.state.value.activeId,
        )
        assertEquals(3, items.size)
        assertTrue(items[0] is HistoryItem.Search)
        val sess = items[1] as HistoryItem.Session
        assertTrue(sess.active); assertEquals("q1", sess.session.title)
        assertEquals("2 turns · 1 min ago", HistoryItems.sessionSubtitle(sess.session, 50 + 90_000))
        assertEquals("1 turn · just now", HistoryItems.sessionSubtitle(sess.session.copy(turns = sess.session.turns.take(1)), 50))
    }

    @Test fun sessionStatusTransitionsAndOntologyRoundTrip() {
        val cache = Mem()
        val t = longArrayOf(1000)
        val r = repo(cache, t)
        r.append(AskTurn("q1", nitro))
        assertEquals(AgentSessionStatus.Active, r.state.value.active!!.status)
        r.startNew()
        assertEquals(AgentSessionStatus.Paused, r.state.value.sessions.single().status)
        t[0] = 2000
        r.append(AskTurn("q2", only))
        assertEquals(AgentSessionStatus.Failed, r.state.value.active!!.status)
        r.reopen("s1")
        assertEquals(AgentSessionStatus.Active, r.state.value.active!!.status)
        // Round-trip through AskSessionCodec using ontology values
        val reloaded = repo(cache).state.value
        assertEquals(AgentSessionStatus.Active, reloaded.sessions.first { it.id == "s1" }.status)
        assertEquals(AgentSessionStatus.Failed, reloaded.sessions.first { it.id == "s2" }.status)
        assertEquals("SessionActive", AgentSessionStatus.Active.ontologyValue)
        assertEquals("SessionPaused", AgentSessionStatus.Paused.ontologyValue)
        assertEquals("SessionCompleted", AgentSessionStatus.Completed.ontologyValue)
        assertEquals("SessionFailed", AgentSessionStatus.Failed.ontologyValue)
    }

    @Test fun sessionMetadataHelpersAndHistoryFilter() {
        val r = repo()
        r.append(AskTurn("Check router", nitro))
        r.setAgent("s1", "latitude-grok", "01a22ce4-f0ab-73a0-a495-c150dfc5e881")
        val s = r.state.value.active!!
        assertEquals("latitude-grok", s.modelOrWorker)
        assertEquals("A1", s.lastSnippet)
        assertEquals("01a22ce4…", s.shortSessionRef)
        val items = HistoryItems.merge(
            listOf(HistoryEntry("find", QueryMode.Search, 500)),
            r.state.value.sessions,
            r.state.value.activeId,
        )
        assertEquals(1, com.vaulthome.app.ui.HistoryFilterLogic.filter(items, com.vaulthome.app.ui.HistoryFilter.Sessions).size)
        assertEquals(1, com.vaulthome.app.ui.HistoryFilterLogic.filter(items, com.vaulthome.app.ui.HistoryFilter.Searches).size)
        assertEquals(2, com.vaulthome.app.ui.HistoryFilterLogic.filter(items, com.vaulthome.app.ui.HistoryFilter.All).size)
        assertEquals(com.vaulthome.app.ui.HistoryFilter.Sessions, com.vaulthome.app.ui.HistoryFilterLogic.defaultFilter(askMode = true, askEnabled = true))
        assertEquals(com.vaulthome.app.ui.HistoryFilter.All, com.vaulthome.app.ui.HistoryFilterLogic.defaultFilter(askMode = false, askEnabled = true))
    }

    @Test fun callbackAndResultNoteParseOntologySessionRef() {
        val cbJson = """{"@type":"DoorbellCallback","id":"req-1","from":"latitude-grok","status":"Done","resultRef":"Agents/Results/2026-12/req-1.md","sessionRef":"01a22ce4-f0ab-73a0-a495-c150dfc5e881","ts":"2026-12-26T14:20:00+01:00"}"""
        val cb = Doorbell.parseCallback(cbJson)!!
        assertEquals("01a22ce4-f0ab-73a0-a495-c150dfc5e881", cb.sessionRef)
        val job = AgentJob(id = "req-1", workerId = "latitude-grok", device = "latitude", prompt = "hi", sessionRef = null, startedMs = 1L, updatedMs = 1L)
        val afterCb = AgentJobs.applyCallback(job, cb, 2L)
        assertEquals("01a22ce4-f0ab-73a0-a495-c150dfc5e881", afterCb.sessionId)

        val noteWithSessionRef = "---\nid: req-1\nstatus: Done\nsessionRef: sess-onto-42\n---\n\nAll good."
        assertEquals("sess-onto-42", AgentResultNote.parse(noteWithSessionRef)!!.agentSession)
        val noteWithGrokSession = "---\nid: req-2\nstatus: Done\ngrok_session: 01a22ce4-f0ab-73a0-a495-c150dfc5e881\n---\n\nDone."
        assertEquals("01a22ce4-f0ab-73a0-a495-c150dfc5e881", AgentResultNote.parse(noteWithGrokSession)!!.agentSession)
    }
}
