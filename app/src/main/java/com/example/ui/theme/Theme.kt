package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class DocLensAccents(
    val isDark: Boolean,
    val neutral: Color,
    val sage: Color,
    val steelBlue: Color,
    val amber: Color,
    val terracotta: Color,
    val emptyBannerBackground: Color
)

private val LightAccents = DocLensAccents(
    isDark = false,
    neutral = SteelCharcoal,
    sage = SoftSageOk,
    steelBlue = MutedSteelBlue,
    amber = WarmSandAmber,
    terracotta = SoftTerracotta,
    emptyBannerBackground = Color.White
)

private val DarkAccents = DocLensAccents(
    isDark = true,
    neutral = SteelOffWhite,
    sage = Color(0xFF74C6A3),
    steelBlue = Color(0xFF7FAFD0),
    amber = Color(0xFFE3AD5E),
    terracotta = Color(0xFFE07D7B),
    emptyBannerBackground = Color(0xFF010921)
)

val LocalDocLensAccents = staticCompositionLocalOf { LightAccents }

// Light Steel Theme (Default)
private val DocLensLightColorScheme = lightColorScheme(
    primary = SteelCharcoal,
    onPrimary = SteelOffWhite,
    primaryContainer = SteelBorder,
    onPrimaryContainer = SteelCharcoal,
    secondary = SteelBodyText,
    onSecondary = SteelOffWhite,
    secondaryContainer = SteelSurfaceElevated,
    onSecondaryContainer = SteelHeading,
    tertiary = MutedSteelBlue,
    onTertiary = SteelOffWhite,
    background = SteelOffWhite,
    onBackground = SteelCharcoal,
    surface = SteelSurface,
    onSurface = SteelCharcoal,
    surfaceVariant = SteelSurfaceElevated,
    onSurfaceVariant = SteelSecondaryText,
    outline = SteelBorder,
    outlineVariant = SteelSurfaceElevated,
    error = SoftTerracotta,
    onError = SteelOffWhite,
    errorContainer = Color(0xFFF6DCDD),
    onErrorContainer = Color(0xFF6B1E1D)
)

// Light Steel Dark Mode (Cool Charcoal & Slate Grays)
private val DocLensDarkColorScheme = darkColorScheme(
    primary = SteelOffWhite,
    onPrimary = SteelCharcoal,
    primaryContainer = SteelBodyText,
    onPrimaryContainer = SteelOffWhite,
    secondary = SteelMuted,
    onSecondary = SteelCharcoal,
    secondaryContainer = SteelHeading,
    onSecondaryContainer = SteelSurface,
    tertiary = SteelBorder,
    onTertiary = SteelCharcoal,
    background = SteelCharcoal,
    onBackground = SteelOffWhite,
    surface = SteelHeading,
    onSurface = SteelOffWhite,
    surfaceVariant = SteelBodyText,
    onSurfaceVariant = SteelMuted,
    outline = SteelSecondaryText,
    outlineVariant = SteelBodyText,
    error = Color(0xFFE07D7B),
    onError = SteelCharcoal,
    errorContainer = Color(0xFF4A2526),
    onErrorContainer = Color(0xFFF6DCDD)
)

val DocLensShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun DocLensTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DocLensDarkColorScheme else DocLensLightColorScheme
    val accents = if (darkTheme) DarkAccents else LightAccents
    CompositionLocalProvider(LocalDocLensAccents provides accents) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DocLensTypography,
            shapes = DocLensShapes,
            content = content
        )
    }
}
