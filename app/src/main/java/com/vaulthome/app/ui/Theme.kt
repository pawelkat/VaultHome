package com.vaulthome.app.ui

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val Black = Color(0xFF000000)
internal val Ink = Color(0xFFE6E6E6)
internal val Muted = Color(0xFF8A8A8A)

/** Status colours on the dark theme: running / online / healthy, and errors / failures / problem offline states. */
internal val StatusGreen = Color(0xFF5CC489)
internal val StatusRed = Color(0xFFE57373)

/** The one place a [com.vaulthome.app.devices.StatusTone] becomes a colour. */
internal fun toneColor(tone: com.vaulthome.app.devices.StatusTone): Color = when (tone) {
    com.vaulthome.app.devices.StatusTone.Good -> StatusGreen
    com.vaulthome.app.devices.StatusTone.Bad -> StatusRed
    com.vaulthome.app.devices.StatusTone.Neutral -> Muted
}

private val Scheme = darkColorScheme(
    primary = Color(0xFFC8C8C8),
    onPrimary = Black,
    background = Black,
    onBackground = Ink,
    surface = Black,
    onSurface = Ink,
    surfaceVariant = Color(0xFF1A1A1A),
    onSurfaceVariant = Muted,
    outline = Color(0xFF333333),
)

@Composable
fun VaultHomeTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Black.toArgb()
            window.navigationBarColor = Black.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
        }
    }
    MaterialTheme(colorScheme = Scheme, content = content)
}
