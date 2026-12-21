package com.pdfixer.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.pdfixer.app.domain.model.ThemeMode

/**
 * Material 3 color schemes for PDFixer: blacks, grays, blues, and cyan.
 * Dark is the default. The theme follows the saved choice: dark, light, or system.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF4DD0E1),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF0B4A54),
    onPrimaryContainer = Color(0xFFB2EBF2),
    secondary = Color(0xFF8AB4F8),
    onSecondary = Color(0xFF0B2A4A),
    secondaryContainer = Color(0xFF1B3A5C),
    onSecondaryContainer = Color(0xFFD2E3FC),
    tertiary = Color(0xFF9FB3C8),
    onTertiary = Color(0xFF102030),
    tertiaryContainer = Color(0xFF27394D),
    onTertiaryContainer = Color(0xFFD6E4F0),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF07090D),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF0B0F15),
    onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF1A222E),
    onSurfaceVariant = Color(0xFFA9B4C4),
    outline = Color(0xFF4A5666),
    outlineVariant = Color(0xFF232D3A),
    surfaceContainerLowest = Color(0xFF05070A),
    surfaceContainerLow = Color(0xFF0F141B),
    surfaceContainer = Color(0xFF131922),
    surfaceContainerHigh = Color(0xFF1A222D),
    surfaceContainerHighest = Color(0xFF222B38),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFFE6EAF0),
    inverseOnSurface = Color(0xFF11161D),
    inversePrimary = Color(0xFF00707F),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF00707F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB8ECF5),
    onPrimaryContainer = Color(0xFF00272D),
    secondary = Color(0xFF2B5EA7),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD3E3FF),
    onSecondaryContainer = Color(0xFF001B3D),
    tertiary = Color(0xFF4A5A70),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD6E4F0),
    onTertiaryContainer = Color(0xFF152435),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF0E1319),
    surface = Color(0xFFF7F9FC),
    onSurface = Color(0xFF0E1319),
    surfaceVariant = Color(0xFFDDE4EE),
    onSurfaceVariant = Color(0xFF3E4A5A),
    outline = Color(0xFF6A7788),
    outlineVariant = Color(0xFFC3CCD9),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4F9),
    surfaceContainer = Color(0xFFEBEFF5),
    surfaceContainerHigh = Color(0xFFE5EAF1),
    surfaceContainerHighest = Color(0xFFDFE5ED),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFF1A222E),
    inverseOnSurface = Color(0xFFE6EAF0),
    inversePrimary = Color(0xFF4DD0E1),
)

@Composable
fun PDFixerTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
