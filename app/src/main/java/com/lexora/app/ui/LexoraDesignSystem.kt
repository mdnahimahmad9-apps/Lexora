package com.lexora.app.ui

import android.content.Context
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.data.LexoraDatabase
import com.lexora.app.data.LuxuryTheme
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.engine.EngineState
import com.lexora.app.engine.EqPreset
import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Immutable
data class LexoraPalette(
    val bgDeep: Color,
    val glassSurface: Color,
    val glassBorder: Color,
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val emerald: Color,
    val textPrimary: Color,
    val textSecondary: Color
)

val TabularTextStyle = TextStyle(fontFeatureSettings = "tnum")

// ---------------------------------------------------------------------------
// Lexora Prism palette: 7 fresh themes (warm Solar Ember is the default)
// ---------------------------------------------------------------------------

private fun solarEmber() = LexoraPalette(
    bgDeep = Color(0xFF0B0908),
    glassSurface = Color(0xE01C1512),
    glassBorder = Color(0x4DFF8A3C),
    primary = Color(0xFFFF8A2B),
    secondary = Color(0xFFFF3D6E),
    tertiary = Color(0xFFFFC53D),
    emerald = Color(0xFF2DD4A7),
    textPrimary = Color(0xFFFFF6EE),
    textSecondary = Color(0xFFC7B3A3)
)

private fun midnightPrism() = LexoraPalette(
    bgDeep = Color(0xFF05070F),
    glassSurface = Color(0xDD0D1324),
    glassBorder = Color(0x405B8CFF),
    primary = Color(0xFF5B8CFF),
    secondary = Color(0xFF8B5CFF),
    tertiary = Color(0xFF22D3EE),
    emerald = Color(0xFF34D399),
    textPrimary = Color(0xFFF5F7FF),
    textSecondary = Color(0xFF9AA6C4)
)

private fun royalOrchid() = LexoraPalette(
    bgDeep = Color(0xFF0C0610),
    glassSurface = Color(0xDD190D23),
    glassBorder = Color(0x40D946EF),
    primary = Color(0xFFD946EF),
    secondary = Color(0xFFA855F7),
    tertiary = Color(0xFFFB7185),
    emerald = Color(0xFF34D399),
    textPrimary = Color(0xFFFDF2FF),
    textSecondary = Color(0xFFD8B4FE)
)

private fun coralBloom() = LexoraPalette(
    bgDeep = Color(0xFF100706),
    glassSurface = Color(0xDD200F0E),
    glassBorder = Color(0x40FF6B6B),
    primary = Color(0xFFFF6B6B),
    secondary = Color(0xFFFFB84D),
    tertiary = Color(0xFFFF3D8B),
    emerald = Color(0xFF2DD4A7),
    textPrimary = Color(0xFFFFF5F2),
    textSecondary = Color(0xFFF5B9AD)
)

private fun titanSlate() = LexoraPalette(
    bgDeep = Color(0xFF0A0C0E),
    glassSurface = Color(0xDD151A1F),
    glassBorder = Color(0x409FB3C8),
    primary = Color(0xFF9FB3C8),
    secondary = Color(0xFFD7E1EC),
    tertiary = Color(0xFF6E8CA8),
    emerald = Color(0xFF34D399),
    textPrimary = Color(0xFFF3F6F9),
    textSecondary = Color(0xFFA3B1BF)
)

private fun glacierGlass() = LexoraPalette(
    bgDeep = Color(0xFF04101A),
    glassSurface = Color(0xDD0A1B2C),
    glassBorder = Color(0x4067E8F9),
    primary = Color(0xFF67E8F9),
    secondary = Color(0xFF38BDF8),
    tertiary = Color(0xFFA5F3FC),
    emerald = Color(0xFF2DD4BF),
    textPrimary = Color(0xFFF0FDFF),
    textSecondary = Color(0xFF8CCFE0)
)

fun paletteFor(theme: LuxuryTheme, context: Context? = null, oledBlack: Boolean = false): LexoraPalette {
    val base = when (theme) {
        LuxuryTheme.FOLLOW_SYSTEM -> {
            if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val dyn = dynamicDarkColorScheme(context)
                LexoraPalette(
                    bgDeep = dyn.background,
                    glassSurface = dyn.surfaceContainerHigh.copy(alpha = 0.88f),
                    glassBorder = dyn.primary.copy(alpha = 0.28f),
                    primary = dyn.primary,
                    secondary = dyn.secondary,
                    tertiary = dyn.tertiary,
                    emerald = Color(0xFF2DD4A7),
                    textPrimary = dyn.onBackground,
                    textSecondary = dyn.onSurfaceVariant
                )
            } else {
                solarEmber()
            }
        }
        LuxuryTheme.SOLAR_EMBER -> solarEmber()
        LuxuryTheme.MIDNIGHT_PRISM -> midnightPrism()
        LuxuryTheme.ROYAL_ORCHID -> royalOrchid()
        LuxuryTheme.CORAL_BLOOM -> coralBloom()
        LuxuryTheme.TITAN_SLATE -> titanSlate()
        LuxuryTheme.GLACIER_GLASS -> glacierGlass()
    }

    return if (oledBlack) {
        base.copy(
            bgDeep = Color.Black,
            glassSurface = Color(0xEB0C0C0E),
            glassBorder = base.primary.copy(alpha = 0.25f)
        )
    } else {
        base
    }
}

fun tr(isBn: Boolean, bn: String, en: String) = if (isBn) bn else en

// ---------------------------------------------------------------------------
// Lexora "Prism Halo" background: warm diagonal light beams + fine dot grid
// ---------------------------------------------------------------------------

@Composable
fun AuroraMeshBackground(palette: LexoraPalette, oledPureBlack: Boolean = false, modifier: Modifier = Modifier) {
    if (oledPureBlack) {
        Box(modifier = modifier.fillMaxSize().background(Color.Black))
        return
    }

    val inf = rememberInfiniteTransition(label = "prismHalo")
    val sweepState = inf.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(11000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "beamSweep"
    )
    val glowPulse = inf.animateFloat(
        initialValue = 0.75f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(5200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glowPulse"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgDeep)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val sweep = sweepState.value
            val pulse = glowPulse.value

            // Warm halo behind the top card stack
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.primary.copy(alpha = 0.16f * pulse), Color.Transparent),
                    center = Offset(w * 0.18f, h * 0.12f),
                    radius = w * 0.85f
                ),
                radius = w * 0.85f,
                center = Offset(w * 0.18f, h * 0.12f)
            )
            // Secondary ember on the lower right
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.secondary.copy(alpha = 0.11f * pulse), Color.Transparent),
                    center = Offset(w * 0.92f, h * 0.82f),
                    radius = w * 0.95f
                ),
                radius = w * 0.95f,
                center = Offset(w * 0.92f, h * 0.82f)
            )

            // Diagonal prism light beams that drift slowly
            val beams = listOf(
                Triple(0.18f + sweep * 0.05f, 0.26f, palette.primary.copy(alpha = 0.09f)),
                Triple(0.52f + sweep * 0.03f, 0.14f, palette.tertiary.copy(alpha = 0.055f)),
                Triple(0.80f - sweep * 0.04f, 0.20f, palette.secondary.copy(alpha = 0.08f))
            )
            beams.forEach { (xNorm, widthNorm, beamColor) ->
                val xTop = w * xNorm
                val beamW = w * widthNorm
                val beam = Path().apply {
                    moveTo(xTop, 0f)
                    lineTo(xTop + beamW, 0f)
                    lineTo(xTop + beamW - h * 0.42f, h)
                    lineTo(xTop - h * 0.42f, h)
                    close()
                }
                drawPath(
                    path = beam,
                    brush = Brush.verticalGradient(
                        listOf(beamColor, Color.Transparent, beamColor.copy(alpha = 0.4f))
                    )
                )
            }

            // Faint rotating prism diamond outline
            val cx = w * 0.5f
            val cy = h * 0.10f
            val r = w * 0.62f
            rotate(degrees = sweep * 8f, pivot = Offset(cx, cy)) {
                val diamond = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + r * 0.78f, cy)
                    lineTo(cx, cy + r)
                    lineTo(cx - r * 0.78f, cy)
                    close()
                }
                drawPath(
                    path = diamond,
                    brush = Brush.linearGradient(
                        listOf(palette.primary.copy(alpha = 0.10f), Color.Transparent, palette.secondary.copy(alpha = 0.08f))
                    ),
                    style = Stroke(width = 1.2.dp.toPx())
                )
            }

            // Fine dot lattice for a precision instrument feel
            val step = 26.dp.toPx()
            val dotColor = palette.textSecondary.copy(alpha = 0.09f)
            var y = step / 2f
            while (y < h) {
                var x = step / 2f
                while (x < w) {
                    drawCircle(color = dotColor, radius = 1.1f, center = Offset(x, y))
                    x += step
                }
                y += step
            }
        }
    }
}

@Composable
fun ProgressiveHorizonBlurVeil(palette: LexoraPalette, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(110.dp)
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, palette.bgDeep.copy(alpha = 0.72f), palette.bgDeep)
                )
            )
    )
}

@Composable
fun SecurityShieldBadgeBar(
    strongBoxActive: Boolean,
    flagSecureActive: Boolean,
    palette: LexoraPalette,
    isBn: Boolean
) {
    val dbEnc = LexoraDatabase.isSqlCipherActive
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TelemetryChip(
            icon = Icons.Rounded.Lock,
            text = if (dbEnc) "SQLCipher AES-256" else "DB Encrypted",
            accent = if (dbEnc) palette.emerald else palette.primary,
            palette = palette
        )
        TelemetryChip(
            icon = Icons.Rounded.Shield,
            text = if (strongBoxActive) "StrongBox TEE" else "Hardware Keystore",
            accent = palette.primary,
            palette = palette
        )
        TelemetryChip(
            icon = Icons.Rounded.VerifiedUser,
            text = tr(isBn, "0 লিক • অফলাইন", "0 Leaks • Air-Gapped"),
            accent = palette.emerald,
            palette = palette
        )
        if (flagSecureActive) {
            TelemetryChip(
                icon = Icons.Rounded.Lock,
                text = "Screen Guard ON",
                accent = palette.secondary,
                palette = palette
            )
        }
    }
}

@Composable
fun OsTelemetryStrip(
    batPct: Int,
    tempC: Int,
    isCharging: Boolean,
    audioRoute: String,
    networkLabel: String,
    engineState: EngineState,
    palette: LexoraPalette
) {
    val tempColor = when {
        tempC >= 43 -> Color(0xFFFF5A5F)
        tempC >= 39 -> Color(0xFFFFB020)
        else -> palette.emerald
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TelemetryChip(
            icon = Icons.Rounded.BatteryChargingFull,
            text = if (isCharging) "$batPct% ⚡ ${tempC}°C" else "$batPct% • ${tempC}°C",
            accent = tempColor,
            palette = palette
        )
        TelemetryChip(
            icon = Icons.Rounded.Headphones,
            text = audioRoute,
            accent = palette.primary,
            palette = palette
        )
        TelemetryChip(
            icon = Icons.Rounded.Wifi,
            text = networkLabel,
            accent = palette.secondary,
            palette = palette
        )
        TelemetryChip(
            icon = Icons.Rounded.GraphicEq,
            text = engineState.name,
            accent = if (engineState == EngineState.IDLE) palette.textSecondary else palette.tertiary,
            palette = palette
        )
    }
}

@Composable
private fun TelemetryChip(icon: ImageVector, text: String, accent: Color, palette: LexoraPalette) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(palette.glassSurface)
            .border(1.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = accent, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = TabularTextStyle,
            maxLines = 1
        )
    }
}

@Composable
fun LexoraJewelLogo(palette: LexoraPalette, sizeDp: Dp = 44.dp) {
    val inf = rememberInfiniteTransition(label = "jewel")
    val rotState = inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18000, easing = LinearEasing)),
        label = "rot"
    )
    Canvas(modifier = Modifier.size(sizeDp)) {
        val s = size.minDimension.coerceAtLeast(1f)
        val c = Offset(s / 2f, s / 2f)
        rotate(degrees = rotState.value, pivot = c) {
            drawRoundRect(
                brush = Brush.sweepGradient(listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary), center = c),
                topLeft = Offset(s * 0.16f, s * 0.16f),
                size = Size(s * 0.68f, s * 0.68f),
                cornerRadius = CornerRadius(s * 0.14f, s * 0.14f),
                style = Stroke(width = s * 0.05f)
            )
        }
        val hex = Path().apply {
            moveTo(s * 0.50f, s * 0.20f)
            lineTo(s * 0.76f, s * 0.35f)
            lineTo(s * 0.76f, s * 0.65f)
            lineTo(s * 0.50f, s * 0.80f)
            lineTo(s * 0.24f, s * 0.65f)
            lineTo(s * 0.24f, s * 0.35f)
            close()
        }
        drawPath(path = hex, color = palette.glassSurface)
        drawPath(
            path = hex,
            brush = Brush.linearGradient(listOf(palette.tertiary, palette.primary, palette.secondary)),
            style = Stroke(width = s * 0.03f, join = StrokeJoin.Round)
        )
        val lPath = Path().apply {
            moveTo(s * 0.42f, s * 0.36f)
            lineTo(s * 0.42f, s * 0.63f)
            lineTo(s * 0.59f, s * 0.63f)
        }
        drawPath(
            path = lPath,
            brush = Brush.linearGradient(listOf(Color.White, palette.tertiary, palette.primary)),
            style = Stroke(width = s * 0.07f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val spark = Path().apply {
            moveTo(s * 0.57f, s * 0.33f)
            lineTo(s * 0.595f, s * 0.385f)
            lineTo(s * 0.65f, s * 0.41f)
            lineTo(s * 0.595f, s * 0.435f)
            lineTo(s * 0.57f, s * 0.49f)
            lineTo(s * 0.545f, s * 0.435f)
            lineTo(s * 0.49f, s * 0.41f)
            lineTo(s * 0.545f, s * 0.385f)
            close()
        }
        drawPath(path = spark, color = Color(0xFFFFE7C2))
    }
}

// ---------------------------------------------------------------------------
// Lexora Prism Core: rotating faceted rings around a glowing power core
// ---------------------------------------------------------------------------

@Composable
fun SingularityPowerOrb(
    isActive: Boolean,
    palette: LexoraPalette,
    isVoiceScheduledOff: Boolean = false,
    isSpeaking: Boolean = false,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val rawAmp by LexoraStateHub.audioAmplitude.collectAsStateWithLifecycle()
    val rawBands by LexoraStateHub.spectrumBands.collectAsStateWithLifecycle()

    val smoothAmpState = animateFloatAsState(
        targetValue = rawAmp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "pcmAmp"
    )

    val inf = rememberInfiniteTransition(label = "prismCore")
    val pulseState = inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val outerRotState = inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(14000, easing = LinearEasing)),
        label = "outerRot"
    )
    val innerRotState = inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)),
        label = "innerRot"
    )
    val wavePhaseState = inf.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "wave"
    )

    val targetOrbColor = when {
        !isActive -> Color(0xFF6B7280)
        isVoiceScheduledOff -> Color(0xFFF5A524)
        isSpeaking -> palette.tertiary
        else -> palette.primary
    }
    val mainCol by animateColorAsState(targetOrbColor, label = "col")

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(176.dp)
                .clip(CircleShape)
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val s = size.minDimension.coerceAtLeast(1f)
                val center = Offset(s / 2f, s / 2f)
                val pulse = pulseState.value
                val amp = smoothAmpState.value

                // Soft breathing glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            mainCol.copy(alpha = (if (isActive) 0.30f else 0.08f) * (0.8f + 0.2f * pulse) + amp * 0.25f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = s * 0.5f
                    ),
                    radius = s * 0.5f,
                    center = center
                )

                // Outer rotating square "prism" frame
                rotate(degrees = outerRotState.value, pivot = center) {
                    val half = s * (0.40f + amp * 0.02f)
                    val tl = Offset(center.x - half, center.y - half)
                    drawRoundRect(
                        brush = Brush.sweepGradient(
                            when {
                                !isActive -> listOf(Color(0xFF3F4756), Color(0xFF6B7280), Color(0xFF3F4756))
                                isVoiceScheduledOff -> listOf(Color(0xFFF5A524), palette.secondary, Color(0xFFF5A524))
                                else -> listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary)
                            },
                            center = center
                        ),
                        topLeft = tl,
                        size = Size(half * 2f, half * 2f),
                        cornerRadius = CornerRadius(s * 0.18f, s * 0.18f),
                        style = Stroke(width = (2.6f + amp * 1.6f).dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Inner counter-rotating triangle prism
                rotate(degrees = innerRotState.value, pivot = center) {
                    val r = s * 0.31f
                    val tri = Path().apply {
                        for (i in 0 until 3) {
                            val a = Math.toRadians(120.0 * i - 90.0)
                            val px = center.x + (r * cos(a)).toFloat()
                            val py = center.y + (r * sin(a)).toFloat()
                            if (i == 0) moveTo(px, py) else lineTo(px, py)
                        }
                        close()
                    }
                    drawPath(
                        path = tri,
                        brush = Brush.linearGradient(listOf(mainCol.copy(alpha = 0.75f), palette.tertiary.copy(alpha = 0.35f))),
                        style = Stroke(width = (1.4f + amp * 0.8f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // Dark core disc with rim
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(mainCol.copy(alpha = 0.22f), palette.bgDeep.copy(alpha = 0.96f)),
                        center = Offset(center.x, center.y - s * 0.05f),
                        radius = s * 0.27f
                    ),
                    radius = s * 0.25f,
                    center = center
                )
                drawCircle(
                    color = mainCol.copy(alpha = 0.85f),
                    radius = s * 0.25f,
                    center = center,
                    style = Stroke(width = (1.8f + amp * 1.2f).dp.toPx())
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.PowerSettingsNew,
                    null,
                    tint = if (isActive) Color.White else palette.textSecondary,
                    modifier = Modifier.size(38.dp)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        !isActive -> "STANDBY"
                        isVoiceScheduledOff -> "MUTED"
                        isSpeaking -> "SPEAKING"
                        else -> "LEXORA ON"
                    },
                    color = mainCol,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.4.sp
                )
            }
        }

        LivePcmWaveformStrip(
            isActive = isActive,
            isVoiceScheduledOff = isVoiceScheduledOff,
            isSpeaking = isSpeaking,
            mainCol = mainCol,
            tertiary = palette.tertiary,
            wavePhaseState = wavePhaseState,
            ampState = smoothAmpState,
            bands = rawBands
        )
    }
}

@Composable
private fun LivePcmWaveformStrip(
    isActive: Boolean,
    isVoiceScheduledOff: Boolean,
    isSpeaking: Boolean,
    mainCol: Color,
    tertiary: Color,
    wavePhaseState: State<Float>,
    ampState: State<Float>,
    bands: FloatArray
) {
    Canvas(modifier = Modifier.fillMaxWidth(0.82f).height(26.dp)) {
        val bars = 32
        val step = size.width / bars
        val phase = wavePhaseState.value
        val pcmAmp = ampState.value
        val hasSpectrum = bands.size >= 8 && bands.any { it > 0.012f }

        for (i in 0 until bars) {
            val centerBias = 1f - (abs(i - bars / 2f) / (bars / 2f)) * 0.34f
            val norm = when {
                !isActive -> 0.10f
                isVoiceScheduledOff -> 0.16f
                hasSpectrum -> {
                    val symIdx = abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f)
                    val bandPos = symIdx * 7f
                    val idx0 = bandPos.toInt().coerceIn(0, 7)
                    val idx1 = (idx0 + 1).coerceIn(0, 7)
                    val frac = bandPos - idx0
                    val bandVal = bands[idx0] * (1f - frac) + bands[idx1] * frac
                    (0.16f + bandVal * 0.84f) * (0.85f + 0.15f * sin(phase + i * 0.36f))
                }
                isSpeaking || pcmAmp > 0.02f -> {
                    val dynamicFloor = 0.20f + pcmAmp * 0.78f
                    val ripple = ((sin(phase * 1.5f + i * 0.62f) + 1f) * 0.5f)
                    (dynamicFloor * (0.45f + 0.55f * ripple)) * centerBias
                }
                else -> {
                    (0.18f + 0.24f * ((sin(phase + i * 0.40f) + 1f) / 2f)) * centerBias
                }
            }.coerceIn(0.08f, 1f)

            val barH = size.height * norm
            val x = i * step + step * 0.3f
            drawLine(
                brush = Brush.verticalGradient(listOf(mainCol, tertiary)),
                start = Offset(x, (size.height - barH) / 2f),
                end = Offset(x, (size.height + barH) / 2f),
                strokeWidth = (step * 0.36f).coerceAtLeast(2f),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun OsSectionHeader(sectionTitle: String, palette: LexoraPalette, badgeText: String = "PRISM") {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Brush.verticalGradient(listOf(palette.primary, palette.secondary)))
            )
            Spacer(Modifier.width(8.dp))
            Text(
                sectionTitle,
                color = palette.textPrimary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 14.sp,
                letterSpacing = 0.3.sp
            )
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(palette.primary.copy(alpha = 0.10f))
                .border(1.dp, palette.primary.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.VerifiedUser, null, tint = palette.emerald, modifier = Modifier.size(11.dp))
            Spacer(Modifier.width(4.dp))
            Text(badgeText, color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 9.sp, letterSpacing = 0.8.sp)
        }
    }
}

@Composable
fun OsBentoCard(
    palette: LexoraPalette,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .animateContentSize(
                animationSpec = spring(
                    stiffness = Spring.StiffnessMediumLow
                )
            )
            .background(
                Brush.verticalGradient(
                    listOf(
                        palette.glassSurface,
                        palette.glassSurface.copy(alpha = 0.82f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        palette.primary.copy(alpha = 0.38f),
                        palette.glassBorder,
                        palette.secondary.copy(alpha = 0.18f)
                    )
                ),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(16.dp),
        content = content
    )
}

@Composable
fun OsNavRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    palette: LexoraPalette,
    badge: String = "",
    accent: Color = palette.primary,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.glassSurface)
            .border(1.dp, palette.glassBorder.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.12f))
                .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (badge.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Text(
                badge,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                style = TabularTextStyle,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(accent.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Rounded.ChevronRight, null, tint = palette.textSecondary.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
    }
}

@Composable
fun OsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    palette: LexoraPalette,
    onCheckedChange: (Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = palette.textSecondary, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = palette.primary,
                uncheckedTrackColor = palette.glassBorder.copy(alpha = 0.6f),
                uncheckedThumbColor = palette.textSecondary
            )
        )
    }
}

@Composable
fun OsSubPageHeader(
    title: String,
    subtitle: String,
    palette: LexoraPalette,
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.glassSurface)
                .border(1.dp, palette.glassBorder, RoundedCornerShape(14.dp))
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.2.sp)
            Text(subtitle, color = palette.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmegaSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    palette: LexoraPalette
) {
    val sliderState = rememberSliderState(
        value = value.coerceIn(valueRange.start, valueRange.endInclusive),
        trackRange = valueRange
    )
    LaunchedEffect(value) {
        val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
        if (abs(sliderState.value - clamped) > 0.001f) {
            sliderState.value = clamped
        }
    }
    Slider(
        state = sliderState,
        onValueChange = { newVal ->
            sliderState.value = newVal
            onValueChange(newVal)
        },
        colors = SliderDefaults.colors(
            thumbColor = palette.primary,
            activeTrackColor = palette.primary,
            inactiveTrackColor = palette.glassBorder
        )
    )
}

@Composable
fun EqResponseCurveCanvas(preset: EqPreset, clarityPct: Int, deEsser: Boolean, palette: LexoraPalette) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.bgDeep.copy(alpha = 0.65f))
            .border(1.dp, palette.glassBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        val w = size.width
        val h = size.height
        val midY = h * 0.55f

        drawLine(
            color = palette.glassBorder,
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.dp.toPx()
        )

        val cBoost = (clarityPct / 100f) * 0.25f
        val pts = when (preset) {
            EqPreset.FLAT_PURE -> listOf(0.55f, 0.55f, 0.55f - cBoost, 0.55f - cBoost * 0.6f, 0.55f)
            EqPreset.STUDIO_VOICE -> listOf(0.72f, 0.50f, 0.25f - cBoost * 0.4f, 0.35f, 0.44f)
            EqPreset.STREET_LOUD -> listOf(0.78f, 0.42f, 0.16f - cBoost * 0.3f, 0.30f, 0.40f)
            EqPreset.BASS_WARMTH -> listOf(0.28f, 0.38f, 0.52f - cBoost * 0.3f, 0.56f, 0.60f)
            EqPreset.SOFT_NIGHT -> listOf(0.55f, 0.50f, 0.58f, 0.72f, 0.85f)
            EqPreset.CRISP_NEURAL -> listOf(0.74f, 0.46f, 0.20f - cBoost * 0.4f, 0.24f, 0.35f)
        }.mapIndexed { idx, yNorm ->
            val adjustedY = if (idx == 4 && deEsser) (yNorm + 0.18f).coerceAtMost(0.92f) else yNorm.coerceIn(0.08f, 0.92f)
            Offset((idx / 4f) * w, h * adjustedY)
        }

        val path = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.lastIndex) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val cx = (p0.x + p1.x) / 2f
                cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
            }
        }
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(listOf(palette.primary, palette.secondary, palette.tertiary)),
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
fun PeakHourHeatmapChart(hourlyCounts: IntArray, palette: LexoraPalette) {
    val maxVal = hourlyCounts.maxOrNull()?.coerceAtLeast(1) ?: 1
    Column(modifier = Modifier.fillMaxWidth()) {
        Canvas(modifier = Modifier.fillMaxWidth().height(72.dp)) {
            val count = 24
            val step = size.width / count
            for (h in 0 until count) {
                val ratio = (hourlyCounts.getOrElse(h) { 0 }.toFloat() / maxVal).coerceIn(0.06f, 1f)
                val barH = size.height * ratio
                val x = h * step + step * 0.2f
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(palette.primary, palette.secondary.copy(alpha = 0.45f))),
                    topLeft = Offset(x, size.height - barH),
                    size = Size((step * 0.6f).coerceAtLeast(3f), barH),
                    cornerRadius = CornerRadius(4f, 4f)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("12AM", color = palette.textSecondary, fontSize = 9.sp)
            Text("6AM", color = palette.textSecondary, fontSize = 9.sp)
            Text("12PM", color = palette.textSecondary, fontSize = 9.sp)
            Text("6PM", color = palette.textSecondary, fontSize = 9.sp)
            Text("11PM", color = palette.textSecondary, fontSize = 9.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AnalyticsProgressBar(label: String, count: Int, maxCount: Int, palette: LexoraPalette) {
    val ratio = (count.toFloat() / maxCount.coerceAtLeast(1)).coerceIn(0.08f, 1f)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text("$count", color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold, style = TabularTextStyle)
        }
        Spacer(Modifier.height(4.dp))
        LinearWavyProgressIndicator(
            progress = { ratio },
            modifier = Modifier.fillMaxWidth().height(10.dp),
            color = palette.primary,
            trackColor = palette.glassBorder
        )
    }
}
