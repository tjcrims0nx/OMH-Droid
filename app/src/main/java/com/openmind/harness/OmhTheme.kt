package com.openmind.harness

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// OMH theme — black and neon-purple exclusively (harness OpenUI theme).
// No blue accents, no other colors.
val OmhBackground = Color(0xFF050505)
val OmhSurface = Color(0xFF100B16)
val OmhSurfaceVariant = Color(0xFF30203D)
val OmhAccent = Color(0xFFBF00FF)
val OmhAccentLight = Color(0xFFE0AAFF)
val OmhBorder = Color(0xFF654078)
val OmhText = Color(0xFFF5F2FF)
val OmhMuted = Color(0xFFC7A8DC)

private val OmhColorScheme = darkColorScheme(
    primary = OmhAccent,
    onPrimary = OmhBackground,
    secondary = OmhAccentLight,
    onSecondary = OmhBackground,
    background = OmhBackground,
    onBackground = OmhText,
    surface = OmhSurface,
    onSurface = OmhText,
    surfaceVariant = OmhSurfaceVariant,
    onSurfaceVariant = OmhMuted,
    outline = OmhBorder,
    outlineVariant = OmhBorder
)

@Composable
fun OmhTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = OmhColorScheme, content = content)
}
