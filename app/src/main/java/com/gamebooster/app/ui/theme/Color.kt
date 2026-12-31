package com.gamebooster.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// GameBooster palette (gaming aesthetic)
val NeonGreen = Color(0xFF00E5A0)
val NeonCyan = Color(0xFF00B8D4)
val NeonRed = Color(0xFFFF5252)
val NeonAmber = Color(0xFFFFC400)
val DarkBg = Color(0xFF0A0A0A)
val DarkSurface = Color(0xFF121212)
val DarkCard = Color(0xFF1A1D21)
val DarkCardAlt = Color(0xFF22262B)
val TextDim = Color(0xFF9AA0A6)
val BorderDim = Color(0xFF2A2F35)

val DarkColorScheme = darkColorScheme(
    primary = NeonGreen,
    secondary = NeonCyan,
    tertiary = NeonRed,
    background = DarkBg,
    surface = DarkSurface,
    surfaceVariant = DarkCardAlt,
    onPrimary = Color(0xFF000000),
    onSecondary = Color(0xFF000000),
    onBackground = Color(0xFFF1F3F4),
    onSurface = Color(0xFFF1F3F4),
    onSurfaceVariant = TextDim,
    outline = BorderDim,
    outlineVariant = Color(0xFF202428),
    error = NeonRed,
    onError = Color(0xFF000000),
    primaryContainer = Color(0xFF003D2B),
    onPrimaryContainer = NeonGreen,
    secondaryContainer = Color(0xFF00323C),
    onSecondaryContainer = NeonCyan,
    tertiaryContainer = Color(0xFF4A1515),
    onTertiaryContainer = NeonRed,
)

val LightColorScheme = lightColorScheme(
    primary = Color(0xFF008A5A),
    secondary = Color(0xFF008A9E),
    tertiary = Color(0xFFC62828),
    background = Color(0xFFF7F8FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFECEFF1),
    onPrimary = Color(0xFFFFFFFF),
    onSecondary = Color(0xFFFFFFFF),
    onBackground = Color(0xFF101214),
    onSurface = Color(0xFF101214),
    onSurfaceVariant = Color(0xFF44494F),
    outline = Color(0xFFCCD1D6),
    outlineVariant = Color(0xFFDDE1E5),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
)
