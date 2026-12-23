package com.lexora.app.voice

import android.content.Context
import com.lexora.app.security.LexoraHardwareCrypto
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object OwnerVoiceBiometricEngine {

    private const val PREFS_NAME = "lexora_voice_bio_prefs"
    private const val KEY_SPEAKER_LOCK = "owner_voice_lock_enabled"
    private const val KEY_MIN_COSINE = "owner_voice_min_cosine"
    private const val BIO_FILE_NAME = "owner_voice_bio.vbio"

    private val lock = Any()

    @Volatile
    private var extractor: SpeakerEmbeddingExtractor? = null

    @Volatile
    private var initFailed = false

    @Volatile
    private var cachedEmbeddings: List<FloatArray>? = null

    fun isVoiceLockEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SPEAKER_LOCK, false)

    fun setVoiceLockEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SPEAKER_LOCK, enabled).apply()
    }

    fun getVerificationThreshold(context: Context): Float =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_MIN_COSINE, 0.56f).coerceIn(0.40f, 0.85f)

    fun setVerificationThreshold(context: Context, threshold: Float) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_MIN_COSINE, threshold.coerceIn(0.40f, 0.85f)).apply()
    }

    fun getEnrolledCount(context: Context): Int = loadEmbeddings(context).size

    fun clearEnrollment(context: Context) {
        synchronized(lock) {
            cachedEmbeddings = emptyList()
            val f = bioFile(context)
            if (f.exists()) {
                runCatching {
                    val len = f.length().coerceAtMost(256 * 1024L).toInt()
                    if (len > 0) f.writeBytes(ByteArray(len))
                    f.delete()
                }
            }
            setVoiceLockEnabled(context, false)
        }
    }

    fun enrollOwnerVoice(context: Context, pcm16k: ShortArray): Boolean {
        val appCtx = context.applicationContext
        val emb = extractEmbedding(appCtx, pcm16k) ?: return false
        synchronized(lock) {
            val existing = loadEmbeddings(appCtx).takeLast(2)
            val updated = existing + listOf(emb)
            if (!saveEmbeddings(appCtx, updated)) return false
            cachedEmbeddings = updated
            return true
        }
    }

    /**
     * Verifies whether [pcm16k] matches the enrolled owner's voice print.
     * Returns Pair(verified, similarityScore). If Voice Lock is disabled or no enrollment exists, returns (true, 1.0f).
     */
    fun verifyOwnerVoice(context: Context, pcm16k: ShortArray): Pair<Boolean, Float> {
        val appCtx = context.applicationContext
        if (!isVoiceLockEnabled(appCtx)) return true to 1.0f
        val enrolled = loadEmbeddings(appCtx)
        if (enrolled.isEmpty()) return true to 1.0f

        val candidate = extractEmbedding(appCtx, pcm16k) ?: return false to 0.0f
        var bestCosine = -1.0f
        for (ref in enrolled) {
            val sim = cosineSimilarity(candidate, ref)
            if (sim > bestCosine) bestCosine = sim
        }
        val threshold = getVerificationThreshold(appCtx)
        return (bestCosine >= threshold) to bestCosine
    }

    fun extractEmbedding(context: Context, pcm16k: ShortArray): FloatArray? {
        if (pcm16k.size < 8000) return null // Require >= 0.5s speech for reliable embedding
        val ext = getOrCreateExtractor(context.applicationContext) ?: return null
        val floats = FloatArray(pcm16k.size) { i -> pcm16k[i].toFloat() / 32768.0f }

        val stream = ext.createStream()
        return try {
            stream.acceptWaveform(samples = floats, sampleRate = 16000)
            stream.inputFinished()
            if (!ext.isReady(stream)) return null
            val raw = ext.compute(stream)
            if (raw.isEmpty()) null else l2Normalize(raw)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { stream.release() }
        }
    }

    private fun getOrCreateExtractor(appCtx: Context): SpeakerEmbeddingExtractor? {
        extractor?.let { return it }
        if (initFailed) return null
        return synchronized(lock) {
            extractor?.let { return@synchronized it }
            if (!SherpaAssetModelManager.ensureSpeakerEmbedReady(appCtx)) {
                initFailed = true
                return@synchronized null
            }
            val modelFile = SherpaAssetModelManager.getSpeakerEmbedFile(appCtx)
            runCatching {
                val cfg = SpeakerEmbeddingExtractorConfig(
                    model = modelFile.absolutePath,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                SpeakerEmbeddingExtractor(assetManager = null, config = cfg)
            }.getOrNull().also {
                if (it == null) initFailed = true else extractor = it
            }
        }
    }

    private fun bioFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "voice_profiles").apply { mkdirs() }
        return File(dir, BIO_FILE_NAME)
    }

    private fun saveEmbeddings(context: Context, list: List<FloatArray>): Boolean {
        if (list.isEmpty()) return false
        val dim = list.first().size
        val totalFloats = 2 + (list.size * dim)
        val bb = ByteBuffer.allocate(totalFloats * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(list.size)
        bb.putInt(dim)
        for (vec in list) {
            for (v in vec) bb.putFloat(v)
        }
        val plain = bb.array()
        val encrypted = try {
            LexoraHardwareCrypto.encryptBytes(context.applicationContext, plain)
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        } ?: return false

        return runCatching {
            bioFile(context).writeBytes(encrypted)
            true
        }.getOrDefault(false)
    }

    private fun loadEmbeddings(context: Context): List<FloatArray> {
        cachedEmbeddings?.let { return it }
        val f = bioFile(context)
        if (!f.exists()) return emptyList<FloatArray>().also { cachedEmbeddings = it }
        val blob = runCatching { f.readBytes() }.getOrNull() ?: return emptyList()
        val plain = LexoraHardwareCrypto.decryptBytes(context.applicationContext, blob) ?: return emptyList()
        return try {
            if (plain.size < 16) return emptyList()
            val bb = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
            val count = bb.int.coerceIn(0, 10)
            val dim = bb.int.coerceIn(0, 2048)
            if (count == 0 || dim == 0 || plain.size < 8 + count * dim * 4) return emptyList()
            val out = ArrayList<FloatArray>(count)
            repeat(count) {
                val vec = FloatArray(dim) { bb.float }
                out.add(vec)
            }
            cachedEmbeddings = out
            out
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sq = 0.0
        for (v in vec) sq += (v * v).toDouble()
        val norm = sqrt(sq).toFloat()
        if (norm < 1e-6f) return vec
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0.0f
        var dot = 0.0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    fun release() {
        synchronized(lock) {
            runCatching { extractor?.release() }
            extractor = null
        }
    }
}
