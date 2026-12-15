package com.waink.irl.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.waink.irl.R
import com.waink.irl.domain.model.RarityTier

val AntonDisplayFont = FontFamily(
    Font(R.font.anton_regular, FontWeight.Normal)
)

object HudColors {
    val Obsidian = Color(0xFF090C11)
    val SurfaceDark = Color(0xFF111622)
    val SurfaceElevated = Color(0xFF1A2233)
    val GlassBackdrop = Color(0xD90B0F17)
    val HairlineBorder = Color(0xFF28354D)
    val TextPrimary = Color(0xFFF3F6FC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    // High-contrast neon HUD accents
    val CashEmerald = Color(0xFF39FF88)
    val AmberGold = Color(0xFFFFB800)
    val ElectricCyan = Color(0xFF00E5FF)
    val NeonMagenta = Color(0xFFFF2E93)
    val StreetSteel = Color(0xFFD0DCEB)
    val AlertCrimson = Color(0xFFFF455E)
}

fun rarityAccentColor(rarityTier: RarityTier): Color = when (rarityTier) {
    RarityTier.COMMON -> HudColors.StreetSteel
    RarityTier.UNCOMMON -> HudColors.ElectricCyan
    RarityTier.RARE -> HudColors.CashEmerald
    RarityTier.EXOTIC -> HudColors.AmberGold
    RarityTier.LEGENDARY -> HudColors.NeonMagenta
}

private val WainkDarkColorScheme = darkColorScheme(
    primary = HudColors.CashEmerald,
    onPrimary = HudColors.Obsidian,
    secondary = HudColors.ElectricCyan,
    onSecondary = HudColors.Obsidian,
    tertiary = HudColors.AmberGold,
    onTertiary = HudColors.Obsidian,
    background = HudColors.Obsidian,
    onBackground = HudColors.TextPrimary,
    surface = HudColors.SurfaceDark,
    onSurface = HudColors.TextPrimary,
    surfaceVariant = HudColors.SurfaceElevated,
    onSurfaceVariant = HudColors.TextSecondary,
    outline = HudColors.HairlineBorder,
    error = HudColors.AlertCrimson,
    onError = Color.White
)

private val WainkTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = AntonDisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = 0.6.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = AntonDisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 27.sp,
        lineHeight = 31.sp,
        letterSpacing = 0.5.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = AntonDisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.6.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.4.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 1.0.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 1.2.sp
    )
)

@Composable
fun WainkIrlTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = WainkDarkColorScheme,
        typography = WainkTypography,
        content = content
    )
}
