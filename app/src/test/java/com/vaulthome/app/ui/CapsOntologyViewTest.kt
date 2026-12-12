package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.caps.CapsContext
import com.vaulthome.app.caps.CapsFixtures
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CapsOntologyViewTest {
    @get:Rule val compose = createComposeRule()

    private fun show(raw: String, ctx: CapsContext, nowMs: Long) {
        val ev = CapsEvidence("towerx", raw, CapsSource.Zenoh, atMs = nowMs - 60_000, zenohKey = "vault/caps/towerx")
        val state = buildCapsOntologyState(ev, CapsFixtures.terms, CapsFixtures.context, ctx)
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { CapsOntologyBody(ev, state, nowMs) } } }
    }

    @Test fun showsOntologyLabelsHelpGroupedModelsAndMismatch() {
        val now = 1_800_000_000_000L
        show(CapsFixtures.res("towerx-live-20261201.json"), CapsContext(device = "towerx", healthOk = false, healthDetail = "down", nowMs = now), now)
        compose.onNodeWithText("TowerX chat proxy").assertExists()
        compose.onNodeWithText("context window").assertExists()
        compose.onAllNodesWithText("Qwen3.5-9B Q5_K_M")[0].assertExists()
        compose.onNodeWithContentDescription("mismatch ready-but-down").assertExists()
    }

    @Test fun zenohRouterWithoutListenerShowsTheMismatch() {
        val now = 1_800_000_000_000L
        val raw = CapsFixtures.res("example-zenoh-router-towerx.json").replace(Regex("\"listenEndpoints\": \\[[^\\]]*\\]"), "\"listenEndpoints\": []")
        show(raw, CapsContext(device = "towerx", nowMs = now), now)
        compose.onNodeWithText("Zenoh role").assertExists()
        compose.onNodeWithContentDescription("mismatch router-no-listener").assertExists()
        compose.onNodeWithText("none").assertExists()
    }

    @Test fun timeTapSwitchesBetweenRelativeAndAbsolute() {
        val now = java.time.Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
        val raw = """{"@graph":[{"@id":"urn:x","@type":"WorkerSnapshot","observedAt":"2026-12-12T11:57:00Z"}]}"""
        show(raw, CapsContext(nowMs = now), now)
        compose.onNodeWithText("3 min ago").assertIsDisplayed().performClick()
        compose.onNodeWithText("2026-12-12", substring = true).assertIsDisplayed()
    }

    @Test fun progressPairShowsBarAndCounts() {
        val now = 1_800_000_000_000L
        show("""{"@graph":[{"@id":"urn:x","@type":"Foo","catchUpDone":30,"catchUpTotal":120}]}""", CapsContext(nowMs = now), now)
        compose.onNodeWithContentDescription("progress catchUpDone").assertIsDisplayed()
        compose.onNodeWithText("30 / 120 (25%)").assertIsDisplayed()
    }

    @Test fun nonJsonPointsToRawView() {
        val now = 1_800_000_000_000L
        show("not json", CapsContext(nowMs = now), now)
        compose.onNodeWithText("Use Raw JSON", substring = true).assertIsDisplayed()
    }
}
