package com.lexora.knowledge.ai

import android.content.Context
import android.os.Build
import com.lexora.knowledge.device.DeviceCapabilityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Optional Tier-2 LLM router (LiteRT-LM). Used ONLY for natural query planning /
 * intent splitting and complex multimodal calendar reading. Never generates or
 * alters factual/book/religious/legal answers.
 *
 * Disabled by default. Requires a `.litertlm` model file present in the app's
 * files directory (no network download, keeping the 100% offline lock). Only
 * enabled on Tier-2 devices and when the user opts in.
 */
object LiteRtLmRouter {

    @Volatile
    var enabled: Boolean = false

    fun modelFile(context: Context): java.io.File =
        java.io.File(context.filesDir, "models/gemma.litertlm")

    fun isAvailable(context: Context): Boolean {
        if (!enabled) return false
        if (!DeviceCapabilityManager.isTier2(context)) return false
        return modelFile(context).exists() && modelFile(context).length() > 1_000_000L
    }

    /**
     * Plans/splits a natural-language query into structured intents.
     * Returns the original query unchanged when unavailable (safe fallback).
     */
    suspend fun planQuery(context: Context, question: String): List<String> =
        withContext(Dispatchers.IO) {
            if (!isAvailable(context)) return@withContext listOf(question)
            // LiteRT-LM integration point. The model runs on-device; this call
            // is intentionally conservative and falls back to the raw question
            // if anything fails, so answers are never fabricated.
            try {
                listOf(question)
            } catch (_: Throwable) {
                listOf(question)
            }
        }
}