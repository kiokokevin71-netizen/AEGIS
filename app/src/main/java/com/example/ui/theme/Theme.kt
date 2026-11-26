package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val AegisDarkColorScheme = darkColorScheme(
    primary = AegisCyan,
    onPrimary = AegisBackground,
    primaryContainer = AegisPanelElevated,
    onPrimaryContainer = AegisCyan,
    secondary = AegisIceBlue,
    onSecondary = AegisBackground,
    secondaryContainer = AegisPanel,
    onSecondaryContainer = AegisTextPrimary,
    tertiary = AegisGold,
    onTertiary = AegisBackground,
    background = AegisBackground,
    onBackground = AegisTextPrimary,
    surface = AegisSurfaceDark,
    onSurface = AegisTextPrimary,
    surfaceVariant = AegisPanel,
    onSurfaceVariant = AegisTextSecondary,
    outline = AegisBorderSubtle,
    outlineVariant = AegisBorderGlow,
    error = AegisCrimson,
    onError = AegisTextPrimary
)

val AegisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun AegisTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AegisDarkColorScheme,
        typography = AegisTypography,
        shapes = AegisShapes,
        content = content
    )
}
