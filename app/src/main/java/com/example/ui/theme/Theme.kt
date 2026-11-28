package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = SignalCobaltDark,
    onPrimary = OnSignalCobaltDark,
    primaryContainer = SignalCobaltContainerDark,
    onPrimaryContainer = OnSignalCobaltContainerDark,
    secondary = CipherEmeraldDark,
    onSecondary = OnCipherEmeraldDark,
    secondaryContainer = CipherEmeraldContainerDark,
    onSecondaryContainer = OnCipherEmeraldContainerDark,
    tertiary = SlateAccentDark,
    onTertiary = OnSlateAccentDark,
    tertiaryContainer = SlateAccentContainerDark,
    onTertiaryContainer = OnSlateAccentContainerDark,
    error = ErrorCrimsonDark,
    onError = OnErrorCrimsonDark,
    errorContainer = ErrorCrimsonContainerDark,
    onErrorContainer = OnErrorCrimsonContainerDark,
    background = BackgroundDark,
    onBackground = OnBackgroundDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    surfaceContainerLow = SurfaceContainerLowDark,
    surfaceContainer = SurfaceContainerDark,
    surfaceContainerHigh = SurfaceContainerHighDark,
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark
)

private val LightColorScheme = lightColorScheme(
    primary = SignalCobaltLight,
    onPrimary = OnSignalCobaltLight,
    primaryContainer = SignalCobaltContainerLight,
    onPrimaryContainer = OnSignalCobaltContainerLight,
    secondary = CipherEmeraldLight,
    onSecondary = OnCipherEmeraldLight,
    secondaryContainer = CipherEmeraldContainerLight,
    onSecondaryContainer = OnCipherEmeraldContainerLight,
    tertiary = SlateAccentLight,
    onTertiary = OnSlateAccentLight,
    tertiaryContainer = SlateAccentContainerLight,
    onTertiaryContainer = OnSlateAccentContainerLight,
    error = ErrorCrimsonLight,
    onError = OnErrorCrimsonLight,
    errorContainer = ErrorCrimsonContainerLight,
    onErrorContainer = OnErrorCrimsonContainerLight,
    background = BackgroundLight,
    onBackground = OnBackgroundLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    surfaceContainerLow = SurfaceContainerLowLight,
    surfaceContainer = SurfaceContainerLight,
    surfaceContainerHigh = SurfaceContainerHighLight,
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight
)

val SecureChatShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun SecureChatTheme(
    themeMode: String = "SYSTEM",
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        "DARK" -> true
        "LIGHT" -> false
        else -> isSystemInDarkTheme()
    }
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SecureChatTypography,
        shapes = SecureChatShapes,
        content = content
    )
}
