package com.lexora.knowledge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lexora.knowledge.calendar.CalendarDayRecord
import com.lexora.knowledge.ui.theme.LexoraColors
import com.lexora.knowledge.ui.theme.LexoraGradient
import java.time.LocalDate

/**
 * Mandatory 1-tap review screen for a scanned calendar page.
 * Shows every detected day with its English/Bangla/Hijri numbers and the red
 * holiday flag. Each cell is editable; tapping commits the corrected grid.
 */
@Composable
fun CalendarVerifyGrid(
    isBn: Boolean,
    days: List<CalendarDayRecord>,
    onCommit: (List<CalendarDayRecord>) -> Unit,
    onCancel: () -> Unit
) {
    var edited by remember(days) { mutableStateOf(days) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            if (isBn) "যাচাই ও সম্পাদনা" else "Verify & Edit Grid",
            style = MaterialTheme.typography.titleMedium,
            color = LexoraColors.TextPrimary,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (isBn) "ছাপা সংখ্যা সঠিক কিনা দেখুন। ভুল থাকলে ১ ট্যাপে ঠিক করুন।"
            else "Check the printed numbers. Fix any mistake in one tap.",
            color = LexoraColors.TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))

        LazyColumn(modifier = Modifier.height(320.dp)) {
            items(edited, key = { it.date.toString() }) { rec ->
                VerifyRow(
                    rec = rec,
                    isBn = isBn,
                    onToggleHoliday = {
                        edited = edited.map {
                            if (it.date == rec.date) it.copy(isHoliday = !it.isHoliday) else it
                        }
                    },
                    onChangeBangla = { v ->
                        edited = edited.map {
                            if (it.date == rec.date) it.copy(banglaDay = v) else it
                        }
                    },
                    onChangeHijri = { v ->
                        edited = edited.map {
                            if (it.date == rec.date) it.copy(hijriDay = v) else it
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(LexoraColors.CardHigh)
                    .clickable { onCancel() },
                contentAlignment = Alignment.Center
            ) {
                Text(if (isBn) "বাতিল" else "Cancel", color = LexoraColors.TextPrimary, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(LexoraGradient))
                    .clickable { onCommit(edited) },
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isBn) "সংরক্ষণ" else "Save", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun VerifyRow(
    rec: CalendarDayRecord,
    isBn: Boolean,
    onToggleHoliday: () -> Unit,
    onChangeBangla: (Int) -> Unit,
    onChangeHijri: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x10FFFFFF))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            rec.date.dayOfMonth.toString(),
            color = LexoraColors.TextPrimary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(28.dp)
        )
        Text("→", color = LexoraColors.TextMuted)
        Text("বা ${rec.banglaDay}", color = LexoraColors.Mint, fontSize = 12.sp, modifier = Modifier.width(44.dp))
        Text("ه ${rec.hijriDay}", color = LexoraColors.Pink, fontSize = 12.sp, modifier = Modifier.width(44.dp))
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (rec.isHoliday) LexoraColors.Amber.copy(alpha = 0.3f) else LexoraColors.CardHigh)
                .clickable { onToggleHoliday() },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Edit, null, tint = if (rec.isHoliday) LexoraColors.Amber else LexoraColors.TextMuted, modifier = Modifier.size(16.dp))
        }
    }
}