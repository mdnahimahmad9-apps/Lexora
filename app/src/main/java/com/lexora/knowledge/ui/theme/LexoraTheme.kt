package com.lexora.knowledge.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object LexoraColors {
    val Ink = Color(0xFF070A12)
    val InkSoft = Color(0xFF0B1022)
    val Card = Color(0xFF10162B)
    val CardHigh = Color(0xFF151D38)
    val Border = Color(0x24FFFFFF)
    val BorderStrong = Color(0x40FFFFFF)

    val Indigo = Color(0xFF7C6CFF)
    val Violet = Color(0xFFA78BFA)
    val Cyan = Color(0xFF22D3EE)
    val Teal = Color(0xFF2DD4BF)
    val Mint = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Rose = Color(0xFFFB7185)
    val Pink = Color(0xFFF472B6)

    val TextPrimary = Color(0xFFF4F7FF)
    val TextSecondary = Color(0xFF9BA6C6)
    val TextMuted = Color(0xFF6B7699)
}

val LexoraGradient = listOf(LexoraColors.Indigo, LexoraColors.Cyan)
val LexoraGradientWarm = listOf(LexoraColors.Pink, LexoraColors.Amber)
val LexoraGradientCool = listOf(LexoraColors.Teal, LexoraColors.Indigo)

private val scheme = darkColorScheme(
    primary = LexoraColors.Indigo,
    onPrimary = Color.White,
    secondary = LexoraColors.Cyan,
    onSecondary = LexoraColors.Ink,
    tertiary = LexoraColors.Mint,
    background = LexoraColors.Ink,
    onBackground = LexoraColors.TextPrimary,
    surface = LexoraColors.Card,
    onSurface = LexoraColors.TextPrimary,
    surfaceVariant = LexoraColors.CardHigh,
    onSurfaceVariant = LexoraColors.TextSecondary,
    outline = LexoraColors.Border
)

private val typography = Typography(
    displayLarge = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
)

@Composable
fun LexoraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = typography,
        content = content
    )
}
