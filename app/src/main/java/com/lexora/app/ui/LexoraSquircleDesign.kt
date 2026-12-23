package com.lexora.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Lexora Prism system tabs (11 systems: Apex calendar, Ramadan and Knowledge included).
 */
enum class LexoraSystemTab(
    val titleEn: String,
    val titleBn: String,
    val icon: ImageVector,
    val gradStart: Color,
    val gradEnd: Color,
    val isLightTile: Boolean
) {
    CORE("Pulse", "পালস", Icons.Rounded.PowerSettingsNew, Color(0xFFFF8A2B), Color(0xFFFF3D6E), true),
    VOICE("Voice", "ভয়েস", Icons.Rounded.RecordVoiceOver, Color(0xFFFF3D8B), Color(0xFFB14BFF), true),
    AUDIO_DSP("Studio", "স্টুডিও", Icons.Rounded.Equalizer, Color(0xFF14D6B0), Color(0xFF0EA5E9), false),
    BRAIN("Mind", "মাইন্ড", Icons.Rounded.AutoAwesome, Color(0xFF7C6BFF), Color(0xFF38BDF8), true),
    CALENDAR("Calendar", "ক্যালেন্ডার", Icons.Rounded.CalendarMonth, Color(0xFF2DD4BF), Color(0xFF3B82F6), true),
    RAMADAN("Ramadan", "রামাদান", Icons.Rounded.NightsStay, Color(0xFF8B5CF6), Color(0xFF1E3A8A), false),
    KNOWLEDGE("Knowledge", "জ্ঞান", Icons.Rounded.MenuBook, Color(0xFF34D399), Color(0xFF0F766E), false),
    FINANCE("Ledger", "টাকা", Icons.Rounded.AccountBalanceWallet, Color(0xFF4ADE80), Color(0xFF0D9488), false),
    FOCUS("Flow", "ফ্লো", Icons.Rounded.Schedule, Color(0xFFFFB020), Color(0xFFFF6A00), true),
    SHIELD("Guard", "গার্ড", Icons.Rounded.Shield, Color(0xFFFF4D6D), Color(0xFFB4123F), false),
    SYSTEM("System", "সিস্টেম", Icons.Rounded.Tune, Color(0xFFE2E8F0), Color(0xFF94A3B8), true)
}

/**
 * Lexora Prism emblem: a faceted prism ring holding a luminous "N" monogram.
 */
@Composable
fun LexoraLogo(palette: LexoraPalette, sizeDp: Dp = 44.dp) {
    val inf = rememberInfiniteTransition(label = "prismLogo")
    val sweep by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(16000, easing = LinearEasing)),
        label = "sweep"
    )
    val breathe by inf.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), repeatMode = androidx.compose.animation.core.RepeatMode.Reverse),
        label = "breathe"
    )

    Canvas(modifier = Modifier.size(sizeDp)) {
        val s = size.minDimension.coerceAtLeast(1f)
        val c = Offset(s / 2f, s / 2f)

        // Soft prism halo
        drawCircle(
            brush = Brush.radialGradient(
                listOf(palette.primary.copy(alpha = 0.22f * breathe), Color.Transparent),
                center = c,
                radius = s * 0.52f
            ),
            radius = s * 0.52f,
            center = c
        )

        // Rotating faceted outer prism ring
        rotate(degrees = sweep, pivot = c) {
            val r = s * 0.42f
            val tri = Path().apply {
                for (i in 0 until 3) {
                    val a = Math.toRadians(120.0 * i - 90.0)
                    val px = c.x + (r * kotlin.math.cos(a)).toFloat()
                    val py = c.y + (r * kotlin.math.sin(a)).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            drawPath(
                path = tri,
                brush = Brush.sweepGradient(
                    listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary),
                    center = c
                ),
                style = Stroke(width = s * 0.055f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        // Inner dark chamber
        val innerR = s * 0.30f
        drawCircle(
            brush = Brush.radialGradient(
                listOf(palette.glassSurface, palette.bgDeep),
                center = c,
                radius = innerR
            ),
            radius = innerR,
            center = c
        )
        drawCircle(
            color = palette.primary.copy(alpha = 0.45f),
            radius = innerR,
            center = c,
            style = Stroke(width = s * 0.022f)
        )

        // Luminous "N" monogram
        val n = Path().apply {
            moveTo(c.x - s * 0.135f, c.y + s * 0.135f)
            lineTo(c.x - s * 0.135f, c.y - s * 0.135f)
            lineTo(c.x + s * 0.135f, c.y + s * 0.135f)
            lineTo(c.x + s * 0.135f, c.y - s * 0.135f)
        }
        drawPath(
            path = n,
            brush = Brush.linearGradient(
                listOf(Color.White, palette.primary, palette.secondary),
                start = Offset(c.x - s * 0.16f, c.y - s * 0.16f),
                end = Offset(c.x + s * 0.16f, c.y + s * 0.16f)
            ),
            style = Stroke(width = s * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * Lexora Capsule Dock: a floating frosted pill. The active tab gets a glowing
 * gradient lens and a bright label. Other tabs are quiet monochrome icons.
 * Exactly 5 tabs are visible per page. All 10 tabs scroll with snap.
 */
@Composable
fun ScrollableFiveSquircleDock(
    selectedTab: LexoraSystemTab,
    isBn: Boolean,
    palette: LexoraPalette,
    onSelectTab: (LexoraSystemTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val tabs = remember { LexoraSystemTab.entries }
    val listState = rememberLazyListState()
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(selectedTab) {
        val idx = tabs.indexOf(selectedTab)
        if (idx >= 0) {
            val firstVis = listState.firstVisibleItemIndex
            if (idx < firstVis || idx > firstVis + 4) {
                listState.animateScrollToItem((idx - 2).coerceIn(0, (tabs.size - 5).coerceAtLeast(0)))
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(38.dp))
                .background(palette.glassSurface.copy(alpha = 0.94f))
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            palette.primary.copy(alpha = 0.55f),
                            palette.glassBorder,
                            palette.secondary.copy(alpha = 0.45f)
                        )
                    ),
                    shape = RoundedCornerShape(38.dp)
                )
        ) {
            val horizontalPad = 12.dp
            val gap = 6.dp
            val itemWidth = ((maxWidth - (horizontalPad * 2) - (gap * 4)) / 5f).coerceAtLeast(48.dp)

            LazyRow(
                state = listState,
                flingBehavior = snapFling,
                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(tabs, key = { _, t -> t.name }) { _, tab ->
                    CapsuleDockItem(
                        tab = tab,
                        selected = tab == selectedTab,
                        isBn = isBn,
                        itemWidth = itemWidth,
                        palette = palette,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectTab(tab)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CapsuleDockItem(
    tab: LexoraSystemTab,
    selected: Boolean,
    isBn: Boolean,
    itemWidth: Dp,
    palette: LexoraPalette,
    onClick: () -> Unit
) {
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.05f else 0.95f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "capsuleScale"
    )
    val iconColor by animateColorAsState(
        targetValue = if (selected) Color.White else palette.textSecondary.copy(alpha = 0.78f),
        label = "capsuleIcon"
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) palette.primary else Color.Transparent,
        label = "capsuleLabel"
    )

    Column(
        modifier = Modifier
            .width(itemWidth)
            .scale(scale)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (selected) {
                Canvas(modifier = Modifier.size(56.dp)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(palette.primary.copy(alpha = 0.35f), Color.Transparent),
                            center = Offset(size.width / 2f, size.height / 2f),
                            radius = size.minDimension * 0.5f
                        ),
                        radius = size.minDimension * 0.5f
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(if (selected) RoundedCornerShape(16.dp) else CircleShape)
                    .background(
                        if (selected) {
                            Brush.linearGradient(listOf(palette.primary, palette.secondary))
                        } else {
                            Brush.linearGradient(
                                listOf(
                                    palette.textSecondary.copy(alpha = 0.10f),
                                    palette.textSecondary.copy(alpha = 0.04f)
                                )
                            )
                        }
                    )
                    .border(
                        width = if (selected) 1.4.dp else 0.8.dp,
                        color = if (selected) Color.White.copy(alpha = 0.45f) else palette.glassBorder.copy(alpha = 0.55f),
                        shape = if (selected) RoundedCornerShape(16.dp) else CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.titleEn,
                    tint = iconColor,
                    modifier = Modifier.size(23.dp)
                )
            }
        }

        Spacer(Modifier.height(3.dp))
        Text(
            text = if (isBn) tab.titleBn else tab.titleEn,
            color = if (selected) labelColor else palette.textSecondary.copy(alpha = 0.72f),
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}
