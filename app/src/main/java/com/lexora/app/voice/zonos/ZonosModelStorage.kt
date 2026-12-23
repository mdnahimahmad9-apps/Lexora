package com.lexora.app.voice.zonos

import android.content.Context
import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale

data class ZonosFileMeta(
    val expectedBytes: Long = -1L,
    val etag: String = "",
    val downloadedBytes: Long = 0L
)

data class ZonosFileStatus(
    val spec: ZonosModelFileSpec,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val isVerified: Boolean,
    val hasPartial: Boolean
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class ZonosStorageSnapshot(
    val files: List<ZonosFileStatus>,
    val freeDiskBytes: Long,
    val modelDirPath: String
) {
    val totalDownloadedBytes: Long = files.sumOf { it.downloadedBytes }
    val totalExpectedBytes: Long = files.sumOf { it.totalBytes }
    val allVerified: Boolean = files.all { it.isVerified }
    val hasAnyPartial: Boolean = files.any { it.hasPartial || (!allVerified && it.downloadedBytes > 0L) }
    val remainingBytes: Long = (totalExpectedBytes - totalDownloadedBytes).coerceAtLeast(0L)
    val requiredFreeBytes: Long = remainingBytes + ZonosModelSpec.FREE_SPACE_MARGIN_BYTES
    val hasEnoughSpace: Boolean = allVerified || freeDiskBytes <= 0L || freeDiskBytes >= requiredFreeBytes
    val overallProgress: Float
        get() = if (totalExpectedBytes > 0L) {
            (totalDownloadedBytes.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f
}

object ZonosModelStorage {

    fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, ZonosModelSpec.MODEL_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    fun targetFile(context: Context, spec: ZonosModelFileSpec): File =
        File(modelsDir(context), spec.fileName)

    fun partFile(context: Context, spec: ZonosModelFileSpec): File =
        File(modelsDir(context), "${spec.fileName}.part")

    fun metaFile(context: Context, spec: ZonosModelFileSpec): File =
        File(modelsDir(context), "${spec.fileName}.meta.json")

    fun speakerEmbeddingFile(context: Context): File =
        File(modelsDir(context), "target_speaker_emb.bin")

    fun readMeta(file: File): ZonosFileMeta {
        if (!file.exists()) return ZonosFileMeta()
        return runCatching {
            val json = JSONObject(file.readText())
            ZonosFileMeta(
                expectedBytes = json.optLong("expectedBytes", -1L),
                etag = json.optString("etag", ""),
                downloadedBytes = json.optLong("downloadedBytes", 0L)
            )
        }.getOrDefault(ZonosFileMeta())
    }

    fun writeMeta(file: File, meta: ZonosFileMeta) {
        runCatching {
            val json = JSONObject().apply {
                put("expectedBytes", meta.expectedBytes)
                put("etag", meta.etag)
                put("downloadedBytes", meta.downloadedBytes)
            }
            file.parentFile?.mkdirs()
            file.writeText(json.toString())
        }
    }

    fun hasGgufMagic(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return runCatching {
            val header = ByteArray(4)
            FileInputStream(file).use { input ->
                val read = input.read(header)
                read == 4 && header.contentEquals(ZonosModelSpec.GGUF_MAGIC)
            }
        }.getOrDefault(false)
    }

    fun isFileVerified(
        file: File,
        minValidBytes: Long,
        expectedBytes: Long = -1L
    ): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len < minValidBytes) return false
        if (expectedBytes > 0L && len != expectedBytes) return false
        return hasGgufMagic(file)
    }

    /** Parses HTTP Content-Range header like "bytes 100-999/1000" and returns total length, or -1. */
    fun parseContentRangeTotal(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1L
        val slash = contentRange.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= contentRange.length) return -1L
        val totalToken = contentRange.substring(slash + 1).trim()
        return if (totalToken == "*") -1L else totalToken.toLongOrNull() ?: -1L
    }

    fun getFreeDiskBytes(context: Context): Long {
        return runCatching {
            val dir = modelsDir(context)
            StatFs(dir.absolutePath).availableBytes
        }.getOrDefault(-1L)
    }

    fun inspectStatus(context: Context): ZonosStorageSnapshot {
        val dir = modelsDir(context)
        val statuses = ZonosModelSpec.REQUIRED_FILES.map { spec ->
            val target = File(dir, spec.fileName)
            val part = File(dir, "${spec.fileName}.part")
            val meta = readMeta(File(dir, "${spec.fileName}.meta.json"))
            val expected = if (meta.expectedBytes > 0L) meta.expectedBytes else spec.approxSizeBytes
            val verified = isFileVerified(target, spec.minValidBytes, meta.expectedBytes)
            when {
                verified -> {
                    val actual = target.length()
                    ZonosFileStatus(
                        spec = spec,
                        downloadedBytes = actual,
                        totalBytes = actual,
                        isVerified = true,
                        hasPartial = false
                    )
                }
                part.exists() && part.length() > 0L -> {
                    val partialLen = part.length()
                    ZonosFileStatus(
                        spec = spec,
                        downloadedBytes = partialLen.coerceAtMost(expected),
                        totalBytes = expected.coerceAtLeast(partialLen),
                        isVerified = false,
                        hasPartial = true
                    )
                }
                else -> {
                    ZonosFileStatus(
                        spec = spec,
                        downloadedBytes = 0L,
                        totalBytes = expected,
                        isVerified = false,
                        hasPartial = false
                    )
                }
            }
        }
        return ZonosStorageSnapshot(
            files = statuses,
            freeDiskBytes = getFreeDiskBytes(context),
            modelDirPath = dir.absolutePath
        )
    }

    fun areAllModelsReady(context: Context): Boolean = inspectStatus(context).allVerified

    fun deleteAllModels(context: Context): Boolean {
        val dir = modelsDir(context)
        var ok = true
        ZonosModelSpec.REQUIRED_FILES.forEach { spec ->
            listOf(
                File(dir, spec.fileName),
                File(dir, "${spec.fileName}.part"),
                File(dir, "${spec.fileName}.meta.json")
            ).forEach { f ->
                if (f.exists() && !f.delete()) ok = false
            }
        }
        return ok
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "—"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.ENGLISH, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.ENGLISH, "%.0f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.ENGLISH, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
