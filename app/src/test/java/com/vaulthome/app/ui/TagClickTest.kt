package com.vaulthome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vaulthome.app.markdown.LocalTagClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagClickTest {
    @get:Rule val compose = createComposeRule()

    @Test fun frontmatterTagChipOpensTagFilter() {
        val clicked = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalTagClick provides { tag: String -> clicked += tag }) {
                    RenderedNote("---\ntags: [journal]\n---\nBody", onLink = {})
                }
            }
        }
        compose.onNodeWithText("#journal").performClick()
        assertEquals(listOf("journal"), clicked)
    }
}
