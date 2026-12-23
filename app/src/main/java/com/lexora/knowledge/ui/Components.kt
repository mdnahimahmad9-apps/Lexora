package com.lexora.knowledge.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import com.lexora.knowledge.ui.theme.LexoraGradientCool
import com.lexora.knowledge.ui.theme.LexoraGradientWarm

/** Soft aurora glow background used behind every screen. */
@Composable
fun AuroraBackground(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().background(LexoraColors.Ink)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFF0A0E1E), LexoraColors.Ink, Color(0xFF060810))
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x557C6CFF), Color(0x227C6CFF), Color.Transparent),
                    center = Offset(w * 0.12f, h * 0.08f),
                    radius = w * 0.75f
                ),
                radius = w * 0.75f,
                center = Offset(w * 0.12f, h * 0.08f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x4422D3EE), Color(0x1622D3EE), Color.Transparent),
                    center = Offset(w * 0.92f, h * 0.32f),
                    radius = w * 0.55f
                ),
                radius = w * 0.55f,
                center = Offset(w * 0.92f, h * 0.32f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x33F472B6), Color(0x10F472B6), Color.Transparent),
                    center = Offset(w * 0.08f, h * 0.88f),
                    radius = w * 0.6f
                ),
                radius = w * 0.6f,
                center = Offset(w * 0.08f, h * 0.88f)
            )
        }
        content()
    }
}

/** Glass card with a subtle gradient border. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accent: List<Color> = LexoraGradient,
    padding: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(26.dp)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF141B34).copy(alpha = 0.94f), Color(0xFF0C1226).copy(alpha = 0.94f))
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(
                        accent.first().copy(alpha = 0.55f),
                        Color.White.copy(alpha = 0.08f),
                        accent.last().copy(alpha = 0.35f)
                    )
                ),
                shape = shape
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null) { onClick() }
                } else Modifier
            )
    ) {
        Box(modifier = Modifier.padding(padding)) { content() }
    }
}

/** Lexora mark drawn in Compose: glowing ring + open book + voice spark. */
@Composable
fun LexoraLogo(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val r = s * 0.48f

        // Outer glow
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0x557C6CFF), Color.Transparent),
                center = c,
                radius = r * 1.35f
            ),
            radius = r * 1.35f,
            center = c
        )
        // Inner disc
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFF1D2454), Color(0xFF0B1024)),
                center = Offset(c.x - s * 0.08f, c.y - s * 0.1f),
                radius = r
            ),
            radius = r * 0.86f,
            center = c
        )
        // Gradient ring
        drawCircle(
            brush = Brush.linearGradient(
                listOf(LexoraColors.Indigo, LexoraColors.Cyan, LexoraColors.Mint),
                start = Offset(c.x - r, c.y - r),
                end = Offset(c.x + r, c.y + r)
            ),
            radius = r * 0.9f,
            center = c,
            style = Stroke(width = s * 0.055f, cap = StrokeCap.Round)
        )

        // Left page
        val top = c.y - s * 0.2f
        val spineTop = c.y - s * 0.13f
        val bottom = c.y + s * 0.22f
        val spineBottom = c.y + s * 0.17f
        val left = c.x - s * 0.25f
        val right = c.x + s * 0.25f

        val leftPage = Path().apply {
            moveTo(left, top)
            quadraticBezierTo(c.x - s * 0.12f, top - s * 0.055f, c.x, spineTop)
            lineTo(c.x, spineBottom)
            quadraticBezierTo(c.x - s * 0.12f, bottom - s * 0.07f, left, bottom - s * 0.03f)
            close()
        }
        drawPath(
            leftPage,
            brush = Brush.linearGradient(
                listOf(LexoraColors.Cyan, LexoraColors.Indigo),
                start = Offset(left, top),
                end = Offset(c.x, bottom)
            )
        )

        val rightPage = Path().apply {
            moveTo(right, top)
            quadraticBezierTo(c.x + s * 0.12f, top - s * 0.055f, c.x, spineTop)
            lineTo(c.x, spineBottom)
            quadraticBezierTo(c.x + s * 0.12f, bottom - s * 0.07f, right, bottom - s * 0.03f)
            close()
        }
        drawPath(
            rightPage,
            brush = Brush.linearGradient(
                listOf(Color(0xFFC4B5FD), Color(0xFF8B5CF6)),
                start = Offset(right, top),
                end = Offset(c.x, bottom)
            )
        )

        // Spine highlight
        drawLine(
            color = Color.White.copy(alpha = 0.65f),
            start = Offset(c.x, spineTop),
            end = Offset(c.x, spineBottom),
            strokeWidth = s * 0.02f,
            cap = StrokeCap.Round
        )

        // Voice spark + arcs
        val spark = Offset(c.x, c.y - s * 0.34f)
        drawCircle(color = Color(0xFFE0FBFF), radius = s * 0.04f, center = spark)
        drawArc(
            color = LexoraColors.Cyan.copy(alpha = 0.8f),
            startAngle = 150f,
            sweepAngle = 60f,
            useCenter = false,
            topLeft = Offset(spark.x - s * 0.13f, spark.y - s * 0.13f),
            size = Size(s * 0.26f, s * 0.26f),
            style = Stroke(width = s * 0.024f, cap = StrokeCap.Round)
        )
        drawArc(
            color = LexoraColors.Cyan.copy(alpha = 0.8f),
            startAngle = -30f,
            sweepAngle = 60f,
            useCenter = false,
            topLeft = Offset(spark.x - s * 0.13f, spark.y - s * 0.13f),
            size = Size(s * 0.26f, s * 0.26f),
            style = Stroke(width = s * 0.024f, cap = StrokeCap.Round)
        )
    }
}

@Composable
fun GradientButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    gradient: List<Color> = LexoraGradient,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (enabled) Brush.linearGradient(gradient)
                else Brush.linearGradient(listOf(Color(0xFF2A3350), Color(0xFF1C2338)))
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 18.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                color = if (enabled) Color.White else LexoraColors.TextMuted,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** Small selectable pill (tabs, filters, language switch). */
@Composable
fun LexoraPill(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    accent: List<Color> = LexoraGradient,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) Brush.linearGradient(accent)
                else Brush.linearGradient(listOf(Color(0x14FFFFFF), Color(0x0AFFFFFF)))
            )
            .border(1.dp, if (selected) Color.Transparent else LexoraColors.Border, shape)
            .clickable { onClick() }
            .padding(horizontal = 15.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (selected) Color.White else LexoraColors.TextSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 12.5.sp,
            maxLines = 1
        )
    }
}

@Composable
fun SectionHeader(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = LexoraColors.TextPrimary)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LexoraColors.TextSecondary)
            }
        }
        if (trailing != null) trailing()
    }
}

@Composable
fun InfoChip(text: String, color: Color = LexoraColors.Cyan, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Pulsing microphone orb with animated voice bars. */
@Composable
fun VoiceOrb(
    listening: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 116.dp,
    onClick: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val barPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "bars"
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF2A2F64), Color(0xFF0E1330)),
                    center = Offset(size.value * 0.35f, size.value * 0.3f),
                    radius = size.value
                )
            )
            .border(
                2.dp,
                Brush.linearGradient(listOf(LexoraColors.Indigo, LexoraColors.Cyan, LexoraColors.Mint)),
                CircleShape
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (listening) {
            Canvas(modifier = Modifier.size(size * 0.55f)) {
                val w = this.size.width
                val h = this.size.height
                val bars = 5
                val barW = w / (bars * 2.1f)
                for (i in 0 until bars) {
                    val mid = (bars - 1) / 2f
                    val base = 1f - kotlin.math.abs(i - mid) / (mid + 1f) * 0.55f
                    val factor = 0.45f + base * (0.35f + (if (i % 2 == 0) barPhase else 1f - barPhase) * 0.4f)
                    val bh = h * factor * pulse.coerceIn(0.92f, 1.08f)
                    val x = w * (i + 0.5f) / bars
                    drawRoundRect(
                        brush = Brush.verticalGradient(listOf(LexoraColors.Cyan, LexoraColors.Indigo)),
                        topLeft = Offset(x - barW / 2f, (h - bh) / 2f),
                        size = Size(barW, bh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW)
                    )
                }
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = "Speak",
                tint = Color.White,
                modifier = Modifier.size(size * 0.4f)
            )
        }
    }
}

@Composable
fun GradientProgress(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(50))
            .background(LexoraColors.Border)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.45f)
                .height(4.dp)
                .background(Brush.horizontalGradient(listOf(LexoraColors.Indigo, LexoraColors.Cyan)))
        )
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 26.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(Color(0x337C6CFF), Color(0x2222D3EE)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = LexoraColors.Cyan, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = LexoraColors.TextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = LexoraColors.TextSecondary, textAlign = TextAlign.Center)
    }
}

/** Quick stat tile for the home dashboard. */
@Composable
fun StatTile(
    icon: ImageVector,
    value: String,
    label: String,
    accent: List<Color> = LexoraGradientCool,
    modifier: Modifier = Modifier
) {
    GlassCard(modifier = modifier, accent = accent, padding = 14.dp) {
        Column {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(accent.map { it.copy(alpha = 0.28f) })),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = accent.last(), modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(value, style = MaterialTheme.typography.titleLarge, color = LexoraColors.TextPrimary)
            Text(label, style = MaterialTheme.typography.labelSmall, color = LexoraColors.TextSecondary, maxLines = 1)
        }
    }
}

/** Decorative gradient dot list item used on the home action grid. */
@Composable
fun ActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: List<Color> = LexoraGradientWarm,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    GlassCard(modifier = modifier, accent = accent, padding = 14.dp, onClick = onClick) {
        Column {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Brush.linearGradient(accent)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, color = LexoraColors.TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = LexoraColors.TextSecondary, maxLines = 1)
        }
    }
}
