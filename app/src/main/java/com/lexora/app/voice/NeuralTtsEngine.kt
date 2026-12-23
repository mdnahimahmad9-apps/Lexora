package com.lexora.app.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * App-internal offline neural voices (sherpa-onnx VITS).
 *
 * Bangla, English and Arabic each get their own model directory and their own
 * lazily-created engine, so a language that the phone's own TTS cannot speak
 * still plays with a full neural voice. Nothing leaves the device.
 */
object NeuralTtsEngine {

    const val BN = "bn"
    const val EN = "en"
    const val AR = "ar"

    private val createLock = Any()

    private val engines = ConcurrentHashMap<String, OfflineTts>()

    private val failed: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private val warmupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraNeuralTtsWarmup").apply { isDaemon = true }
    }

    private fun normalize(lang: String): String =
        lang.trim().lowercase(Locale.ENGLISH).take(2).let { code ->
            when {
                code == BN || code == AR || code == EN -> code
                else -> EN
            }
        }

    fun warmupAsync(context: Context) {
        val appCtx = context.applicationContext
        warmupExecutor.execute {
            runCatching { getOrCreate(appCtx, BN) }
            runCatching { getOrCreate(appCtx, EN) }
            runCatching { getOrCreate(appCtx, AR) }
        }
    }

    /** True while a neural voice for this language can still be loaded. */
    fun isAvailable(lang: String): Boolean {
        val key = normalize(lang)
        return engines.containsKey(key) || !failed.contains(key)
    }

    fun isAvailable(isBangla: Boolean): Boolean = isAvailable(if (isBangla) BN else EN)

    fun synthesizeToMonoShorts(
        context: Context,
        text: String,
        isBangla: Boolean,
        speed: Float = 1.0f
    ): Pair<Int, ShortArray>? =
        synthesizeToMonoShorts(context, text, if (isBangla) BN else EN, speed)

    /** Speaks [text] with the neural voice of [lang]. Null when unavailable. */
    fun synthesizeToMonoShorts(
        context: Context,
        text: String,
        lang: String,
        speed: Float = 1.0f
    ): Pair<Int, ShortArray>? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val appCtx = context.applicationContext
        val safeSpeed = speed.coerceIn(0.6f, 2.0f)
        val engine = getOrCreate(appCtx, normalize(lang)) ?: return null
        return synchronized(engine) { generateShorts(engine, clean, safeSpeed) }
    }

    private fun generateShorts(engine: OfflineTts, text: String, speed: Float): Pair<Int, ShortArray>? {
        return runCatching {
            val audio = engine.generate(text = text, sid = 0, speed = speed)
            val floats = audio.samples
            if (floats.isEmpty()) return@runCatching null
            val sr = audio.sampleRate.coerceIn(8000, 96000)
            val shorts = ShortArray(floats.size) { i ->
                (floats[i] * 32767.0f)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            sr to shorts
        }.getOrNull()
    }

    private fun modelDir(context: Context, lang: String): File? = when (lang) {
        BN -> SherpaAssetModelManager.getBanglaTtsDir(context)
        EN -> SherpaAssetModelManager.getEnglishTtsDir(context)
        AR -> SherpaAssetModelManager.getArabicTtsDir(context)
        else -> null
    }

    private fun ensureReady(context: Context, lang: String): Boolean = when (lang) {
        BN -> SherpaAssetModelManager.ensureBanglaTtsReady(context)
        EN -> SherpaAssetModelManager.ensureEnglishTtsReady(context)
        AR -> SherpaAssetModelManager.ensureArabicTtsReady(context)
        else -> false
    }

    private fun getOrCreate(context: Context, lang: String): OfflineTts? {
        engines[lang]?.let { return it }
        if (failed.contains(lang)) return null
        return synchronized(createLock) {
            engines[lang]?.let { return@synchronized it }
            if (failed.contains(lang)) return@synchronized null
            val dir = modelDir(context, lang)
            val engine = if (dir != null && ensureReady(context, lang)) buildVitsEngine(dir) else null
            if (engine == null) {
                failed.add(lang)
                null
            } else {
                engines[lang] = engine
                engine
            }
        }
    }

    private fun buildVitsEngine(modelDir: File): OfflineTts? = runCatching {
        val modelFile = File(modelDir, "model.onnx")
        val tokensFile = File(modelDir, "tokens.txt")
        if (!modelFile.exists() || !tokensFile.exists()) return@runCatching null

        val lexiconFile = File(modelDir, "lexicon.txt")
        val dataDir = File(modelDir, "espeak-ng-data")

        val vitsConfig = OfflineTtsVitsModelConfig(
            model = modelFile.absolutePath,
            lexicon = if (lexiconFile.exists()) lexiconFile.absolutePath else "",
            tokens = tokensFile.absolutePath,
            dataDir = if (dataDir.exists()) dataDir.absolutePath else ""
        )
        val modelConfig = OfflineTtsModelConfig(
            vits = vitsConfig,
            numThreads = 2,
            debug = false,
            provider = "cpu"
        )
        val ttsConfig = OfflineTtsConfig(
            model = modelConfig,
            maxNumSentences = 1,
            silenceScale = 0.2f
        )
        OfflineTts(assetManager = null, config = ttsConfig)
    }.getOrNull()

    fun releaseAll() {
        synchronized(createLock) {
            engines.values.forEach { engine -> runCatching { engine.release() } }
            engines.clear()
        }
    }
}
