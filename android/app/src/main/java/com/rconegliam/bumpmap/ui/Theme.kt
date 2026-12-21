package com.rconegliam.bumpmap.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

// Same greens as the website; roles left out would fall back to Material's default purple.
private val LightColors = lightColorScheme(
    primary = Color(0xFF11634F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5EBE1),
    onPrimaryContainer = Color(0xFF0A4B3B),
    secondary = Color(0xFFE65100),
    secondaryContainer = Color(0xFFD5EBE1),
    onSecondaryContainer = Color(0xFF0A4B3B),
    background = Color(0xFFF2F7F3),
    onBackground = Color(0xFF102C28),
    surface = Color.White,
    onSurface = Color(0xFF102C28),
    surfaceVariant = Color(0xFFE3EDE6),
    onSurfaceVariant = Color(0xFF45605B),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEAF2EC),
    surfaceContainerHighest = Color(0xFFE3EDE6),
    outline = Color(0xFF6F8A80),
    outlineVariant = Color(0xFFCBDBD0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7FD1B5),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF0F5241),
    onPrimaryContainer = Color(0xFFD5EBE1),
    secondary = Color(0xFFFFB74D),
    secondaryContainer = Color(0xFF0F5241),
    onSecondaryContainer = Color(0xFFD5EBE1),
    background = Color(0xFF0E1614),
    onBackground = Color(0xFFDDE7E2),
    surface = Color(0xFF14201D),
    onSurface = Color(0xFFDDE7E2),
    surfaceVariant = Color(0xFF263632),
    onSurfaceVariant = Color(0xFFB4C7C0),
    surfaceContainerLow = Color(0xFF14201D),
    surfaceContainer = Color(0xFF172522),
    surfaceContainerHigh = Color(0xFF1E2D29),
    surfaceContainerHighest = Color(0xFF263632),
    outline = Color(0xFF829A92),
    outlineVariant = Color(0xFF3A4C47),
)

@Composable
fun BumpMapTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}

@Composable
@ReadOnlyComposable
fun currentLocale(): Locale = LocalConfiguration.current.locales[0]
