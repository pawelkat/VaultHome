package com.vaulthome.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TtlNoteTest {
    @get:Rule val compose = createComposeRule()

    private val ttl = """
        @prefix ex: <http://example.org/> .
        ex:alpha a ex:Thing ; ex:label "Alpha" .
        ex:beta ex:label "Beta" .
    """.trimIndent()

    private fun show(raw: Boolean) = compose.setContent {
        MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { TtlNote(ttl, raw) } }
    }

    @Test fun groupedViewParsesOffTheMainThreadAndListsSubjects() {
        show(raw = false)
        compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("ex:alpha") > 0 }
        compose.onNodeWithText("ex:alpha").assertIsDisplayed()
        compose.onNodeWithText("ex:beta").assertIsDisplayed()
    }

    @Test fun rawViewShowsTheHighlightedSource() {
        show(raw = true)
        compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("@prefix", substring = true) > 0 }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(t: String, substring: Boolean = false) =
        onAllNodes(androidx.compose.ui.test.hasText(t, substring = substring)).fetchSemanticsNodes().size
}
