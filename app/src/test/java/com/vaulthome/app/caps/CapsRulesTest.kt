package com.vaulthome.app.caps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsRulesTest {
    private fun issues(raw: String, ctx: CapsContext = CapsContext()): List<CapsIssue> {
        val doc = CapsFixtures.parser().parse(raw)!!
        return CapsRules.evaluate(doc, ctx)
    }

    private fun ids(list: List<CapsIssue>) = list.map { it.ruleId }

    private val router = CapsFixtures.res("example-zenoh-router-towerx.json")
    private val latitude = CapsFixtures.res("latitude-live-20261212.json")
    private val towerx = CapsFixtures.res("towerx-live-20261201.json")

    @Test fun healthyRouterExampleHasNoIssues() {
        assertEquals(emptyList<String>(), ids(issues(router, CapsContext(device = "towerx"))))
    }

    @Test fun routerWithoutListenerIsFlagged() {
        val broken = router.replace(Regex("\"listenEndpoints\": \\[[^\\]]*\\]"), "\"listenEndpoints\": []")
        assertTrue(broken != router)
        val found = issues(broken)
        assertEquals(listOf("router-no-listener"), ids(found))
        assertEquals(Severity.Warn, found.single().severity)
    }

    @Test fun clientWithoutLinkedRouterIsFlaggedButLinkedLatitudeIsNot() {
        assertEquals(emptyList<String>(), ids(issues(latitude, CapsContext(device = "latitude"))))
        val unlinked = latitude.replace(Regex("\"linkedRouters\":\\[[^\\]]*\\]"), "\"linkedRouters\":[]")
        assertTrue(unlinked != latitude)
        assertEquals(listOf("client-no-router"), ids(issues(unlinked)))
    }

    @Test fun readyFalseIsFlagged() {
        val notReady = towerx.replace("\"ready\": true", "\"ready\": false")
        assertTrue(notReady != towerx)
        assertEquals(listOf("not-ready"), ids(issues(notReady)))
    }

    @Test fun servingAModelThatIsNotListedIsFlagged() {
        val bad = towerx.replace("\"servesModel\": \"https://pawelkat.github.io/vault-ontology/id/towerx-qwen3.5-9b-q5_k_m\"", "\"servesModel\": \"urn:other-model\"")
        assertTrue(bad != towerx)
        assertTrue("serves-unlisted-model" in ids(issues(bad)))
    }

    @Test fun staleOfflineAndNotAdvertisedAreDocumentLevel() {
        val found = issues(towerx, CapsContext(device = "towerx", stale = true, atMs = 0, advertised = false, presenceOnline = false, nowMs = 600_000))
        assertEquals(setOf("stale-caps", "not-advertised", "device-offline"), ids(found).toSet())
        assertTrue(found.all { it.nodeId == null })
        assertTrue(found.first { it.ruleId == "stale-caps" }.message.contains("10 min ago"))
    }

    @Test fun readyProviderWithFailingHealthIsAnError() {
        val found = issues(towerx, CapsContext(device = "towerx", healthOk = false, healthDetail = "connection refused"))
        val e = found.single()
        assertEquals("ready-but-down", e.ruleId)
        assertEquals(Severity.Error, e.severity)
        assertTrue(e.message.contains("connection refused"))
        assertEquals(emptyList<String>(), ids(issues(towerx, CapsContext(device = "towerx", healthOk = true))))
    }

    @Test fun nodeHostedOnAnotherDeviceThanPublishedForIsFlagged() {
        assertEquals(listOf("wrong-device"), ids(issues(latitude, CapsContext(device = "towerx"))).distinct())
    }

    @Test fun unknownInputsDisableTheirRules() {
        assertEquals(emptyList<String>(), ids(issues(towerx)))
    }

    @Test fun customRuleRowsWorkWithoutNewCode() {
        val rule = NodeRule("peer-listens", Severity.Info, "ZenohSession", listOf(Cond.Eq("zenohRole", "client")), "just a client")
        val doc = CapsFixtures.parser().parse(latitude)!!
        assertEquals(listOf("peer-listens"), ids(CapsRules.evaluate(doc, CapsContext(), listOf(rule))))
    }
}
