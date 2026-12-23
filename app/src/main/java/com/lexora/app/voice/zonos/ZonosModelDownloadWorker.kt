package com.lexora.app.voice.zonos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lexora.app.MainActivity
import com.lexora.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * Resumable WorkManager CoroutineWorker that downloads Zyphra ZONOS3-Mini GGUF
 * weights into `context.filesDir/zonos_models/`.
 *
 * Features:
 * - HTTP Range resumption (`206 Partial Content`, safe `200`/`416` handling)
 * - Redirect following across Hugging Face CDN hops (up to 8 redirects)
 * - ETag / Content-Length metadata tracking so stale partial files restart cleanly
 * - GGUF magic header (`"GGUF"`) + server size verification + atomic rename
 * - Live foreground progress notification with Android 14+ `dataSync` FGS type
 * - Preserves `.part` files on pause/cancel so downloads resume seamlessly
 */
class ZonosModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "lexora_zonos_gguf_download"
        const val CHANNEL_ID = "lexora_zonos_model_dl"
        const val NOTIFICATION_ID = 44101

        const val KEY_FILE_NAME = "file_name"
        const val KEY_FILE_INDEX = "file_index"
        const val KEY_FILE_COUNT = "file_count"
        const val KEY_DOWNLOADED_BYTES = "downloaded_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_SPEED_BPS = "speed_bps"
        const val KEY_ERROR_MSG = "error_msg"

        private const val CONNECT_TIMEOUT_MS = 25_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_REDIRECTS = 8
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 400L
        private const val MAX_TRANSIENT_RETRIES = 5
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
    }

    private data class OpenedStream(
        val connection: HttpURLConnection,
        val statusCode: Int,
        val contentLength: Long,
        val contentRangeTotal: Long,
        val etag: String
    )

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        ensureNotificationChannel()

        val snapshot = ZonosModelStorage.inspectStatus(applicationContext)
        if (snapshot.allVerified) {
            ZonosModelDownloadManager.markReady(applicationContext)
            return@withContext Result.success()
        }
        if (!snapshot.hasEnoughSpace) {
            val msg = "Not enough free storage. Need ${ZonosModelStorage.formatBytes(snapshot.requiredFreeBytes)} free."
            ZonosModelDownloadManager.markError(applicationContext, msg)
            return@withContext Result.failure(workDataOf(KEY_ERROR_MSG to msg))
        }

        val totalFiles = ZonosModelSpec.REQUIRED_FILES.size
        var completedBytesBefore = 0L

        try {
            setForeground(
                createForegroundInfo(
                    fileName = "Preparing download…",
                    downloadedBytes = snapshot.totalDownloadedBytes,
                    totalBytes = snapshot.totalExpectedBytes,
                    speedBps = 0L,
                    fileIndex = 0,
                    fileCount = totalFiles
                )
            )

            for ((idx, spec) in ZonosModelSpec.REQUIRED_FILES.withIndex()) {
                if (isStopped) throw CancellationException("Worker stopped")

                val target = ZonosModelStorage.targetFile(applicationContext, spec)
                val part = ZonosModelStorage.partFile(applicationContext, spec)
                val metaFile = ZonosModelStorage.metaFile(applicationContext, spec)
                val savedMeta = ZonosModelStorage.readMeta(metaFile)

                if (ZonosModelStorage.isFileVerified(target, spec.minValidBytes, savedMeta.expectedBytes)) {
                    completedBytesBefore += target.length()
                    continue
                }

                // Estimate overall expected total using latest metadata for all files.
                val overallTotalEstimate = estimateTotalBytes()

                downloadSingleFile(
                    spec = spec,
                    target = target,
                    part = part,
                    metaFile = metaFile,
                    fileIndex = idx + 1,
                    fileCount = totalFiles,
                    completedBytesBefore = completedBytesBefore,
                    overallTotalEstimate = overallTotalEstimate
                )

                completedBytesBefore += target.length()
            }

            val finalSnapshot = ZonosModelStorage.inspectStatus(applicationContext)
            if (finalSnapshot.allVerified) {
                ZonosModelDownloadManager.markReady(applicationContext)
                postCompletionNotification()
                Result.success()
            } else {
                val msg = "Verification failed for one or more GGUF model files."
                ZonosModelDownloadManager.markError(applicationContext, msg)
                Result.failure(workDataOf(KEY_ERROR_MSG to msg))
            }
        } catch (_: CancellationException) {
            ZonosModelDownloadManager.markPaused(applicationContext)
            Result.failure(workDataOf(KEY_ERROR_MSG to "Paused"))
        } catch (io: IOException) {
            val detail = io.message ?: "Network error while downloading model"
            if (runAttemptCount < MAX_TRANSIENT_RETRIES) {
                ZonosModelDownloadManager.markError(applicationContext, "$detail (retrying…)")
                Result.retry()
            } else {
                ZonosModelDownloadManager.markError(applicationContext, detail)
                Result.failure(workDataOf(KEY_ERROR_MSG to detail))
            }
        } catch (t: Throwable) {
            val detail = t.message ?: "Unexpected download error"
            ZonosModelDownloadManager.markError(applicationContext, detail)
            Result.failure(workDataOf(KEY_ERROR_MSG to detail))
        }
    }

    private suspend fun downloadSingleFile(
        spec: ZonosModelFileSpec,
        target: File,
        part: File,
        metaFile: File,
        fileIndex: Int,
        fileCount: Int,
        completedBytesBefore: Long,
        overallTotalEstimate: Long
    ) {
        val savedMeta = ZonosModelStorage.readMeta(metaFile)
        var existingBytes = if (part.exists()) part.length() else 0L

        var opened = openWithRedirects(
            urlStr = spec.downloadUrl,
            resumeFrom = existingBytes,
            ifRangeEtag = savedMeta.etag
        )

        // Handle 416 Range Not Satisfiable (either already complete or stale partial).
        if (opened.statusCode == HTTP_RANGE_NOT_SATISFIABLE) {
            opened.connection.disconnect()
            val expectedTotal = opened.contentRangeTotal.takeIf { it > 0L } ?: savedMeta.expectedBytes
            if (expectedTotal > 0L && existingBytes == expectedTotal &&
                ZonosModelStorage.isFileVerified(part, spec.minValidBytes, expectedTotal)
            ) {
                promotePartToTarget(part, target)
                return
            }
            part.delete()
            existingBytes = 0L
            opened = openWithRedirects(spec.downloadUrl, resumeFrom = 0L, ifRangeEtag = "")
        }

        val conn = opened.connection
        try {
            val code = opened.statusCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP $code downloading ${spec.fileName}")
            }

            val append = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (!append) {
                existingBytes = 0L
            }

            val expectedTotal = when {
                append && opened.contentRangeTotal > 0L -> opened.contentRangeTotal
                append && opened.contentLength > 0L -> existingBytes + opened.contentLength
                !append && opened.contentLength > 0L -> opened.contentLength
                savedMeta.expectedBytes > 0L -> savedMeta.expectedBytes
                else -> spec.approxSizeBytes
            }

            val activeEtag = opened.etag.ifBlank { savedMeta.etag }
            ZonosModelStorage.writeMeta(
                metaFile,
                ZonosFileMeta(
                    expectedBytes = expectedTotal,
                    etag = activeEtag,
                    downloadedBytes = existingBytes
                )
            )

            val adjustedOverallTotal = maxOf(overallTotalEstimate, completedBytesBefore + expectedTotal)
            val buf = ByteArray(BUFFER_BYTES)
            var fileBytes = existingBytes
            var lastTickMs = SystemClock.elapsedRealtime()
            var bytesSinceTick = 0L
            var currentSpeedBps = 0L

            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    while (true) {
                        if (isStopped) {
                            out.flush()
                            ZonosModelStorage.writeMeta(
                                metaFile,
                                ZonosFileMeta(expectedTotal, activeEtag, fileBytes)
                            )
                            throw CancellationException("Paused by user")
                        }
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        fileBytes += read
                        bytesSinceTick += read

                        val now = SystemClock.elapsedRealtime()
                        val elapsed = now - lastTickMs
                        if (elapsed >= PROGRESS_INTERVAL_MS) {
                            currentSpeedBps = if (elapsed > 0L) (bytesSinceTick * 1000L) / elapsed else 0L
                            bytesSinceTick = 0L
                            lastTickMs = now

                            val totalDone = completedBytesBefore + fileBytes
                            val progressData = workDataOf(
                                KEY_FILE_NAME to spec.fileName,
                                KEY_FILE_INDEX to fileIndex,
                                KEY_FILE_COUNT to fileCount,
                                KEY_DOWNLOADED_BYTES to totalDone,
                                KEY_TOTAL_BYTES to adjustedOverallTotal,
                                KEY_SPEED_BPS to currentSpeedBps
                            )
                            setProgress(progressData)
                            setForeground(
                                createForegroundInfo(
                                    fileName = spec.fileName,
                                    downloadedBytes = totalDone,
                                    totalBytes = adjustedOverallTotal,
                                    speedBps = currentSpeedBps,
                                    fileIndex = fileIndex,
                                    fileCount = fileCount
                                )
                            )
                            ZonosModelDownloadManager.reportProgress(
                                fileName = spec.fileName,
                                fileIndex = fileIndex,
                                fileCount = fileCount,
                                downloadedBytes = totalDone,
                                totalBytes = adjustedOverallTotal,
                                speedBps = currentSpeedBps
                            )
                            ZonosModelStorage.writeMeta(
                                metaFile,
                                ZonosFileMeta(expectedTotal, activeEtag, fileBytes)
                            )
                        }
                    }
                    out.flush()
                }
            }

            // Final verification before atomic promote.
            ZonosModelDownloadManager.reportVerifying(spec.fileName)
            val verifiedExpected = when {
                opened.contentRangeTotal > 0L -> opened.contentRangeTotal
                !append && opened.contentLength > 0L -> opened.contentLength
                else -> -1L
            }
            if (verifiedExpected > 0L && fileBytes != verifiedExpected) {
                throw IOException(
                    "Incomplete download for ${spec.fileName} ($fileBytes / $verifiedExpected bytes)"
                )
            }
            if (!ZonosModelStorage.isFileVerified(part, spec.minValidBytes, verifiedExpected)) {
                part.delete()
                metaFile.delete()
                throw IOException(
                    "Invalid GGUF file header or unexpected size for ${spec.fileName}. Please retry."
                )
            }

            ZonosModelStorage.writeMeta(
                metaFile,
                ZonosFileMeta(expectedBytes = part.length(), etag = activeEtag, downloadedBytes = part.length())
            )
            promotePartToTarget(part, target)
        } finally {
            conn.disconnect()
        }
    }

    private fun promotePartToTarget(part: File, target: File) {
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }

    private fun estimateTotalBytes(): Long {
        val dir = ZonosModelStorage.modelsDir(applicationContext)
        return ZonosModelSpec.REQUIRED_FILES.sumOf { spec ->
            val target = File(dir, spec.fileName)
            val meta = ZonosModelStorage.readMeta(File(dir, "${spec.fileName}.meta.json"))
            when {
                target.exists() && target.length() >= spec.minValidBytes -> target.length()
                meta.expectedBytes > 0L -> meta.expectedBytes
                else -> spec.approxSizeBytes
            }
        }
    }

    private fun openWithRedirects(
        urlStr: String,
        resumeFrom: Long,
        ifRangeEtag: String
    ): OpenedStream {
        var currentUrl = urlStr
        for (hop in 0..MAX_REDIRECTS) {
            val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Lexora-Android/ZONOS3-Downloader")
                setRequestProperty("Accept-Encoding", "identity")
                if (resumeFrom > 0L) {
                    setRequestProperty("Range", "bytes=$resumeFrom-")
                    if (ifRangeEtag.isNotBlank() && !ifRangeEtag.startsWith("W/")) {
                        setRequestProperty("If-Range", ifRangeEtag)
                    }
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Redirect missing Location header")
                currentUrl = URI(currentUrl).resolve(loc).toString()
                continue
            }
            val contentLength = conn.contentLengthLong
            val contentRangeTotal = ZonosModelStorage.parseContentRangeTotal(conn.getHeaderField("Content-Range"))
            val etag = conn.getHeaderField("ETag").orEmpty()
            return OpenedStream(
                connection = conn,
                statusCode = code,
                contentLength = contentLength,
                contentRangeTotal = contentRangeTotal,
                etag = etag
            )
        }
        throw IOException("Too many redirects downloading $urlStr")
    }

    private fun ensureNotificationChannel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "ZONOS3-Mini Model Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Resumable offline voice model downloads"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun createForegroundInfo(
        fileName: String,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBps: Long,
        fileIndex: Int,
        fileCount: Int
    ): ForegroundInfo {
        val pct = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
        val speedText = if (speedBps > 0L) " • ${ZonosModelStorage.formatBytes(speedBps)}/s" else ""
        val progressText = "${ZonosModelStorage.formatBytes(downloadedBytes)} / ${ZonosModelStorage.formatBytes(totalBytes)}$speedText"
        val title = if (fileIndex > 0) "ZONOS3-Mini ($fileIndex/$fileCount): $fileName" else "ZONOS3-Mini Voice Models"

        val openIntent = PendingIntent.getActivity(
            applicationContext,
            NOTIFICATION_ID,
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_lexora_tile)
            .setContentTitle(title)
            .setContentText(progressText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setProgress(100, pct, totalBytes <= 0L)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun postCompletionNotification() {
        runCatching {
            val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_lexora_tile)
                .setContentTitle("ZONOS3-Mini models ready")
                .setContentText("All 3 GGUF files verified in offline storage (~1.16 GB).")
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(NOTIFICATION_ID + 1, notification)
        }
    }
}
