package com.vaulthome.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vaulthome.app.ask.AskOutcome
import com.vaulthome.app.ask.AskTurn
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression (Pawel, 2026-12-04): tapping any TTL on the graph page returned to the Ask conversation
 * instead of opening the TTL view. The Ask thread must not replace a file opened from the graph.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GraphOpenNavTest {
    @get:Rule val compose = createComposeRule()

    private val vaultTtl = listOf(
        "Ontology/core.ttl",
        "Ontology/devices.ttl",
        "Ontology/doorbell.shacl.ttl",
        "Ontology/doorbell.ttl",
        "Ontology/esp32-instances.ttl",
        "Ontology/esp32.ttl",
        "Ontology/example-providers.ttl",
        "Ontology/inventory.shacl.ttl",
        "Ontology/models.ttl",
        "Ontology/provider-capabilities.shacl.ttl",
        "Ontology/sync-and-models.shacl.ttl",
        "Ontology/sync.ttl",
        "Ontology/workers.ttl",
    )

    private val askTurns = listOf(
        AskTurn("Where is nitro5?", AskOutcome.Nitro("On the desk.", "qwen3", emptyList(), null, host = "TowerX")),
    )

    @Test fun fromAskModeTappingEveryVaultTtlShowsThatFileNotTheAskThread() {
        openEachFileFrom(askMode = true, startOnGraph = false)
    }

    @Test fun fromSearchModeTappingEveryVaultTtlShowsThatFile() {
        openEachFileFrom(askMode = false, startOnGraph = false)
    }

    @Test fun fromAskModeOpeningTheGraphAndTappingAFileShowsTheTtlView() {
        openEachFileFrom(askMode = true, startOnGraph = true, only = listOf("Ontology/esp32.ttl", "Ontology/core.ttl", "Ontology/devices.ttl"))
    }

    private fun openEachFileFrom(askMode: Boolean, startOnGraph: Boolean, only: List<String> = vaultTtl) {
        var showGraph by mutableStateOf(startOnGraph)
        var requested by mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    // Same routing as MainActivity: the graph page replaces Home; tapping a file
                    // hides the graph and sets requestedNote. SearchAskLayout decides whether Ask covers it.
                    if (showGraph) {
                        LazyColumn(Modifier.testTag("graph-list")) {
                            items(vaultTtl, key = { it }) { path ->
                                Text(
                                    path,
                                    modifier = Modifier.fillMaxWidth().testTag("graph-item:$path").clickable {
                                        GraphNav.leaveForFile()
                                        requested = path
                                        showGraph = false
                                    },
                                )
                            }
                        }
                    } else {
                        GraphOpenedFrame(
                            askMode = askMode,
                            askTurns = askTurns,
                            openedPath = requested,
                            body = requested?.let { "@prefix : <#> . :ok true ." } ?: "",
                        )
                    }
                }
            }
        }
        if (!startOnGraph) {
            if (askMode) {
                // Landing: the Ask conversation is on screen (the "previous view 'ask' page").
                compose.onNodeWithText("On the desk.", substring = true).assertIsDisplayed()
            }
            showGraph = true
            compose.waitForIdle()
        }
        for (path in only) {
            if (!showGraph) {
                showGraph = true
                requested = null
                compose.waitForIdle()
            }
            compose.onNodeWithTag("graph-item:$path").assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("ttl-view").assertIsDisplayed()
            compose.onNodeWithTag("opened-path").assertIsDisplayed()
            compose.onNodeWithText(path, substring = true).assertIsDisplayed()
            assertTrue("requested was $requested, expected $path", requested == path)
        }
    }
}

/** Production layout decision + a stand-in for the TTL / note body (NoteScreen content). */
@androidx.compose.runtime.Composable
internal fun GraphOpenedFrame(
    askMode: Boolean,
    askTurns: List<AskTurn>,
    openedPath: String?,
    body: String,
) {
    val showThread = SearchAskLayout.showsAskThread(
        askMode = askMode,
        askVisibleOrBusy = askTurns.any { it.outcome != null },
        viewingOpenedFile = openedPath != null,
    )
    Column {
        if (showThread) {
            AskConversation(turns = askTurns, onOpen = {}, modifier = Modifier.testTag("ask-thread"))
        } else if (openedPath != null) {
            Text(openedPath, modifier = Modifier.testTag("opened-path"))
            TtlNote(source = body, raw = true)
            Text("TTL body", modifier = Modifier.testTag("ttl-view"))
        } else if (askMode) {
            AskConversation(turns = askTurns, onOpen = {})
        } else {
            Text("landing", modifier = Modifier.testTag("landing"))
        }
    }
}
