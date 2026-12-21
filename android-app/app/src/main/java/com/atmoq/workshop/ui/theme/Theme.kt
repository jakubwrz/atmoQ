package com.atmoq.workshop.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.atmoq.workshop.model.SafetyLevel

object AtmoColors {
    val CanvasWhite = Color(0xFFFFFFFF)
    val PureWhite = Color(0xFFFFFFFF)

    val Obsidian = Color(0xFF111114)
    val TextPrimary = Color(0xFF111114)
    val TextSecondary = Color(0xFF5C5C66)
    val TextMuted = Color(0xFF8E8E93)

    val SafeGreen = Color(0xFF16A34A)
    val ModerateBlue = Color(0xFF007AFF)
    val WarningOrange = Color(0xFFFF9500)
    val HazardRed = Color(0xFFFF3B30)

    val Hairline = Color(0x14111114)

    fun accentFor(level: SafetyLevel): Color = when (level) {
        SafetyLevel.OPTIMAL -> SafeGreen
        SafetyLevel.MODERATE -> ModerateBlue
        SafetyLevel.WARNING -> WarningOrange
        SafetyLevel.DANGER -> HazardRed
    }
}

private val AtmoLightScheme = lightColorScheme(
    primary = AtmoColors.Obsidian,
    secondary = AtmoColors.SafeGreen,
    tertiary = AtmoColors.ModerateBlue,
    background = AtmoColors.CanvasWhite,
    surface = AtmoColors.PureWhite,
    error = AtmoColors.HazardRed,
    onPrimary = Color.White,
    onBackground = AtmoColors.TextPrimary,
    onSurface = AtmoColors.TextPrimary
)

private val AtmoTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 40.sp,
        letterSpacing = (-1.2).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun AtmoQTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AtmoLightScheme,
        typography = AtmoTypography,
        content = content
    )
}
