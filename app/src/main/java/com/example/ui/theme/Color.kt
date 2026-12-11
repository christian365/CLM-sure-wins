package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Dark Calm Blue Neon Palette
val DarkBackground = Color(0xFF060E1C)
val DarkSurface = Color(0xFF0A1529)
val DarkSurfaceVariant = Color(0xFF10213D)
val DarkSurfaceElevated = Color(0xFF162C50)
val DarkPrimaryCyan = Color(0xFF00E5FF)
val DarkOnPrimary = Color(0xFF002029)
val DarkPrimaryContainer = Color(0xFF00475A)
val DarkOnPrimaryContainer = Color(0xFFB3F4FF)
val DarkSecondaryBlue = Color(0xFF3B82F6)
val DarkOnSecondary = Color(0xFFFFFFFF)
val DarkSecondaryContainer = Color(0xFF153466)
val DarkOnSecondaryContainer = Color(0xFFD6E5FF)
val DarkTertiaryAqua = Color(0xFF38BDF8)
val DarkOnBackground = Color(0xFFEAF3FF)
val DarkOnSurface = Color(0xFFEAF3FF)
val DarkOnSurfaceVariant = Color(0xFF9BB4D4)
val DarkOutline = Color(0xFF1D3B66)
val DarkError = Color(0xFFFF6B81)

// Light Calm Blue Neon Palette
val LightBackground = Color(0xFFF3F8FE)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFE5EFFA)
val LightSurfaceElevated = Color(0xFFD9E8F7)
val LightPrimaryBlue = Color(0xFF0066CC)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFCFE8FF)
val LightOnPrimaryContainer = Color(0xFF001C3B)
val LightSecondaryTeal = Color(0xFF008AA8)
val LightOnSecondary = Color(0xFFFFFFFF)
val LightSecondaryContainer = Color(0xFFC8F3FF)
val LightOnSecondaryContainer = Color(0xFF002833)
val LightTertiaryBlue = Color(0xFF2563EB)
val LightOnBackground = Color(0xFF0A182E)
val LightOnSurface = Color(0xFF0A182E)
val LightOnSurfaceVariant = Color(0xFF476080)
val LightOutline = Color(0xFFB5CDE6)
val LightError = Color(0xFFD32F2F)

@Immutable
data class NeonPalette(
    val neonGlow: Color,
    val neonGlowSoft: Color,
    val cardBorder: Color,
    val scoreBadgeBg: Color,
    val scoreBadgeText: Color,
    val highConfidence: Color,
    val mediumConfidence: Color,
    val vipAccent: Color,
    val vipSurface: Color,
    val heroScrimStart: Color,
    val heroScrimEnd: Color,
)

val DarkNeonPalette = NeonPalette(
    neonGlow = Color(0xFF00E5FF),
    neonGlowSoft = Color(0xFF00E5FF).copy(alpha = 0.16f),
    cardBorder = Color(0xFF1E4373),
    scoreBadgeBg = Color(0xFF003B4D),
    scoreBadgeText = Color(0xFF00E5FF),
    highConfidence = Color(0xFF00E6B8),
    mediumConfidence = Color(0xFF38BDF8),
    vipAccent = Color(0xFF38BDF8),
    vipSurface = Color(0xFF0F2445),
    heroScrimStart = Color(0xEE060E1C),
    heroScrimEnd = Color(0x880A1529),
)

val LightNeonPalette = NeonPalette(
    neonGlow = Color(0xFF0099E6),
    neonGlowSoft = Color(0xFF0099E6).copy(alpha = 0.12f),
    cardBorder = Color(0xFFB8D4F0),
    scoreBadgeBg = Color(0xFFD8F3FF),
    scoreBadgeText = Color(0xFF005C99),
    highConfidence = Color(0xFF008F72),
    mediumConfidence = Color(0xFF0284C7),
    vipAccent = Color(0xFF0066CC),
    vipSurface = Color(0xFFEAF4FF),
    heroScrimStart = Color(0xEE081830),
    heroScrimEnd = Color(0x770D284D),
)

val LocalNeonPalette = staticCompositionLocalOf { DarkNeonPalette }
