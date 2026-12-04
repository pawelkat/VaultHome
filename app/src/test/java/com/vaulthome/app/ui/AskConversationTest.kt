package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.vaulthome.app.ask.AskOutcome
import com.vaulthome.app.ask.AskTurn
import com.vaulthome.app.ask.Citation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AskConversationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun listsSeveralTurnsWithAskStyling() {
        val turns = listOf(
            AskTurn("Where is nitro5?", AskOutcome.Nitro("On the desk.", "qwen3", emptyList(), null, host = "TowerX")),
            AskTurn(
                "And the S24?",
                AskOutcome.Local(
                    "In the bag.",
                    com.vaulthome.app.ask.NitroSkip.Disabled,
                    "",
                    listOf(Citation("Inventory/Phones/S24 Ultra.md", "", "phone")),
                    null,
                ),
            ),
        )
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface { AskConversation(turns = turns, onOpen = {}) }
            }
        }
        compose.onNodeWithText("Remote").assertIsDisplayed()
        compose.onNodeWithText("TowerX · qwen3").assertIsDisplayed()
        compose.onNodeWithText("On the desk.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Local").assertIsDisplayed()
        compose.onNodeWithText("On-device").assertIsDisplayed()
        compose.onNodeWithText("In the bag.", substring = true).assertIsDisplayed()
        // Questions are part of the Ask markdown (*Q: ...*).
        compose.onNodeWithText("Where is nitro5?", substring = true).assertIsDisplayed()
        compose.onNodeWithText("And the S24?", substring = true).assertIsDisplayed()
    }
}
