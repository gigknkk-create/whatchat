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
    primary = WhatChatPrimaryDark,
    onPrimary = OnWhatChatPrimaryDark,
    primaryContainer = WhatChatPrimaryContainerDark,
    onPrimaryContainer = OnWhatChatPrimaryContainerDark,
    secondary = WhatChatAccentTealDark,
    onSecondary = OnWhatChatPrimaryDark,
    secondaryContainer = WhatChatPrimaryContainerDark,
    onSecondaryContainer = OnWhatChatPrimaryContainerDark,
    tertiary = WhatChatAccentTealDark,
    onTertiary = OnWhatChatPrimaryDark,
    tertiaryContainer = SurfaceContainerDark,
    onTertiaryContainer = OnSurfaceDark,
    error = ErrorCrimson,
    onError = OnWhatChatPrimaryLight,
    errorContainer = ErrorCrimson.copy(alpha = 0.2f),
    onErrorContainer = ErrorCrimson,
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
    primary = WhatChatPrimaryLight,
    onPrimary = OnWhatChatPrimaryLight,
    primaryContainer = WhatChatPrimaryContainerLight,
    onPrimaryContainer = OnWhatChatPrimaryContainerLight,
    secondary = WhatChatAccentTealLight,
    onSecondary = OnWhatChatPrimaryLight,
    secondaryContainer = WhatChatPrimaryContainerLight,
    onSecondaryContainer = OnWhatChatPrimaryContainerLight,
    tertiary = WhatChatAccentTealLight,
    onTertiary = OnWhatChatPrimaryLight,
    tertiaryContainer = SurfaceContainerLight,
    onTertiaryContainer = OnSurfaceLight,
    error = ErrorCrimson,
    onError = OnWhatChatPrimaryLight,
    errorContainer = ErrorCrimson.copy(alpha = 0.12f),
    onErrorContainer = ErrorCrimson,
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
