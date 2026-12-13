package com.vaulthome.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression: with the coding agent selected, the long "Agent · <worker> · <status>" badge pushed the Graph, Devices
 * and Settings icons off the right edge of a Galaxy S24 Ultra (412dp wide, 16dp padding each side = 380dp row).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp")
class TopBarRowTest {
    @get:Rule val compose = createComposeRule()

    private fun setBar(label: String) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    Box(Modifier.width(380.dp)) {
                        TopBarRow(askSwitch = { m -> CompactAskSwitchContent(askMode = true, badge = label to Color(0xFFF2A93B), modifier = m) {} }) {
                            IconButton(onClick = {}, modifier = Modifier.size(32.dp)) { Icon(Icons.Filled.Add, contentDescription = "New session") }
                            IconButton(onClick = {}) { Icon(Icons.Filled.Refresh, contentDescription = "Reindex vault") }
                            GraphAction()
                            DevicesAction()
                            SettingsAction {}
                        }
                    }
                }
            }
        }
    }

    private fun assertInside(description: String) {
        val node = compose.onNodeWithContentDescription(description).assertIsDisplayed()
        val b = node.getUnclippedBoundsInRoot()
        assertTrue("$description right edge ${b.right} must be within 380dp", b.right <= 380.dp)
        assertTrue("$description must have its full width, got ${b.right - b.left}", b.right - b.left >= 32.dp)
    }

    @Test fun actionsStayOnScreenWithALongAgentLabel() {
        setBar("Agent · TowerX Strands coding agent on the big tower box · towerx-coding-agent · Busy")
        listOf("Settings", "Devices", "TTL graph", "Reindex vault", "New session").forEach(::assertInside)
        val badge = compose.onNodeWithContentDescription("Ask providers").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("badge is squeezed, not the icons", badge.right <= compose.onNodeWithContentDescription("Ask mode").getUnclippedBoundsInRoot().left)
    }

    @Test fun shortLabelsAreUnchanged() {
        setBar("Local")
        listOf("Settings", "Devices", "TTL graph").forEach(::assertInside)
    }
}
