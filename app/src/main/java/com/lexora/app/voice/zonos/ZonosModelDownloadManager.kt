package com.lexora.app.voice.zonos

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.TimeUnit

enum class ZonosDownloadPhase {
    NOT_DOWNLOADED,
    PARTIAL,
    QUEUED,
    DOWNLOADING,
    VERIFYING,
    PAUSED,
    READY,
    ERROR
}

data class ZonosDownloadUiState(
    val phase: ZonosDownloadPhase = ZonosDownloadPhase.NOT_DOWNLOADED,
    val storage: ZonosStorageSnapshot? = null,
    val activeFileName: String = "",
    val activeFileIndex: Int = 0,
    val activeFileCount: Int = ZonosModelSpec.REQUIRED_FILES.size,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = ZonosModelSpec.TOTAL_APPROX_BYTES,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String = ""
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Thread-safe singleton coordinating ZONOS3-Mini GGUF model downloads,
 * pause/resume lifecycle, verification state, and deletion.
 */
object ZonosModelDownloadManager {

    private const val PREFS_NAME = "lexora_zonos_downloader_prefs"
    private const val KEY_WIFI_ONLY = "wifi_only"

    private val _uiState = MutableStateFlow(ZonosDownloadUiState())
    val uiState: StateFlow<ZonosDownloadUiState> = _uiState.asStateFlow()

    fun isWifiOnly(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(context: Context, wifiOnly: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIFI_ONLY, wifiOnly)
            .apply()
    }

    fun refreshStatus(context: Context) {
        val snap = ZonosModelStorage.inspectStatus(context)
        _uiState.update { current ->
            val phase = when {
                snap.allVerified -> ZonosDownloadPhase.READY
                current.phase == ZonosDownloadPhase.DOWNLOADING ||
                    current.phase == ZonosDownloadPhase.VERIFYING ||
                    current.phase == ZonosDownloadPhase.QUEUED -> current.phase
                snap.hasAnyPartial -> ZonosDownloadPhase.PARTIAL
                else -> ZonosDownloadPhase.NOT_DOWNLOADED
            }
            current.copy(
                phase = phase,
                storage = snap,
                downloadedBytes = if (phase == ZonosDownloadPhase.DOWNLOADING) maxOf(current.downloadedBytes, snap.totalDownloadedBytes) else snap.totalDownloadedBytes,
                totalBytes = snap.totalExpectedBytes.coerceAtLeast(ZonosModelSpec.TOTAL_APPROX_BYTES),
                errorMessage = if (phase == ZonosDownloadPhase.READY) "" else current.errorMessage
            )
        }
    }

    fun startDownload(context: Context, wifiOnly: Boolean = isWifiOnly(context)) {
        val appCtx = context.applicationContext
        val snap = ZonosModelStorage.inspectStatus(appCtx)
        if (snap.allVerified) {
            markReady(appCtx)
            return
        }
        if (!snap.hasEnoughSpace) {
            markError(
                appCtx,
                "Need ${ZonosModelStorage.formatBytes(snap.requiredFreeBytes)} free storage."
            )
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<ZonosModelDownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .build()

        _uiState.update {
            it.copy(
                phase = ZonosDownloadPhase.QUEUED,
                storage = snap,
                downloadedBytes = snap.totalDownloadedBytes,
                totalBytes = snap.totalExpectedBytes,
                speedBytesPerSec = 0L,
                errorMessage = ""
            )
        }

        WorkManager.getInstance(appCtx).enqueueUniqueWork(
            ZonosModelDownloadWorker.WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun pauseDownload(context: Context) {
        val appCtx = context.applicationContext
        WorkManager.getInstance(appCtx).cancelUniqueWork(ZonosModelDownloadWorker.WORK_NAME)
        markPaused(appCtx)
    }

    fun deleteModels(context: Context) {
        val appCtx = context.applicationContext
        WorkManager.getInstance(appCtx).cancelUniqueWork(ZonosModelDownloadWorker.WORK_NAME)
        ZonosNotificationEngine.stopAndRelease()
        ZonosModelStorage.deleteAllModels(appCtx)
        val snap = ZonosModelStorage.inspectStatus(appCtx)
        _uiState.value = ZonosDownloadUiState(
            phase = ZonosDownloadPhase.NOT_DOWNLOADED,
            storage = snap,
            downloadedBytes = 0L,
            totalBytes = snap.totalExpectedBytes,
            speedBytesPerSec = 0L,
            errorMessage = ""
        )
    }

    internal fun reportProgress(
        fileName: String,
        fileIndex: Int,
        fileCount: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBps: Long
    ) {
        _uiState.update {
            it.copy(
                phase = ZonosDownloadPhase.DOWNLOADING,
                activeFileName = fileName,
                activeFileIndex = fileIndex,
                activeFileCount = fileCount,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                speedBytesPerSec = speedBps,
                errorMessage = ""
            )
        }
    }

    internal fun reportVerifying(fileName: String) {
        _uiState.update {
            it.copy(
                phase = ZonosDownloadPhase.VERIFYING,
                activeFileName = fileName,
                speedBytesPerSec = 0L
            )
        }
    }

    internal fun markReady(context: Context) {
        val snap = ZonosModelStorage.inspectStatus(context)
        _uiState.value = ZonosDownloadUiState(
            phase = ZonosDownloadPhase.READY,
            storage = snap,
            downloadedBytes = snap.totalDownloadedBytes,
            totalBytes = snap.totalExpectedBytes,
            speedBytesPerSec = 0L,
            errorMessage = ""
        )
    }

    internal fun markPaused(context: Context) {
        val snap = ZonosModelStorage.inspectStatus(context)
        _uiState.update {
            it.copy(
                phase = if (snap.allVerified) ZonosDownloadPhase.READY else ZonosDownloadPhase.PAUSED,
                storage = snap,
                downloadedBytes = snap.totalDownloadedBytes,
                totalBytes = snap.totalExpectedBytes,
                speedBytesPerSec = 0L,
                errorMessage = ""
            )
        }
    }

    internal fun markError(context: Context, message: String) {
        val snap = ZonosModelStorage.inspectStatus(context)
        _uiState.update {
            it.copy(
                phase = if (snap.allVerified) ZonosDownloadPhase.READY else ZonosDownloadPhase.ERROR,
                storage = snap,
                downloadedBytes = snap.totalDownloadedBytes,
                totalBytes = snap.totalExpectedBytes,
                speedBytesPerSec = 0L,
                errorMessage = message
            )
        }
    }
}
