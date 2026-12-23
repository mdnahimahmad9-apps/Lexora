package com.lexora.app.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.concurrent.Executors

object NeuralTtsEngine {

    private val bnLock = Any()
    private val enLock = Any()
    private val warmupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraNeuralTtsWarmup").apply { isDaemon = true }
    }

    @Volatile
    private var banglaTts: OfflineTts? = null

    @Volatile
    private var englishTts: OfflineTts? = null

    @Volatile
    private var bnInitFailed = false

    @Volatile
    private var enInitFailed = false

    fun warmupAsync(context: Context) {
        val appCtx = context.applicationContext
        warmupExecutor.execute {
            runCatching { getOrCreateBanglaTts(appCtx) }
            runCatching { getOrCreateEnglishTts(appCtx) }
        }
    }

    fun isAvailable(isBangla: Boolean): Boolean =
        if (isBangla) banglaTts != null || !bnInitFailed else englishTts != null || !enInitFailed

    fun synthesizeToMonoShorts(
        context: Context,
        text: String,
        isBangla: Boolean,
        speed: Float = 1.0f
    ): Pair<Int, ShortArray>? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val appCtx = context.applicationContext
        val safeSpeed = speed.coerceIn(0.6f, 2.0f)

        return if (isBangla) {
            synchronized(bnLock) {
                val engine = getOrCreateBanglaTts(appCtx) ?: return@synchronized null
                generateShorts(engine, clean, safeSpeed)
            }
        } else {
            synchronized(enLock) {
                val engine = getOrCreateEnglishTts(appCtx) ?: return@synchronized null
                generateShorts(engine, clean, safeSpeed)
            }
        }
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

    private fun getOrCreateBanglaTts(context: Context): OfflineTts? {
        banglaTts?.let { return it }
        if (bnInitFailed) return null
        return synchronized(bnLock) {
            banglaTts?.let { return@synchronized it }
            val ready = SherpaAssetModelManager.ensureBanglaTtsReady(context)
            if (!ready) {
                bnInitFailed = true
                return@synchronized null
            }
            val dir = SherpaAssetModelManager.getBanglaTtsDir(context)
            buildVitsEngine(dir).also {
                if (it == null) bnInitFailed = true else banglaTts = it
            }
        }
    }

    private fun getOrCreateEnglishTts(context: Context): OfflineTts? {
        englishTts?.let { return it }
        if (enInitFailed) return null
        return synchronized(enLock) {
            englishTts?.let { return@synchronized it }
            val ready = SherpaAssetModelManager.ensureEnglishTtsReady(context)
            if (!ready) {
                enInitFailed = true
                return@synchronized null
            }
            val dir = SherpaAssetModelManager.getEnglishTtsDir(context)
            buildVitsEngine(dir).also {
                if (it == null) enInitFailed = true else englishTts = it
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
        synchronized(bnLock) {
            runCatching { banglaTts?.release() }
            banglaTts = null
        }
        synchronized(enLock) {
            runCatching { englishTts?.release() }
            englishTts = null
        }
    }
}
