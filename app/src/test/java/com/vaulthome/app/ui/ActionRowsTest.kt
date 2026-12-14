package com.vaulthome.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.Dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression: a long caps source line in a Row, or several Settings buttons, used to squeeze the
 * trailing caps action / "Defaults" label so each character wrapped onto its own line.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ActionRowsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rawCapsStaysOneLineWhenTheSourceLineIsLong() {
        var clicks = 0
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    Box(Modifier.width(240.dp)) {
                        DeviceCapsActionRow(
                            capsLine = "live Zenoh key vault/caps/nitro5 · caps Zenoh · 12s ago",
                            onShowCaps = { clicks++ },
                        )
                    }
                }
            }
        }
        // Since the collapsible Devices cards, "raw caps" is an icon button described as "Raw caps".
        val icon = compose.onNodeWithContentDescription("Raw caps")
        icon.assertIsDisplayed().performClick()
        assertAtMostOneLine(heightOf(icon), 40.dp, "Raw caps")
        compose.onNodeWithText("raw caps").assertDoesNotExist()
        compose.waitForIdle()
        assertEquals(1, clicks)
    }

    @Test fun defaultsButtonStaysOneLineInACrowdedActionRow() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    Box(Modifier.width(280.dp)) {
                        ActionButtonRow {
                            OutlinedButton(onClick = {}) { SingleLineButtonText("Save & restart") }
                            OutlinedButton(onClick = {}) { SingleLineButtonText("Catch up now") }
                            OutlinedButton(onClick = {}) { SingleLineButtonText("Defaults") }
                        }
                    }
                }
            }
        }
        listOf("Defaults", "Save & restart", "Catch up now").forEach { label ->
            compose.onNodeWithText(label).assertIsDisplayed()
            assertAtMostOneLine(heightOf(compose.onNodeWithText(label)), 56.dp, label)
        }
    }

    private fun heightOf(node: androidx.compose.ui.test.SemanticsNodeInteraction): Dp {
        val b = node.getUnclippedBoundsInRoot()
        return b.bottom - b.top
    }

    private fun assertAtMostOneLine(height: Dp, max: Dp, label: String) {
        assertTrue("$label height $height exceeds $max (vertical wrap?)", height <= max)
    }
}
