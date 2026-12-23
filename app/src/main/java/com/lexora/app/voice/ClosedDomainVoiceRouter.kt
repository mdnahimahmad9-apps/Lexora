package com.lexora.app.voice

import android.content.Context
import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.engine.LexoraStateHub
import com.lexora.app.service.ImmortalKeepAliveService
import com.lexora.app.widget.LexoraWidgetProvider
import java.util.Locale

data class VoiceAnswerPayload(
    val text: String,
    val isBangla: Boolean,
    val slot: VoiceSlot
)

object ClosedDomainVoiceRouter {

    private val wakeTokens = listOf(
        "lexora", "নেক্সোরা", "নেক্সরা", "নেকসোরা", "নেক্সোড়া",
        "lexora", "orion", "aurion", "areon",
        "অরিওন", "ওরিওন", "আরিওন", "অরিয়ন", "অরিঅন"
    )

    private val externalBlockTerms = listOf(
        "youtube", "google", "facebook", "weather", "news", "song", "music", "cricket", "football",
        "ইউটিউব", "গুগল", "ফেসবুক", "আবহাওয়া", "আবহাওয়া", "খবর", "গান", "খেলা", "ভিডিও",
        "how are you", "কেমন আছো", "কেমন আছেন"
    )

    fun containsWakeWord(rawText: String): Boolean {
        val lower = rawText.trim().lowercase(Locale.ENGLISH)
        return wakeTokens.any { lower.contains(it) }
    }

    fun stripWakeWords(rawText: String): String {
        var out = rawText.trim()
        for (w in wakeTokens) {
            out = out.replace(Regex("(?i)\\b${Regex.escape(w)}\\b"), " ")
                .replace(w, " ")
        }
        return out.replace(Regex("\\s+"), " ").trim()
    }

    fun classifySpokenText(rawText: String, requireWakeWord: Boolean = false): VoiceSlot? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ENGLISH)

        if (requireWakeWord && !containsWakeWord(lower)) {
            return null
        }

        if (externalBlockTerms.any { lower.contains(it) }) {
            return null
        }

        val hasArabic = lower.contains("আরবি") || lower.contains("আরবী") ||
            lower.contains("হিজরি") || lower.contains("হিজরী") ||
            lower.contains("arabic") || lower.contains("arbi") || lower.contains("hijri")

        val hasBangla = lower.contains("বাংলা") || lower.contains("বঙ্গাব্দ") ||
            lower.contains("bangla") || lower.contains("bengali")

        val hasEnglish = lower.contains("ইংরেজি") || lower.contains("ইংলিশ") ||
            lower.contains("english") || lower.contains("ingreji") || lower.contains("gregorian")

        val hasMonthDays = lower.contains("কত দিনের") || lower.contains("কয় দিনের") ||
            lower.contains("কত দিন") || lower.contains("কয় দিন") ||
            lower.contains("মাস কত") || lower.contains("২৮") || lower.contains("২৯") ||
            lower.contains("৩০") || lower.contains("৩১") ||
            lower.contains("how many days") || lower.contains("month days") ||
            lower.contains("month length") || lower.contains("days in month")

        val hasWeekday = lower.contains("কী বার") || lower.contains("কি বার") ||
            lower.contains("কোন বার") || lower.contains("বার কি") || lower.contains("বার কী") ||
            lower.contains("what day") || lower.contains("which day") || lower.contains("weekday")

        val hasDateWord = lower.contains("তারিখ") || lower.contains("কয় তারিখ") ||
            lower.contains("কত তারিখ") || lower.contains("date") ||
            lower.contains("tarikh") || lower.contains("calendar") || lower.contains("ক্যালেন্ডার")

        val hasAll = lower.contains("সব তারিখ") || lower.contains("সবগুলো") ||
            lower.contains("all date") || lower.contains("full date")

        val calendarCount = listOf(hasArabic, hasBangla, hasEnglish).count { it }
        if (hasAll || calendarCount >= 2) return VoiceSlot.CAL_ALL
        if (hasArabic) return VoiceSlot.CAL_ARABIC
        if (hasBangla) return VoiceSlot.CAL_BANGLA
        if (hasEnglish) return VoiceSlot.CAL_ENGLISH
        if (hasMonthDays) return VoiceSlot.CAL_MONTH_DAYS
        if (hasWeekday) return VoiceSlot.CAL_WEEKDAY
        if (hasDateWord) return VoiceSlot.CAL_ALL

        if (lower.contains("শেষ মেসেজ") || lower.contains("আবার বল") ||
            lower.contains("রিপ্লে") || lower.contains("replay") ||
            lower.contains("last message") || lower.contains("last notification") ||
            lower.contains("repeat")
        ) {
            return VoiceSlot.APP_REPLAY
        }

        if (lower.contains("বিকাশ") || lower.contains("নগদ") || lower.contains("টাকা") ||
            lower.contains("হিসাব") || lower.contains("খরচ") || lower.contains("আয়") ||
            lower.contains("আয়") || lower.contains("finance") || lower.contains("money") ||
            lower.contains("bkash") || lower.contains("nagad") || lower.contains("balance")
        ) {
            return VoiceSlot.APP_FINANCE
        }

        if (lower.contains("ব্যাটারি") || lower.contains("চার্জ") ||
            lower.contains("তাপমাত্রা") || lower.contains("battery") || lower.contains("charge")
        ) {
            return VoiceSlot.APP_BATTERY
        }

        if (lower.contains("৩০ মিনিট") || lower.contains("চুপ") ||
            lower.contains("মিউট") || lower.contains("সাইলেন্ট") ||
            lower.contains("mute") || lower.contains("snooze")
        ) {
            return VoiceSlot.APP_MUTE_30M
        }

        return null
    }

    /**
     * Unified voice resolver for 24/7 wake service:
     * 1) Ignores out-of-domain external chatter.
     * 2) Resolves Calendar & Internal App intents instantaneously.
     */
    fun resolveVoiceQuery(
        context: Context,
        rawText: String,
        requireWakeWord: Boolean = false
    ): VoiceAnswerPayload? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        if (requireWakeWord && !containsWakeWord(trimmed)) return null

        val cleaned = stripWakeWords(trimmed).ifEmpty { trimmed }
        val lower = cleaned.lowercase(Locale.ENGLISH)
        if (externalBlockTerms.any { lower.contains(it) }) return null

        val directSlot = classifySpokenText(cleaned, requireWakeWord = false)
        if (directSlot != null) {
            // Reply in the language of the question: Bangla question gets Bangla answer.
            val queryHasBangla = cleaned.any { it in '\u0980'..'\u09FF' }
            val queryHasLatin = cleaned.any { it in 'A'..'Z' || it in 'a'..'z' }
            val forceBangla = if (queryHasBangla) true else if (queryHasLatin) false else null
            return resolveSpokenResponse(context, directSlot, forceBangla)
        }

        return null
    }

    fun resolveSpokenResponse(context: Context, slot: VoiceSlot, forceBangla: Boolean? = null): VoiceAnswerPayload {
        val appCtx = context.applicationContext
        val prefs = LexoraPrefs(appCtx)
        val isBn = forceBangla ?: (prefs.appLanguage == "bn")

        return when (slot) {
            VoiceSlot.WAKE_WORD -> {
                val msg = if (isBn) "হ্যাঁ, বলুন।" else "Yes, listening."
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.CAL_ALL,
            VoiceSlot.CAL_ENGLISH,
            VoiceSlot.CAL_BANGLA,
            VoiceSlot.CAL_ARABIC,
            VoiceSlot.CAL_WEEKDAY,
            VoiceSlot.CAL_MONTH_DAYS -> {
                val info = ApexCalendarEngine.today(appCtx)
                val like = when (slot) {
                    VoiceSlot.CAL_ENGLISH -> ApexCalendarEngine.VoiceSlotLike.ENGLISH
                    VoiceSlot.CAL_BANGLA -> ApexCalendarEngine.VoiceSlotLike.BANGLA
                    VoiceSlot.CAL_ARABIC -> ApexCalendarEngine.VoiceSlotLike.HIJRI
                    VoiceSlot.CAL_WEEKDAY -> ApexCalendarEngine.VoiceSlotLike.WEEKDAY
                    VoiceSlot.CAL_MONTH_DAYS -> ApexCalendarEngine.VoiceSlotLike.MONTH_DAYS
                    else -> ApexCalendarEngine.VoiceSlotLike.ALL
                }
                val msg = ApexCalendarEngine.buildVoiceAnswer(info, like, isBn)
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.APP_REPLAY -> {
                val last = prefs.lastSpokenText
                if (last.isBlank()) {
                    val msg = if (isBn) "এখনো কোনো নোটিফিকেশন পড়া হয়নি।" else "No recent notification spoken yet."
                    VoiceAnswerPayload(msg, isBn, slot)
                } else {
                    VoiceAnswerPayload(last, prefs.lastSpokenBangla, slot)
                }
            }
            VoiceSlot.APP_FINANCE -> {
                val (inAmt, outAmt) = prefs.getTodayFinanceSummary()
                val net = inAmt - outAmt
                val msg = if (isBn) {
                    "আজকের হিসাব: আয় ${inAmt.toInt()} টাকা, খরচ ${outAmt.toInt()} টাকা, এবং নিট ব্যালেন্স ${net.toInt()} টাকা।"
                } else {
                    "Today's finance: received ${inAmt.toInt()} Taka, spent ${outAmt.toInt()} Taka, net ${net.toInt()} Taka."
                }
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.APP_BATTERY -> {
                val tel = LexoraStateHub.telemetry.value
                val msg = if (isBn) {
                    val chg = if (tel.isCharging) "চার্জিং চলছে" else "চার্জারে নেই"
                    "ব্যাটারি ${tel.batteryPct} শতাংশ, তাপমাত্রা ${tel.batteryTempC} ডিগ্রি সেলসিয়াস, এবং $chg।"
                } else {
                    val chg = if (tel.isCharging) "charging" else "not charging"
                    "Battery is ${tel.batteryPct} percent at ${tel.batteryTempC} degrees Celsius, currently $chg."
                }
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.APP_MUTE_30M -> {
                prefs.pausedUntilMs = System.currentTimeMillis() + 30 * 60_000L
                LexoraStateHub.updateTelemetry { it.copy(diagMsg = "Snoozed 30m via Voice") }
                ImmortalKeepAliveService.refreshNotification(appCtx)
                LexoraWidgetProvider.refreshAll(appCtx)
                val msg = if (isBn) "৩০ মিনিটের জন্য নোটিফিকেশন ভয়েস সাইলেন্ট করা হলো।" else "Voice alerts muted for 30 minutes."
                VoiceAnswerPayload(msg, isBn, slot)
            }
        }
    }
}
