package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val BrainDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = InkOnAccent,
    primaryContainer = ElectricCyanContainer,
    onPrimaryContainer = ElectricCyan,
    secondary = VioletSemantic,
    onSecondary = InkOnAccent,
    secondaryContainer = VioletContainer,
    onSecondaryContainer = VioletSemantic,
    tertiary = EmeraldSignal,
    onTertiary = InkOnAccent,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = EmeraldSignal,
    background = ObsidianCanvas,
    onBackground = InkPrimary,
    surface = ObsidianSurface,
    onSurface = InkPrimary,
    surfaceVariant = ObsidianSurfaceElevated,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceElevated,
    surfaceContainerHigh = ObsidianSurfaceHighest,
    surfaceContainerHighest = ObsidianSurfaceHighest,
    outline = ObsidianBorder,
    outlineVariant = ObsidianBorderSubtle,
    error = CrimsonAlert,
    onError = InkPrimary,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonAlert
)

val BrainShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

@Composable
fun BrainTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = BrainDarkColorScheme,
        typography = BrainTypography,
        shapes = BrainShapes,
        content = content
    )
}
