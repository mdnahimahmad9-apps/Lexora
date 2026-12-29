package com.lexora.app.ui

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.app.data.AppLogoShape
import com.lexora.app.data.AppLogoStyle
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.LuxuryTheme

@Composable
fun AppearanceTabScreen(
    prefs: LexoraPrefs,
    palette: LexoraPalette,
    currentTheme: LuxuryTheme,
    oledBlack: Boolean,
    onThemeChange: (LuxuryTheme) -> Unit,
    onOledChange: (Boolean) -> Unit,
    isBn: Boolean,
    onToggleLang: () -> Unit
) {
    val context = LocalContext.current
    var selectedStyle by remember { mutableStateOf(prefs.appLogoStyle) }
    var selectedShape by remember { mutableStateOf(prefs.appLogoShape) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LexoraLogo(
                        palette = palette,
                        sizeDp = 42.dp,
                        overrideStyle = selectedStyle,
                        overrideShape = selectedShape
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            tr(isBn, "অ্যাপের রূপ ও লোগো স্টুডিও", "Appearance & Logo Studio"),
                            color = palette.textPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            tr(isBn, "হোম স্ক্রিন আইকন, শেপ এবং OS থিম", "Home Launcher Icon, Shape & OS Theme"),
                            color = palette.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Hero Live Preview Card + Apply Home Icon Button
        item {
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                Brush.radialGradient(
                                    listOf(palette.primary.copy(alpha = 0.22f), palette.bgDeep.copy(alpha = 0.85f))
                                )
                            )
                            .border(1.dp, palette.glassBorder, RoundedCornerShape(24.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        LexoraLogo(
                            palette = palette,
                            sizeDp = 72.dp,
                            overrideStyle = selectedStyle,
                            overrideShape = selectedShape
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (isBn) selectedStyle.titleBn else selectedStyle.titleEn,
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            "${if (isBn) selectedStyle.subtitleBn else selectedStyle.subtitleEn} • ${if (isBn) selectedShape.titleBn else selectedShape.titleEn}",
                            color = palette.textSecondary,
                            fontSize = 11.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = {
                                val ok = LauncherIconManager.applyLauncherIcon(
                                    context = context,
                                    prefs = prefs,
                                    style = selectedStyle,
                                    shape = selectedShape
                                )
                                Toast.makeText(
                                    context,
                                    if (ok) tr(
                                        isBn,
                                        "নতুন লোগো হোম স্ক্রিনে সেট হয়েছে! কয়েক সেকেন্ডে আপডেট হবে।",
                                        "Home screen icon updated! Launcher refreshes in a moment."
                                    ) else tr(
                                        isBn,
                                        "লোগো আপডেট করা যায়নি",
                                        "Could not update launcher icon"
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.primary,
                                contentColor = palette.bgDeep
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Palette, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                tr(isBn, "মেইন লোগো হিসেবে সেট করুন", "Set as Main App Logo"),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }

        // Section 1: 3 Built-in Premium Logo Styles
        item {
            OsSectionHeader(
                tr(isBn, "৩টি প্রিমিয়াম ইন-বিল্ড লোগো", "3 Built-in Premium Logos"),
                palette,
                badgeText = "3 STYLES"
            )
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AppLogoStyle.entries.forEach { style ->
                        val active = selectedStyle == style
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    if (active) palette.primary.copy(alpha = 0.16f)
                                    else palette.bgDeep.copy(alpha = 0.45f)
                                )
                                .border(
                                    width = if (active) 1.6.dp else 1.dp,
                                    color = if (active) palette.primary else palette.glassBorder,
                                    shape = RoundedCornerShape(18.dp)
                                )
                                .clickable { selectedStyle = style }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(contentAlignment = Alignment.TopEnd) {
                                LexoraLogo(
                                    palette = palette,
                                    sizeDp = 52.dp,
                                    overrideStyle = style,
                                    overrideShape = selectedShape
                                )
                                if (active) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = palette.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                if (isBn) style.titleBn else style.titleEn,
                                color = palette.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (isBn) style.subtitleBn else style.subtitleEn,
                                color = palette.textSecondary,
                                fontSize = 9.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Section 2: Logo Shape Selector (Squircle / Round / Shield)
        item {
            OsSectionHeader(
                tr(isBn, "লোগো শেপ (আকৃতি)", "Logo Shape"),
                palette,
                badgeText = if (isBn) selectedShape.titleBn else selectedShape.titleEn
            )
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AppLogoShape.entries.forEach { shape ->
                        val active = selectedShape == shape
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (active) palette.secondary.copy(alpha = 0.16f)
                                    else palette.bgDeep.copy(alpha = 0.45f)
                                )
                                .border(
                                    width = if (active) 1.6.dp else 1.dp,
                                    color = if (active) palette.secondary else palette.glassBorder,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .clickable { selectedShape = shape }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ShapeGlyph(
                                shape = shape,
                                strokeColor = if (active) palette.secondary else palette.textSecondary,
                                fillColor = if (active) palette.secondary.copy(alpha = 0.18f) else Color.Transparent
                            )
                            Text(
                                if (isBn) shape.titleBn else shape.titleEn,
                                color = palette.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Section 3: 7 Premium OS Themes & OLED Canvas
        item {
            OsSectionHeader(
                tr(isBn, "৭টি প্রিমিয়াম OS থিম ও OLED", "7 Premium OS Themes & OLED"),
                palette
            )
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LuxuryTheme.entries.forEach { th ->
                        val p = remember(th, oledBlack) { paletteFor(th, context, oledBlack) }
                        val active = currentTheme == th
                        val label = if (th == LuxuryTheme.FOLLOW_SYSTEM) {
                            tr(isBn, "সিস্টেম রঙ", "Wallpaper")
                        } else {
                            th.name.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }
                        }
                        Column(
                            modifier = Modifier
                                .width(92.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(p.bgDeep.copy(alpha = 0.85f))
                                .border(
                                    width = if (active) 2.dp else 1.dp,
                                    color = if (active) p.primary else palette.glassBorder,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .clickable { onThemeChange(th) }
                                .padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(14.dp).clip(CircleShape).background(p.primary))
                                Box(Modifier.size(14.dp).clip(CircleShape).background(p.secondary))
                                Box(Modifier.size(14.dp).clip(CircleShape).background(p.tertiary))
                            }
                            Text(
                                label,
                                color = p.textPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                OsToggleRow(
                    tr(isBn, "OLED Pure-Black ব্যাটারি সেভার (#000000)", "OLED Pure-Black Mode (#000000)"),
                    tr(isBn, "AMOLED স্ক্রিনে ব্যাকগ্রাউন্ড পুরো কালো রাখবে", "True black canvas for zero OLED power draw"),
                    oledBlack,
                    palette
                ) { onOledChange(it) }
            }
        }

        // Section 4: App Display Language
        item {
            OsBentoCard(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            tr(isBn, "অ্যাপের ভাষা (Display Language)", "App Display Language"),
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            tr(isBn, "বাংলা ও ইংরেজি ইন্টারফেস পরিবর্তন করুন", "Switch between Bangla & English UI"),
                            color = palette.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                    OutlinedButton(
                        onClick = onToggleLang,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Language, null, modifier = Modifier.size(16.dp), tint = palette.primary)
                        Spacer(Modifier.width(6.dp))
                        Text(if (isBn) "English" else "বাংলা", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShapeGlyph(
    shape: AppLogoShape,
    strokeColor: Color,
    fillColor: Color
) {
    Canvas(modifier = Modifier.size(30.dp)) {
        val s = size.minDimension
        when (shape) {
            AppLogoShape.SQUIRCLE -> {
                val pad = s * 0.12f
                val side = s - pad * 2f
                val rad = CornerRadius(side * 0.28f, side * 0.28f)
                drawRoundRect(fillColor, Offset(pad, pad), Size(side, side), rad)
                drawRoundRect(strokeColor, Offset(pad, pad), Size(side, side), rad, style = Stroke(2.2.dp.toPx()))
            }
            AppLogoShape.ROUND -> {
                drawCircle(fillColor, radius = s * 0.40f)
                drawCircle(strokeColor, radius = s * 0.40f, style = Stroke(2.2.dp.toPx()))
            }
            AppLogoShape.SHIELD -> {
                val p = Path().apply {
                    moveTo(s * 0.50f, s * 0.08f)
                    lineTo(s * 0.86f, s * 0.22f)
                    lineTo(s * 0.86f, s * 0.48f)
                    cubicTo(s * 0.86f, s * 0.72f, s * 0.68f, s * 0.86f, s * 0.50f, s * 0.93f)
                    cubicTo(s * 0.32f, s * 0.86f, s * 0.14f, s * 0.72f, s * 0.14f, s * 0.48f)
                    lineTo(s * 0.14f, s * 0.22f)
                    close()
                }
                drawPath(p, fillColor)
                drawPath(p, strokeColor, style = Stroke(2.2.dp.toPx(), join = StrokeJoin.Round))
            }
        }
    }
}
