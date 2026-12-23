package com.lexora.app.voice.zonos

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lexora.app.ui.LexoraPalette
import com.lexora.app.ui.OsBentoCard
import com.lexora.app.ui.OsSectionHeader
import com.lexora.app.ui.OsToggleRow
import com.lexora.app.ui.TabularTextStyle
import com.lexora.app.ui.tr

/**
 * Phase 1 UI card inside Voice Studio for downloading, resuming, verifying,
 * and managing Zyphra ZONOS3-Mini GGUF model files (~1.16 GB total).
 *
 * Non-destructive: does NOT alter System TTS or any existing notification reading.
 */
@Composable
fun ZonosModelDownloaderCard(
    palette: LexoraPalette,
    isBn: Boolean
) {
    val context = LocalContext.current
    val state by ZonosModelDownloadManager.uiState.collectAsStateWithLifecycle()
    var wifiOnly by remember { mutableStateOf(ZonosModelDownloadManager.isWifiOnly(context)) }

    // Initial disk scan + live sync with WorkManager across process restarts.
    LaunchedEffect(Unit) {
        ZonosModelDownloadManager.refreshStatus(context)
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(ZonosModelDownloadWorker.WORK_NAME)
            .collect { infos ->
                val active = infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull()
                when (active?.state) {
                    WorkInfo.State.ENQUEUED -> ZonosModelDownloadManager.refreshStatus(context)
                    WorkInfo.State.RUNNING -> {
                        val p = active.progress
                        val fileName = p.getString(ZonosModelDownloadWorker.KEY_FILE_NAME).orEmpty()
                        if (fileName.isNotBlank()) {
                            ZonosModelDownloadManager.reportProgress(
                                fileName = fileName,
                                fileIndex = p.getInt(ZonosModelDownloadWorker.KEY_FILE_INDEX, 0),
                                fileCount = p.getInt(
                                    ZonosModelDownloadWorker.KEY_FILE_COUNT,
                                    ZonosModelSpec.REQUIRED_FILES.size
                                ),
                                downloadedBytes = p.getLong(ZonosModelDownloadWorker.KEY_DOWNLOADED_BYTES, 0L),
                                totalBytes = p.getLong(
                                    ZonosModelDownloadWorker.KEY_TOTAL_BYTES,
                                    ZonosModelSpec.TOTAL_APPROX_BYTES
                                ),
                                speedBps = p.getLong(ZonosModelDownloadWorker.KEY_SPEED_BPS, 0L)
                            )
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> ZonosModelDownloadManager.markReady(context)
                    WorkInfo.State.CANCELLED -> ZonosModelDownloadManager.markPaused(context)
                    WorkInfo.State.FAILED -> {
                        val err = active.outputData.getString(ZonosModelDownloadWorker.KEY_ERROR_MSG)
                            ?: "Download failed"
                        if (err.equals("Paused", ignoreCase = true)) {
                            ZonosModelDownloadManager.markPaused(context)
                        } else {
                            ZonosModelDownloadManager.markError(context, err)
                        }
                    }
                    else -> ZonosModelDownloadManager.refreshStatus(context)
                }
            }
    }

    val badge = when (state.phase) {
        ZonosDownloadPhase.READY -> "READY"
        ZonosDownloadPhase.DOWNLOADING -> "${(state.progressFraction * 100f).toInt()}%"
        ZonosDownloadPhase.VERIFYING -> "VERIFY"
        ZonosDownloadPhase.QUEUED -> "QUEUED"
        ZonosDownloadPhase.PAUSED -> "PAUSED"
        ZonosDownloadPhase.PARTIAL -> "PARTIAL"
        ZonosDownloadPhase.ERROR -> "RETRY"
        ZonosDownloadPhase.NOT_DOWNLOADED -> "PHASE 1"
    }

    val isBusy = state.phase == ZonosDownloadPhase.DOWNLOADING ||
        state.phase == ZonosDownloadPhase.QUEUED ||
        state.phase == ZonosDownloadPhase.VERIFYING

    OsSectionHeader(
        tr(isBn, "ZONOS3-Mini অফলাইন ভয়েস মডেল", "ZONOS3-Mini Offline Voice Models"),
        palette,
        badgeText = badge
    )
    OsBentoCard(palette = palette) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = when (state.phase) {
                        ZonosDownloadPhase.READY -> Icons.Rounded.CheckCircle
                        ZonosDownloadPhase.ERROR -> Icons.Rounded.ErrorOutline
                        ZonosDownloadPhase.QUEUED -> Icons.Rounded.Schedule
                        else -> Icons.Rounded.CloudDownload
                    },
                    contentDescription = null,
                    tint = when (state.phase) {
                        ZonosDownloadPhase.READY -> Color(0xFF22C55E)
                        ZonosDownloadPhase.ERROR -> Color(0xFFEF4444)
                        else -> palette.primary
                    },
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        tr(
                            isBn,
                            "Zyphra ZONOS3-Mini (${ZonosModelSpec.HF_LICENSE})",
                            "Zyphra ZONOS3-Mini (${ZonosModelSpec.HF_LICENSE})"
                        ),
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        tr(
                            isBn,
                            "মোট ~১.১৬ GB • ইংরেজি, বাংলা ও আরবি • APK-তে বান্ডেল করা নেই",
                            "~1.16 GB total • EN + BN + AR • Never bundled inside APK"
                        ),
                        color = palette.textSecondary,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Overall progress bar & numeric telemetry
        val doneText = ZonosModelStorage.formatBytes(state.downloadedBytes)
        val totalText = ZonosModelStorage.formatBytes(state.totalBytes)
        val pct = (state.progressFraction * 100f).toInt().coerceIn(0, 100)
        val speedLabel = if (state.speedBytesPerSec > 0L) {
            " • ${ZonosModelStorage.formatBytes(state.speedBytesPerSec)}/s"
        } else ""

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                when (state.phase) {
                    ZonosDownloadPhase.READY -> tr(isBn, "সব ৩টি GGUF ফাইল যাচাইকৃত", "All 3 GGUF files verified")
                    ZonosDownloadPhase.VERIFYING -> tr(isBn, "যাচাই করা হচ্ছে: ${state.activeFileName}", "Verifying ${state.activeFileName}…")
                    ZonosDownloadPhase.QUEUED -> tr(isBn, if (wifiOnly) "Wi-Fi এর অপেক্ষায়…" else "ডাউনলোড শুরু হচ্ছে…", if (wifiOnly) "Waiting for Wi-Fi…" else "Starting download…")
                    ZonosDownloadPhase.DOWNLOADING -> "${state.activeFileName} (${state.activeFileIndex}/${state.activeFileCount})"
                    ZonosDownloadPhase.PAUSED -> tr(isBn, "বিরতি দেওয়া হয়েছে (রিজিউম রেডি)", "Paused (resume ready)")
                    ZonosDownloadPhase.PARTIAL -> tr(isBn, "আংশিক ডাউনলোড সংরক্ষিত", "Partial download saved")
                    ZonosDownloadPhase.ERROR -> tr(isBn, "ডাউনলোডে সমস্যা হয়েছে", "Download paused on error")
                    ZonosDownloadPhase.NOT_DOWNLOADED -> tr(isBn, "ডাউনলোড করা হয়নি", "Not downloaded yet")
                },
                color = palette.textPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "$pct% • $doneText / $totalText$speedLabel",
                color = palette.primary,
                fontSize = 10.sp,
                style = TabularTextStyle
            )
        }

        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { state.progressFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50)),
            color = if (state.phase == ZonosDownloadPhase.READY) Color(0xFF22C55E) else palette.primary,
            trackColor = palette.glassBorder.copy(alpha = 0.45f)
        )

        val freeBytes = state.storage?.freeDiskBytes ?: -1L
        if (freeBytes > 0L) {
            Spacer(Modifier.height(5.dp))
            Text(
                tr(
                    isBn,
                    "ফোনে খালি জায়গা: ${ZonosModelStorage.formatBytes(freeBytes)} • সংরক্ষণ: filesDir/zonos_models/",
                    "Free storage: ${ZonosModelStorage.formatBytes(freeBytes)} • Path: filesDir/zonos_models/"
                ),
                color = palette.textSecondary,
                fontSize = 10.sp,
                style = TabularTextStyle
            )
        }

        if (state.errorMessage.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                state.errorMessage,
                color = Color(0xFFEF4444),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        }

        Spacer(Modifier.height(10.dp))

        // Per-file verified status rows
        val fileStatuses = state.storage?.files ?: ZonosModelSpec.REQUIRED_FILES.map {
            ZonosFileStatus(it, 0L, it.approxSizeBytes, isVerified = false, hasPartial = false)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fileStatuses.forEach { fs ->
                val chipColor = when {
                    fs.isVerified -> Color(0xFF22C55E)
                    fs.hasPartial -> palette.primary
                    else -> palette.textSecondary
                }
                val statusLabel = when {
                    fs.isVerified -> tr(isBn, "যাচাইকৃত", "Verified")
                    fs.hasPartial -> "${(fs.progressFraction * 100f).toInt()}%"
                    else -> ZonosModelStorage.formatBytes(fs.totalBytes)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.bgDeep.copy(alpha = 0.35f))
                        .border(1.dp, palette.glassBorder.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            fs.spec.fileName,
                            color = palette.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            tr(isBn, fs.spec.roleBn, fs.spec.roleEn),
                            color = palette.textSecondary,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        statusLabel,
                        color = chipColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularTextStyle
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        OsToggleRow(
            tr(isBn, "শুধু Wi-Fi তে ডাউনলোড", "Download on Wi-Fi only"),
            tr(isBn, "মোবাইল ডেটা বাঁচাতে এটি চালু রাখুন", "Protects mobile data plan"),
            wifiOnly,
            palette
        ) { enabled ->
            wifiOnly = enabled
            ZonosModelDownloadManager.setWifiOnly(context, enabled)
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                state.phase == ZonosDownloadPhase.READY -> {
                    OutlinedButton(
                        onClick = { ZonosModelDownloadManager.refreshStatus(context) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF22C55E), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            tr(isBn, "পুনরায় যাচাই করুন", "Re-verify Files"),
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                isBusy -> {
                    OutlinedButton(
                        onClick = { ZonosModelDownloadManager.pauseDownload(context) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Pause, null, tint = palette.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            tr(isBn, "বিরতি (Pause)", "Pause"),
                            color = palette.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                else -> {
                    val isResume = state.phase == ZonosDownloadPhase.PARTIAL ||
                        state.phase == ZonosDownloadPhase.PAUSED ||
                        state.phase == ZonosDownloadPhase.ERROR
                    Button(
                        onClick = { ZonosModelDownloadManager.startDownload(context, wifiOnly) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primary,
                            contentColor = palette.bgDeep
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (isResume) Icons.Rounded.PlayArrow else Icons.Rounded.CloudDownload,
                            null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isResume) tr(isBn, "আবার চালু করুন", "Resume Download")
                            else tr(isBn, "মডেল ডাউনলোড করুন", "Download Models"),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            if (state.downloadedBytes > 0L || state.phase == ZonosDownloadPhase.READY || state.phase == ZonosDownloadPhase.PARTIAL) {
                IconButton(
                    onClick = { ZonosModelDownloadManager.deleteModels(context) }
                ) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = tr(isBn, "মডেল মুছে ফেলুন", "Delete Models"),
                        tint = Color(0xFFEF4444)
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            tr(
                isBn,
                "Phase 1: শুধু মডেল ডাউনলোড ও যাচাই সচল। Phase 4–5 যুক্ত না হওয়া পর্যন্ত বর্তমান Android System TTS স্বাভাবিকভাবে চালু থাকবে।",
                "Phase 1: Model downloader & verifier only. Existing Android System TTS remains active until Phase 4–5 connects native inference."
            ),
            color = palette.textSecondary,
            fontSize = 9.5.sp
        )
    }
}
