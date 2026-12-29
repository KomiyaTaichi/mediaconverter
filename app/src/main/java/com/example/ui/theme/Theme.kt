package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.ThemeMode

private val StudioDarkColorScheme = darkColorScheme(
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

private val StudioLightColorScheme = lightColorScheme(
    primary = LightAmber,
    onPrimary = Color.White,
    primaryContainer = LightAmberContainer,
    onPrimaryContainer = LightOnAmberContainer,
    secondary = LightTeal,
    onSecondary = Color.White,
    secondaryContainer = LightTealContainer,
    onSecondaryContainer = LightOnTealContainer,
    tertiary = LightIndigo,
    onTertiary = Color.White,
    background = LightBg,
    onBackground = LightInkPrimary,
    surface = LightSurface,
    onSurface = LightInkPrimary,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = LightInkSecondary,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightBg,
    surfaceContainer = LightSurfaceElevated,
    surfaceContainerHigh = LightSurfaceBright,
    surfaceContainerHighest = LightSurfaceBright,
    outline = LightBorder,
    outlineVariant = LightBorderSubtle,
    error = LightCoral,
    errorContainer = LightCoralContainer,
    onError = Color.White,
    onErrorContainer = LightCoral,
)

private fun ColorScheme.withPureBlackSurfaces(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = PureBlackSurface,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = PureBlackSurfaceLow,
    surfaceContainer = PureBlackSurface,
    surfaceContainerHigh = PureBlackSurfaceHigh,
    surfaceContainerHighest = PureBlackSurfaceHighest,
    outline = PureBlackBorder,
    outlineVariant = PureBlackBorderSubtle,
)

private val StudioShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun resolveIsDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun OpusMixTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    usePureBlackDark: Boolean = false,
    useDynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val isDark = resolveIsDarkTheme(themeMode)
    val context = LocalContext.current
    val canUseDynamic = useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val baseScheme = when {
        canUseDynamic && isDark -> dynamicDarkColorScheme(context)
        canUseDynamic && !isDark -> dynamicLightColorScheme(context)
        isDark -> StudioDarkColorScheme
        else -> StudioLightColorScheme
    }
    val finalScheme = if (isDark && usePureBlackDark) {
        baseScheme.withPureBlackSurfaces()
    } else {
        baseScheme
    }

    MaterialTheme(
        colorScheme = finalScheme,
        typography = StudioTypography,
        shapes = StudioShapes,
        content = content,
    )
}
