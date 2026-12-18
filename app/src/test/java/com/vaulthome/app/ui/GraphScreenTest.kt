package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import com.vaulthome.app.graph.GraphFileKind
import com.vaulthome.app.graph.GraphFileRow
import com.vaulthome.app.graph.GraphLinkMismatch
import com.vaulthome.app.graph.GraphStart
import com.vaulthome.app.graph.VaultGraphResult
import com.vaulthome.app.graph.VaultGraphUiState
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

    private val result = VaultGraphResult(
        files = listOf(
            GraphFileRow("Ontology/core.ttl", GraphFileKind.TTL, 120),
            GraphFileRow("Ontology/broken.ttl", GraphFileKind.TTL, 0, "Parser error at line 4 column 2: oops"),
            GraphFileRow("Inventory/TowerX.md", GraphFileKind.NOTE, 14),
        ),
        removed = emptyList(),
        ttlCount = 1,
        noteCount = 1,
        totalTriples = 134,
        resolvedTriples = 10,
        resolvedLinks = 7,
        unresolvedLinks = 2,
        mismatches = listOf(GraphLinkMismatch("Notes/Copy.md", "host", "link-id-mismatch", "host links to Nitro5 but host_id is vid:towerx")),
        start = GraphStart.SNAPSHOT,
        snapshotNote = null,
        loaded = 1,
        unchanged = 2,
        savedSnapshot = true,
        elapsedMs = 42.0,
        snapshotPath = "/cache/vault-graph/vault-graph.snapshot",
    )

    private fun show(state: VaultGraphUiState, onOpen: (String) -> Unit = {}, onCopy: (String) -> Unit = {}, onRebuild: () -> Unit = {}) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { androidx.compose.foundation.layout.Column { GraphBody(state, onOpen, onCopy, onRebuild) } } }
        }
    }

    @Test fun showsSummaryStatsFilesAndMismatches() {
        show(VaultGraphUiState(result = result, backendLabel = "fake"))
        compose.onNodeWithText("1 .ttl · 1 .md · 134 triples").assertIsDisplayed()
        compose.onNodeWithText("Links: 7 resolved · 2 unresolved · 1 mismatch").assertIsDisplayed()
        compose.onNodeWithText("Start: restored from cache snapshot · 42 ms").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        compose.onNodeWithText("Ontology/core.ttl").assertIsDisplayed()
        compose.onNodeWithText("Inventory/TowerX.md").assertIsDisplayed()
        compose.onNodeWithText("Parser error at line 4 column 2: oops").assertIsDisplayed()
        compose.onNodeWithText("link-id-mismatch · host").assertIsDisplayed()
    }

    @Test fun tappingAFileOrMismatchOpensIt() {
        val opened = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onOpen = { opened += it })
        compose.onNodeWithText("link-id-mismatch · host").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        compose.onNodeWithText("Ontology/core.ttl").performClick()
        compose.onNodeWithText("Inventory/TowerX.md").performClick()
        assertEquals(listOf("Notes/Copy.md", "Ontology/core.ttl", "Inventory/TowerX.md"), opened)
    }

    @Test fun filterChipsNarrowTheList() {
        show(VaultGraphUiState(result = result))
        compose.onNodeWithText("Notes 1").performClick()
        compose.onNodeWithText("Inventory/TowerX.md").assertIsDisplayed()
        compose.onNodeWithText("Ontology/core.ttl").assertDoesNotExist()
        compose.onNodeWithText("TTL 2").performClick()
        compose.onNodeWithText("Ontology/core.ttl").assertIsDisplayed()
        compose.onNodeWithText("Inventory/TowerX.md").assertDoesNotExist()
    }

    @Test fun rebuildButtonCallsRebuild() {
        var rebuilt = 0
        show(VaultGraphUiState(result = result), onRebuild = { rebuilt++ })
        compose.onNodeWithText("Rebuild").performClick()
        assertEquals(1, rebuilt)
    }

    private val expectedCopy = "Ontology/broken.ttl\nParser error at line 4 column 2: oops"

    @Test fun copyAllErrorsCopiesPathAndMessage() {
        val copied = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onCopy = { copied += it })
        compose.onNodeWithText("Copy all errors").performClick()
        assertEquals(listOf(expectedCopy), copied)
    }

    @Test fun perFileCopyErrorCopiesThatFilesError() {
        val copied = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onCopy = { copied += it })
        compose.onNodeWithText("Copy error").performClick()
        assertEquals(listOf(expectedCopy), copied)
    }

    @Test fun fatalErrorIsShownWithCopy() {
        val copied = mutableListOf<String>()
        show(VaultGraphUiState(fatal = "dlopen failed: cannot locate symbol"), onCopy = { copied += it })
        compose.onNodeWithText("dlopen failed: cannot locate symbol").assertIsDisplayed()
        compose.onNodeWithText("Copy error").performClick()
        assertEquals(listOf("dlopen failed: cannot locate symbol"), copied)
    }

    @Test fun emptyVaultSaysSo() {
        show(VaultGraphUiState(result = result.copy(files = emptyList(), mismatches = emptyList())))
        compose.onNodeWithText("No .ttl or Markdown files found. Pick the vault in Settings, then reload.").assertIsDisplayed()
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
