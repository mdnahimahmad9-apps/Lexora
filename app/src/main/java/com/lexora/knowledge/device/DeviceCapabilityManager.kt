package com.lexora.knowledge.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Adaptive hardware-tier engine.
 *
 * Tier 1 (Standard, 4GB-6GB RAM): runs the ultra-light core (SQLite FTS5 +
 * static embeddings + Sherpa voice + on-demand OCR that is released after use).
 * Never loads multi-gigabyte LLMs.
 *
 * Tier 2 (High-RAM / Flagship, 8GB-12GB+ RAM + NPU/GPU): unlocks optional
 * on-demand LiteRT-LM strictly for natural query planning / intent splitting
 * and complex multimodal calendar reading - NEVER for generating unverified
 * facts.
 */
object DeviceCapabilityManager {

    enum class Tier { TIER1, TIER2 }

    @Volatile
    private var cachedTier: Tier? = null

    /** Total device RAM in bytes (best effort). */
    fun totalRamBytes(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem
    }

    fun isArm64(): Boolean =
        Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    /** 8 GB threshold for Tier 2. */
    private const val TIER2_MIN_RAM_BYTES: Long = 7L * 1024L * 1024L * 1024L

    fun tier(context: Context): Tier {
        cachedTier?.let { return it }
        val ram = totalRamBytes(context)
        val t = if (ram >= TIER2_MIN_RAM_BYTES && isArm64()) Tier.TIER2 else Tier.TIER1
        cachedTier = t
        return t
    }

    fun isTier2(context: Context): Boolean = tier(context) == Tier.TIER2

    fun reset() { cachedTier = null }
}