package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vaulthome.app.graph.TtlFileStatus
import com.vaulthome.app.graph.TtlGraphUiState
import com.vaulthome.app.graph.TtlLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GraphScreenTest {
    @get:Rule val compose = createComposeRule()

    private val result = TtlLoadResult(
        files = listOf(
            TtlFileStatus("Ontology/core.ttl", 120, null, 1.5),
            TtlFileStatus("Ontology/broken.ttl", 0, "Parser error at line 4 column 2: oops", 0.2),
        ),
        removed = emptyList(),
        totalTriples = 120,
        elapsedMs = 3.0,
    )

    private fun show(state: TtlGraphUiState, onOpen: (String) -> Unit = {}, onCopy: (String) -> Unit = {}) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { androidx.compose.foundation.layout.Column { GraphBody(state, onOpen, onCopy) } } }
        }
    }

    @Test fun listsFilesWithCountsAndTheParseError() {
        show(TtlGraphUiState(result = result, backendLabel = "fake"))
        compose.onNodeWithText("Ontology/core.ttl").assertIsDisplayed()
        compose.onNodeWithText("120 triples").assertIsDisplayed()
        compose.onNodeWithText("Parser error at line 4 column 2: oops").assertIsDisplayed()
        compose.onNodeWithText("1 file loaded, 1 failed · 120 triples · 3 ms").assertIsDisplayed()
    }

    @Test fun tappingAFileOpensItsTtlView() {
        val opened = mutableListOf<String>()
        show(TtlGraphUiState(result = result), onOpen = { opened += it })
        compose.onNodeWithText("Ontology/core.ttl").performClick()
        compose.onNodeWithText("Ontology/broken.ttl").performClick() // a failed file still opens (raw view helps fix it). NoteScreen stack restore is in NoteStackRestoreTest.
        assertEquals(listOf("Ontology/core.ttl", "Ontology/broken.ttl"), opened)
    }

    private val expectedCopy = "Ontology/broken.ttl\nParser error at line 4 column 2: oops"

    @Test fun copyAllErrorsCopiesPathAndMessage() {
        val copied = mutableListOf<String>()
        show(TtlGraphUiState(result = result), onCopy = { copied += it })
        compose.onNodeWithText("Copy all errors").performClick()
        assertEquals(listOf(expectedCopy), copied)
    }

    @Test fun perFileCopyErrorCopiesThatFilesError() {
        val copied = mutableListOf<String>()
        val onlyBad = result.copy(files = result.files.drop(1))
        show(TtlGraphUiState(result = onlyBad), onCopy = { copied += it })
        compose.onNodeWithText("Copy error").performClick()
        assertEquals(listOf(expectedCopy), copied)
    }

    @Test fun fatalErrorIsShownWithCopy() {
        val copied = mutableListOf<String>()
        show(TtlGraphUiState(fatal = "dlopen failed: cannot locate symbol"), onCopy = { copied += it })
        compose.onNodeWithText("dlopen failed: cannot locate symbol").assertIsDisplayed()
        compose.onNodeWithText("Copy error").performClick()
        assertEquals(listOf("dlopen failed: cannot locate symbol"), copied)
    }

    @Test fun emptyVaultSaysSo() {
        show(TtlGraphUiState(result = TtlLoadResult(emptyList(), emptyList(), 0, 0.0)))
        compose.onNodeWithText("No .ttl files found. Pick the vault in Settings, then reload.").assertIsDisplayed()
    }

    @Test fun navReturnsToThePageOnlyAfterOpeningAFile() {
        GraphNav.show()
        assertTrue(GraphNav.open.value)
        GraphNav.leaveForFile()
        assertFalse(GraphNav.open.value)
        assertTrue(GraphNav.consumeReturn())
        assertFalse(GraphNav.consumeReturn()) // consumed once
        GraphNav.hide()
    }
}
