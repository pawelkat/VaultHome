package com.vaulthome.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression (Pawel, graph page): only the first opened file (core.ttl) appeared in the TTL view.
 * HomeScreen is kept in one SaveableStateProvider and NoteScreen shares a composition slot with
 * the daily note, so rememberSaveable without a path-specific key restored the first file's stack.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NoteStackRestoreTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openingSeveralDifferentFilesShowsEachFileNotTheFirst() {
        var screen by mutableStateOf("list")
        var requested by mutableStateOf<String?>(null)
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            if (screen == "list") {
                Text("list")
            } else {
                // Same pattern as MainActivity / HomeScreen: unmount, then remount "home" with a new path.
                holder.SaveableStateProvider("home") {
                    val stack = rememberNoteStack(requested!!)
                    Text("showing:${stack.value.last()}", modifier = Modifier.testTag("path"))
                }
            }
        }
        val files = listOf("Ontology/core.ttl", "Ontology/devices.ttl", "Ontology/esp32.ttl")
        for (path in files) {
            requested = path
            screen = "note"
            compose.waitForIdle()
            compose.onNodeWithTag("path").assertTextEquals("showing:$path")
            screen = "list"
            compose.waitForIdle()
        }
        // Re-open the first file after visiting the others; it must still be itself, not a later one.
        requested = files[0]
        screen = "note"
        compose.waitForIdle()
        compose.onNodeWithTag("path").assertTextEquals("showing:${files[0]}")
    }
}
