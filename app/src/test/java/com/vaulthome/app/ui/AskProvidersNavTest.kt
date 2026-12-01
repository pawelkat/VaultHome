package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.vaulthome.app.ask.AskBadge
import com.vaulthome.app.ask.CapsViewer
import com.vaulthome.app.ask.ProvidersNav
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Regression (Pawel, 2026-11-27 and again 2026-12-01): tapping the Ask providers badge opened the raw caps JSON-LD
 * sheet instead of the provider selection page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AskProvidersNavTest {
    @get:Rule val compose = createComposeRule()

    @Before fun reset() { ProvidersNav.hide(); CapsViewer.hide() }
    @After fun tearDown() { ProvidersNav.hide(); CapsViewer.hide() }

    @Test fun remoteBadgeTapOpensProvidersPageNotCapsJson() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { AskProvidersBadge("Remote · TowerX", Color.White) } }
        }
        compose.onNodeWithContentDescription("Ask providers").performClick()
        compose.waitForIdle()
        assertTrue(ProvidersNav.open.value)
        assertNull(CapsViewer.open.value)
    }

    @Test fun localBadgeTapOpensProvidersPage() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { AskProvidersBadge("Local · on-device", Color.White) } }
        }
        compose.onNodeWithContentDescription("Ask providers").performClick()
        compose.waitForIdle()
        assertTrue(ProvidersNav.open.value)
        assertNull(CapsViewer.open.value)
    }
}

class AskBadgeTapTest {
    @Test fun onTapOnlyOpensProviders() {
        ProvidersNav.hide(); CapsViewer.hide()
        AskBadge.onTap()
        assertTrue(ProvidersNav.open.value)
        assertNull(CapsViewer.open.value)
        ProvidersNav.hide()
    }

    /**
     * Guard against a stale branch bringing the old wiring back: the caps JSON sheet may only be opened from the
     * explicit raw-caps actions on the Providers and Devices pages, never from the Ask badge in SearchOverlay.
     */
    @Test fun capsSheetIsOpenedOnlyFromExplicitRawCapsActions() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val callers = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().contains("CapsViewer.show(") }
            .map { it.name }.sorted().toList()
        assertEquals(listOf("DevicesScreen.kt", "ProvidersScreen.kt"), callers)
        val overlay = root.walkTopDown().first { it.name == "SearchOverlay.kt" }.readText()
        assertTrue(overlay.contains("AskBadge.onTap()"))
    }
}
