package com.lexora.app.voice

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.util.Locale

object SherpaAssetModelManager {

    private const val ROOT_DIR_NAME = "lexora_offline_models_v1"
    private val initLock = Any()

    fun getRootDir(context: Context): File =
        File(context.applicationContext.filesDir, ROOT_DIR_NAME).apply { mkdirs() }

    fun getTesseractRootDir(context: Context): File =
        File(getRootDir(context), "tesseract")

    fun getBanglaTtsDir(context: Context): File =
        File(getRootDir(context), "tts_bn")

    fun getEnglishTtsDir(context: Context): File =
        File(getRootDir(context), "tts_en")

    fun getArabicTtsDir(context: Context): File =
        File(getRootDir(context), "tts_ar")

    fun getKwsDir(context: Context): File =
        File(getRootDir(context), "kws")

    fun getBanglaAsrDir(context: Context): File =
        File(getRootDir(context), "asr_bn")

    fun getSileroVadFile(context: Context): File =
        File(File(getRootDir(context), "vad"), "silero_vad.onnx")

    fun getSpeakerEmbedFile(context: Context): File =
        File(File(getRootDir(context), "speaker"), "speaker_embed.onnx")

    fun ensureTesseractReady(context: Context): Boolean = synchronized(initLock) {
        val tessRoot = getTesseractRootDir(context)
        val tessData = File(tessRoot, "tessdata")
        // v2: force re-copy so improved Bangla/Arabic models replace old copies.
        val marker = File(tessRoot, ".tess_ready_v2")
        val needed = listOf("ben.traineddata", "ara.traineddata", "eng.traineddata")
        val allExist = { needed.all { n -> File(tessData, n).let { it.exists() && it.length() > 100_000L } } }
        if (marker.exists() && allExist()) {
            return true
        }
        val ok = copyAssetTree(context.assets, "tessdata", tessData)
        if (ok && allExist()) {
            marker.writeText("2")
            true
        } else {
            false
        }
    }

    fun ensureBanglaTtsReady(context: Context): Boolean = synchronized(initLock) {
        val dir = getBanglaTtsDir(context)
        val marker = File(dir, ".tts_bn_ready_v1")
        if (marker.exists() && File(dir, "model.onnx").exists()) return true
        val ok = copyAssetTree(context.assets, "tts_bn", dir)
        if (ok && File(dir, "model.onnx").exists() && File(dir, "tokens.txt").exists()) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    fun ensureEnglishTtsReady(context: Context): Boolean = synchronized(initLock) {
        val dir = getEnglishTtsDir(context)
        val marker = File(dir, ".tts_en_ready_v1")
        if (marker.exists() && File(dir, "model.onnx").exists()) return true
        val ok = copyAssetTree(context.assets, "tts_en", dir)
        if (ok && File(dir, "model.onnx").exists() && File(dir, "tokens.txt").exists()) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    fun ensureArabicTtsReady(context: Context): Boolean = synchronized(initLock) {
        val dir = getArabicTtsDir(context)
        val marker = File(dir, ".tts_ar_ready_v1")
        if (marker.exists() && File(dir, "model.onnx").exists()) return true
        val ok = copyAssetTree(context.assets, "tts_ar", dir)
        if (ok && File(dir, "model.onnx").exists() && File(dir, "tokens.txt").exists()) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    fun ensureKwsReady(context: Context): Boolean = synchronized(initLock) {
        val dir = getKwsDir(context)
        val marker = File(dir, ".kws_ready_v1")
        val kwFile = File(dir, "lexora_keywords.txt")
        if (marker.exists() && File(dir, "encoder.onnx").exists() && kwFile.exists()) return true
        val ok = copyAssetTree(context.assets, "kws", dir)
        if (ok && File(dir, "encoder.onnx").exists() && File(dir, "tokens.txt").exists()) {
            buildValidKwsKeywordsFile(File(dir, "tokens.txt"), kwFile)
            if (kwFile.exists() && kwFile.length() > 0L) {
                marker.writeText("1")
                return true
            }
        }
        false
    }

    fun ensureBanglaAsrReady(context: Context): Boolean = synchronized(initLock) {
        val dir = getBanglaAsrDir(context)
        val marker = File(dir, ".asr_bn_ready_v1")
        if (marker.exists() && File(dir, "encoder.onnx").exists()) return true
        val ok = copyAssetTree(context.assets, "asr_bn", dir)
        if (ok && File(dir, "encoder.onnx").exists() && File(dir, "tokens.txt").exists()) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    fun ensureSileroVadReady(context: Context): Boolean = synchronized(initLock) {
        val vadDir = File(getRootDir(context), "vad")
        val marker = File(vadDir, ".vad_ready_v1")
        val model = File(vadDir, "silero_vad.onnx")
        if (marker.exists() && model.exists() && model.length() > 1024L) return true
        val ok = copyAssetTree(context.assets, "vad", vadDir)
        if (ok && model.exists() && model.length() > 1024L) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    fun ensureSpeakerEmbedReady(context: Context): Boolean = synchronized(initLock) {
        val spkDir = File(getRootDir(context), "speaker")
        val marker = File(spkDir, ".spk_ready_v1")
        val model = File(spkDir, "speaker_embed.onnx")
        if (marker.exists() && model.exists() && model.length() > 1024L) return true
        val ok = copyAssetTree(context.assets, "speaker", spkDir)
        if (ok && model.exists() && model.length() > 1024L) {
            marker.writeText("1")
            true
        } else {
            false
        }
    }

    private fun buildValidKwsKeywordsFile(tokensFile: File, outKeywordsFile: File) {
        val validTokens = HashSet<String>(1024)
        runCatching {
            tokensFile.forEachLine { line ->
                val tok = line.trim().split(Regex("\\s+")).firstOrNull()
                if (!tok.isNullOrEmpty()) validTokens.add(tok)
            }
        }
        if (validTokens.isEmpty()) return

        val phrases = listOf(
            "HEY LEXORA" to "@Hey_Lexora",
            "OKAY LEXORA" to "@Okay_Lexora",
            "LEXORA" to "@Lexora",
            "HEY ORION" to "@Hey_Orion",
            "OKAY LEXORA NOW" to "@Okay_Lexora_Now"
        )

        val lines = mutableListOf<String>()
        for ((phrase, tag) in phrases) {
            val tokenized = tokenizeBpeGreedy(phrase, validTokens)
            if (tokenized != null) {
                lines.add("$tokenized :2.2 #0.35 $tag")
            }
        }
        if (lines.isNotEmpty()) {
            outKeywordsFile.writeText(lines.joinToString("\n") + "\n")
        }
    }

    private fun tokenizeBpeGreedy(phrase: String, validTokens: Set<String>): String? {
        val words = phrase.trim().uppercase(Locale.ENGLISH).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val outPieces = mutableListOf<String>()
        val spMark = "\u2581"

        for (w in words) {
            val candidate = "$spMark$w"
            var idx = 0
            while (idx < candidate.length) {
                var matched: String? = null
                for (end in candidate.length downTo (idx + 1)) {
                    val sub = candidate.substring(idx, end)
                    if (sub in validTokens) {
                        matched = sub
                        break
                    }
                }
                if (matched == null) return null
                outPieces.add(matched)
                idx += matched.length
            }
        }
        return outPieces.joinToString(" ")
    }

    private fun copyAssetTree(am: AssetManager, assetPath: String, dest: File): Boolean = runCatching {
        val list = am.list(assetPath)
        if (list.isNullOrEmpty()) {
            dest.parentFile?.mkdirs()
            am.open(assetPath).use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
        } else {
            dest.mkdirs()
            for (child in list) {
                copyAssetTree(am, "$assetPath/$child", File(dest, child))
            }
        }
        true
    }.getOrDefault(false)
}
