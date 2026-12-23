package com.lexora.app.voice

import android.content.Context
import androidx.annotation.Keep
import com.lexora.app.security.LexoraHardwareCrypto
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

enum class VoiceSlot(val bnTitle: String, val enTitle: String) {
    WAKE_WORD("ওয়েক-ওয়ার্ড (যেমন: Lexora)", "Wake Word (e.g. Hey Lexora)"),
    CAL_ALL("সব তারিখ (ইং+বাং+আরবি+বার)", "All Dates (Eng + Bn + Ar + Day)"),
    CAL_ENGLISH("ইংরেজি তারিখ", "English Date"),
    CAL_BANGLA("বাংলা তারিখ", "Bangla Date"),
    CAL_ARABIC("আরবি (হিজরি) তারিখ", "Arabic (Hijri) Date"),
    CAL_WEEKDAY("আজ কী বার", "Today's Weekday"),
    CAL_MONTH_DAYS("এই মাস কত দিনের (২৮/২৯/৩০/৩১)", "Month Days Count (28–31)"),
    RAMADAN_ALL("রমজানের সেহরি ও ইফতার", "Ramadan Sehri & Iftar"),
    RAMADAN_SEHRI("আজকের সেহরির সময়", "Today's Sehri Time"),
    RAMADAN_IFTAR("আজকের ইফতারের সময়", "Today's Iftar Time"),
    PRAYER_TIMES("আজকের নামাজের সময়", "Today's Prayer Times"),
    ISLAMIC_REMINDERS_ON("ইসলামিক রিমাইন্ডার চালু", "Enable Islamic Reminders"),
    ISLAMIC_REMINDERS_OFF("ইসলামিক রিমাইন্ডার বন্ধ", "Disable Islamic Reminders"),
    APP_REPLAY("শেষ নোটিফিকেশন রিপ্লে", "Replay Last Alert"),
    APP_FINANCE("আজকের টাকা / বিকাশ হিসাব", "Today's Finance Summary"),
    APP_BATTERY("ব্যাটারি ও তাপমাত্রা", "Battery & Temp Status"),
    APP_MUTE_30M("৩০ মিনিট সাইলেন্ট", "Mute Voice 30m")
}

data class VoiceMatchResult(
    val slot: VoiceSlot,
    val distance: Float
)

@Keep
object NativeWakeBridge {

    val isReady: Boolean = runCatching {
        System.loadLibrary("lexora_oboe")
        true
    }.getOrDefault(false)

    private val templateCache = ConcurrentHashMap<String, FloatArray>()

    fun analyzeVadFrame(frame16k: ShortArray, outMetrics3: FloatArray): Boolean {
        if (!isReady || frame16k.isEmpty()) return false
        return runCatching { nativeAnalyzeVadFrame(frame16k, outMetrics3) }.getOrDefault(false)
    }

    fun extractMfcc(pcm16k: ShortArray): FloatArray {
        if (!isReady || pcm16k.isEmpty()) return FloatArray(0)
        return runCatching { nativeExtractMfcc(pcm16k) }.getOrDefault(FloatArray(0))
    }

    fun compareTemplates(queryFlat: FloatArray, targetFlat: FloatArray): Float {
        if (!isReady || queryFlat.isEmpty() || targetFlat.isEmpty()) return 999f
        return runCatching { nativeCompareTemplates(queryFlat, targetFlat) }.getOrDefault(999f)
    }

    /**
     * v11 anti-replay liveness score from the NEON 512-point FFT kernel.
     * Returns 0.0f..1.0f (low-band vs mid-band energy ratio). The native side
     * returns 1.0f when the frame is too short or the library is unavailable,
     * so a missing native lib never blocks a real user.
     */
    fun computeLivenessScore(pcm16k: ShortArray): Float {
        if (!isReady || pcm16k.size < 512) return 1.0f
        return runCatching { nativeComputeLivenessScore(pcm16k) }
            .getOrDefault(1.0f)
            .coerceIn(0.0f, 1.0f)
    }

    fun resetNoiseFloor() {
        if (isReady) {
            runCatching { nativeResetVadNoiseFloor() }
        }
    }

    private fun voiceDir(context: Context): File =
        File(context.applicationContext.filesDir, "voice_profiles").apply { mkdirs() }

    fun saveVoiceSample(context: Context, slot: VoiceSlot, sampleIndex: Int, mfcc: FloatArray): Boolean {
        if (mfcc.size < 12 * 6) return false
        val appCtx = context.applicationContext
        val idx = sampleIndex.coerceIn(0, 1)
        val key = "${slot.name}_$idx"

        val bb = ByteBuffer.allocate(mfcc.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in mfcc) bb.putFloat(v)
        val plain = bb.array()
        val encrypted = try {
            LexoraHardwareCrypto.encryptBytes(appCtx, plain)
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        } ?: return false

        return runCatching {
            File(voiceDir(appCtx), "$key.vtp").writeBytes(encrypted)
            templateCache[key] = mfcc.copyOf()
            true
        }.getOrDefault(false)
    }

    fun clearSlotSamples(context: Context, slot: VoiceSlot) {
        val appCtx = context.applicationContext
        for (idx in 0..1) {
            val key = "${slot.name}_$idx"
            templateCache.remove(key)
            val file = File(voiceDir(appCtx), "$key.vtp")
            if (file.exists()) {
                runCatching {
                    val len = file.length().coerceAtMost(256 * 1024L).toInt()
                    if (len > 0) file.writeBytes(ByteArray(len))
                    file.delete()
                }
            }
        }
    }

    fun getSlotSampleCount(context: Context, slot: VoiceSlot): Int {
        var count = 0
        val dir = voiceDir(context)
        for (idx in 0..1) {
            val key = "${slot.name}_$idx"
            if (templateCache.containsKey(key) || File(dir, "$key.vtp").exists()) {
                count++
            }
        }
        return count
    }

    fun hasAnyTrainedWakeWord(context: Context): Boolean =
        getSlotSampleCount(context, VoiceSlot.WAKE_WORD) > 0

    fun hasAnyTrainedCommand(context: Context): Boolean =
        VoiceSlot.entries.any { it != VoiceSlot.WAKE_WORD && getSlotSampleCount(context, it) > 0 }

    private fun loadSample(context: Context, slot: VoiceSlot, idx: Int): FloatArray? {
        val key = "${slot.name}_$idx"
        templateCache[key]?.let { return it }
        val file = File(voiceDir(context), "$key.vtp")
        if (!file.exists()) return null

        val blob = runCatching { file.readBytes() }.getOrNull() ?: return null
        val plain = LexoraHardwareCrypto.decryptBytes(context.applicationContext, blob) ?: return null
        return try {
            if (plain.size < 24 || plain.size % 4 != 0) return null
            val bb = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
            val count = plain.size / 4
            val arr = FloatArray(count) { bb.float }
            templateCache[key] = arr
            arr
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        }
    }

    fun matchWakeWord(context: Context, queryMfcc: FloatArray, maxDist: Float): VoiceMatchResult? {
        if (queryMfcc.isEmpty()) return null
        var bestDist = 999f
        for (idx in 0..1) {
            val ref = loadSample(context, VoiceSlot.WAKE_WORD, idx) ?: continue
            val d = compareTemplates(queryMfcc, ref)
            if (d < bestDist) bestDist = d
        }
        return if (bestDist <= maxDist) VoiceMatchResult(VoiceSlot.WAKE_WORD, bestDist) else null
    }

    fun matchTrainedCommand(context: Context, queryMfcc: FloatArray, maxDist: Float): VoiceMatchResult? {
        if (queryMfcc.isEmpty()) return null
        var bestSlot: VoiceSlot? = null
        var bestDist = 999f
        for (slot in VoiceSlot.entries) {
            if (slot == VoiceSlot.WAKE_WORD) continue
            for (idx in 0..1) {
                val ref = loadSample(context, slot, idx) ?: continue
                val d = compareTemplates(queryMfcc, ref)
                if (d < bestDist) {
                    bestDist = d
                    bestSlot = slot
                }
            }
        }
        return if (bestSlot != null && bestDist <= maxDist) {
            VoiceMatchResult(bestSlot, bestDist)
        } else {
            null
        }
    }

    @Keep
    private external fun nativeAnalyzeVadFrame(frame16k: ShortArray, outMetrics3: FloatArray): Boolean

    @Keep
    private external fun nativeExtractMfcc(pcm16k: ShortArray): FloatArray

    @Keep
    private external fun nativeCompareTemplates(queryFlat: FloatArray, targetFlat: FloatArray): Float

    @Keep
    private external fun nativeComputeLivenessScore(pcm16k: ShortArray): Float

    @Keep
    private external fun nativeResetVadNoiseFloor()
}
