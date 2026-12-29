package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val StudioColorScheme = darkColorScheme(
    primary = SignalAmber,
    onPrimary = OnSignalAmber,
    primaryContainer = SignalAmberContainer,
    onPrimaryContainer = SignalAmberSoft,
    secondary = StudioTeal,
    onSecondary = OnStudioTeal,
    secondaryContainer = StudioTealContainer,
    onSecondaryContainer = StudioTeal,
    tertiary = StudioIndigo,
    onTertiary = StudioBg,
    background = StudioBg,
    onBackground = InkPrimary,
    surface = StudioSurface,
    onSurface = InkPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = StudioBg,
    surfaceContainerLow = StudioSurface,
    surfaceContainer = StudioSurfaceElevated,
    surfaceContainerHigh = StudioSurfaceBright,
    surfaceContainerHighest = StudioSurfaceBright,
    outline = StudioBorder,
    outlineVariant = StudioBorderSubtle,
    error = StudioCoral,
    errorContainer = StudioCoralContainer,
    onError = StudioBg,
    onErrorContainer = StudioCoral,
)

private val StudioShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun OpusMixTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = StudioColorScheme,
        typography = StudioTypography,
        shapes = StudioShapes,
        content = content,
    )
}
