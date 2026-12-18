package com.vaulthome.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import com.vaulthome.app.graph.GraphTriple
import com.vaulthome.app.graph.TripleInspectResult
import com.vaulthome.app.graph.TripleInspector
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

    private fun show(state: VaultGraphUiState, onOpen: (String) -> Unit = {}, onCopy: (String) -> Unit = {}, onRebuild: () -> Unit = {}, onInspect: (String) -> Unit = {}) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { androidx.compose.foundation.layout.Column { GraphBody(state, onOpen, onCopy, onRebuild, onInspect) } } }
        }
    }

    private fun scrollTo(text: String) = compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))

    @Test fun showsSummaryStatsFilesAndMismatches() {
        show(VaultGraphUiState(result = result, backendLabel = "fake"))
        compose.onNodeWithText("1 .ttl · 1 .md · 134 triples").assertIsDisplayed()
        compose.onNodeWithText("Links: 7 resolved · 2 unresolved · 1 mismatch").assertIsDisplayed()
        compose.onNodeWithText("Start: restored from cache snapshot · 42 ms").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Inventory/TowerX.md"))
        scrollTo("Ontology/core.ttl")
        compose.onNodeWithText("Ontology/core.ttl").assertIsDisplayed()
        scrollTo("Inventory/TowerX.md")
        compose.onNodeWithText("Inventory/TowerX.md").assertIsDisplayed()
        scrollTo("Parser error at line 4 column 2: oops")
        compose.onNodeWithText("Parser error at line 4 column 2: oops").assertIsDisplayed()
        scrollTo("link-id-mismatch · host")
        compose.onNodeWithText("link-id-mismatch · host").assertIsDisplayed()
    }

    @Test fun openLinksOpenTheFileOrMismatchNote() {
        val opened = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onOpen = { opened += it })
        for (path in listOf("Notes/Copy.md", "Ontology/core.ttl", "Inventory/TowerX.md")) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("open:$path"))
            compose.onNodeWithTag("open:$path").performClick()
        }
        assertEquals(listOf("Notes/Copy.md", "Ontology/core.ttl", "Inventory/TowerX.md"), opened)
    }

    @Test fun tappingAPathDoesNotOpenTheFile() {
        val opened = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onOpen = { opened += it })
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Inventory/TowerX.md"))
        compose.onNodeWithText("Inventory/TowerX.md").performClick()
        compose.onNodeWithText("TowerX.md").performClick()
        assertEquals(emptyList<String>(), opened)
    }

    @Test fun showsTitleAndPathOfEachFile() {
        show(VaultGraphUiState(result = result))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Inventory/TowerX.md"))
        compose.onNodeWithText("TowerX.md").assertIsDisplayed()
        compose.onNodeWithText("Inventory/TowerX.md").assertIsDisplayed()
    }

    @Test fun tripleCountLinkOpensTheInspectorForThatFile() {
        val inspected = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onInspect = { inspected += it })
        for (path in listOf("Ontology/core.ttl", "Inventory/TowerX.md")) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("triples:$path"))
            compose.onNodeWithTag("triples:$path").performClick()
        }
        assertEquals(listOf("Ontology/core.ttl", "Inventory/TowerX.md"), inspected)
    }

    @Test fun failedFileOffersShowTriplesLink() {
        val inspected = mutableListOf<String>()
        show(VaultGraphUiState(result = result), onInspect = { inspected += it })
        scrollTo("Ontology/broken.ttl")
        compose.onNodeWithText("failed").assertIsDisplayed()
        compose.onNodeWithText("Show triples").performClick()
        assertEquals(listOf("Ontology/broken.ttl"), inspected)
    }

    private val triples = TripleInspectResult(
        path = "Notes/Zażółć gęślą #1.md",
        graphIri = "urn:vault:file:Notes/Za%C5%BC%C3%B3%C5%82%C4%87%20g%C4%99%C5%9Bl%C4%85%20%231.md",
        triples = listOf(
            GraphTriple("urn:vault:note:Notes/x", "http://www.w3.org/1999/02/22-rdf-syntax-ns#type", "https://pawelkat.github.io/vault-ontology/ns#Note"),
            GraphTriple("urn:vault:note:Notes/x", "https://pawelkat.github.io/vault-ontology/ns#title", "Zażółć"),
        ),
        elapsedMs = 3.0,
    )

    private fun showInspector(result: TripleInspectResult?, onCopy: (String) -> Unit = {}, onBack: () -> Unit = {}, onOpen: () -> Unit = {}) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface { Column { TripleInspectorView(result?.path ?: "Notes/x.md", result, onBack, onOpen, onCopy) } }
            }
        }
    }

    @Test fun inspectorListsTriplesAndCopiesThemAll() {
        val copied = mutableListOf<String>()
        showInspector(triples, onCopy = { copied += it })
        compose.onNodeWithText("Notes/Zażółć gęślą #1.md").assertIsDisplayed()
        compose.onNodeWithText(triples.graphIri).assertIsDisplayed()
        compose.onNodeWithText("2 triples · 3 ms").assertIsDisplayed()
        compose.onAllNodesWithText("Zażółć", substring = true).fetchSemanticsNodes().isNotEmpty().let { assertTrue(it) }
        compose.onNodeWithText("Copy").performClick()
        assertEquals(listOf(TripleInspector.copyText(triples)), copied)
        assertTrue(copied[0].contains("\"Zażółć\" ."))
    }

    @Test fun inspectorBackAndOpenFile() {
        var back = 0
        var opened = 0
        showInspector(triples, onBack = { back++ }, onOpen = { opened++ })
        compose.onNodeWithContentDescription("Back to graph").performClick()
        compose.onNodeWithText("Open file").performClick()
        assertEquals(1, back)
        assertEquals(1, opened)
    }

    @Test fun inspectorShowsAnError() {
        showInspector(triples.copy(triples = emptyList(), error = "The graph is not loaded yet."))
        compose.onNodeWithText("The graph is not loaded yet.").assertIsDisplayed()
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
        scrollTo("Copy error")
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

    @Test fun inspectorShowsClickableTtlViewAndOpensLinkedNotes() {
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
        val v = "https://pawelkat.github.io/vault-ontology/ns#"
        val s = "urn:vault:note:Notes/foo.md"
        val r = TripleInspectResult(
            path = "Notes/foo.md", graphIri = "urn:vault:file:Notes/foo.md",
            triples = listOf(
                GraphTriple(s, "http://www.w3.org/1999/02/22-rdf-syntax-ns#type", v + "Note"),
                GraphTriple(s, v + "linksTo", "urn:vault:note:Inventory/My%20Tower.md"),
                GraphTriple(s, v + "stableId", "https://pawelkat.github.io/vault-ontology/id/towerx"),
            ),
            elapsedMs = 1.0,
        )
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    Column {
                        TripleInspectorView(
                            r.path, r, {}, null, { copied += it },
                            onOpenNote = { opened += it },
                            onIri = { copied += it },
                        )
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("linksTo", substring = true).fetchSemanticsNodes().isNotEmpty() }
        // Rendered by the existing grouped TTL viewer.
        compose.onNodeWithText("Prefixes").assertExists()
        // The note IRI is not a subject here, so tapping it opens that note (decoded path).
        compose.onNodeWithText("<urn:vault:note:Inventory/My%20Tower.md>").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(6f, height / 2f))
        }
        assertEquals(listOf("Inventory/My Tower.md"), opened)
        // Object texts are weighted to fill their column, so tap near the start of the glyphs.
        // vid:towerx is not a note and not defined here: copied, like the TTL viewer.
        compose.onNodeWithText("vid:towerx").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(6f, height / 2f))
        }
        assertEquals(listOf("https://pawelkat.github.io/vault-ontology/id/towerx"), copied)
        compose.onNodeWithText("vault:Note").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(6f, height / 2f))
        }
        assertEquals("https://pawelkat.github.io/vault-ontology/ns#Note", copied.last())
        // Copy still copies the Turtle text.
        compose.onNodeWithText("Copy").performClick()
        assertEquals(TripleInspector.copyText(r), copied.last())
    }
}
