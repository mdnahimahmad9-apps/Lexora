package com.lexora.app.voice

import android.content.Context
import com.lexora.app.calendar.ApexCalendarEngine
import com.lexora.app.calendar.IslamicReminderEngine
import com.lexora.app.calendar.IslamicReminderScheduler
import com.lexora.app.calendar.RamadanCalendarEngine
import com.lexora.app.calendar.TripleCalendarEngine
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

        val hasRamadan = lower.contains("রমজান") || lower.contains("রামাদান") || lower.contains("রোজা") ||
            lower.contains("রোজার") || lower.contains("রোজায়") || lower.contains("রোজায়") ||
            lower.contains("সেহরি") || lower.contains("সেহরী") || lower.contains("ইফতার") ||
            lower.contains("ramadan") || lower.contains("ramzan") || lower.contains("sehri") ||
            lower.contains("seheri") || lower.contains("suhoor") || lower.contains("iftar") || lower.contains("roja")
        val hasPrayerWord = lower.contains("নামাজ") || lower.contains("নামায") ||
            lower.contains("সলাত") || lower.contains("ফজর") || lower.contains("জোহর") ||
            lower.contains("যোহর") || lower.contains("আসর") || lower.contains("মাগরিব") ||
            lower.contains("মাগরীব") || lower.contains("এশা") || lower.contains("ইশা") ||
            lower.contains("জুমা") || lower.contains("জুম্মা") ||
            lower.contains("prayer") || lower.contains("namaz") || lower.contains("salah") ||
            lower.contains("salat") || lower.contains("fajr") || lower.contains("dhuhr") ||
            lower.contains("asr") || lower.contains("maghrib") || lower.contains("isha") ||
            lower.contains("jummah") || lower.contains("jumma")
        val hasIslamicReminderWord = lower.contains("রিমাইন্ডার") ||
            lower.contains("মনে করিয়ে") || lower.contains("মনে করিয়ে") ||
            lower.contains("reminder") || lower.contains("remind")
        val turnOff = lower.contains("বন্ধ") || lower.contains("অফ") || lower.contains("off") ||
            lower.contains("disable") || lower.contains("stop")
        val turnOn = lower.contains("চালু") || lower.contains("অন কর") || lower.contains("on কর") ||
            lower.contains("turn on") || lower.contains("enable") || lower.contains("start")
        val hasIslamicContext = hasRamadan || hasPrayerWord || lower.contains("ইসলামিক") ||
            lower.contains("islamic") || lower.contains("সলামি") || lower.contains("ইসলামী")
        if (hasIslamicReminderWord && hasIslamicContext && (turnOff || turnOn)) {
            return if (turnOff) VoiceSlot.ISLAMIC_REMINDERS_OFF else VoiceSlot.ISLAMIC_REMINDERS_ON
        }

        if (hasRamadan) {
            if (lower.contains("সেহরি") || lower.contains("সেহরী") || lower.contains("sehri") ||
                lower.contains("seheri") || lower.contains("suhoor")
            ) {
                return VoiceSlot.RAMADAN_SEHRI
            }
            if (lower.contains("ইফতার") || lower.contains("iftar")) {
                return VoiceSlot.RAMADAN_IFTAR
            }
            return VoiceSlot.RAMADAN_ALL
        }

        if (hasPrayerWord) return VoiceSlot.PRAYER_TIMES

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

        val lowerClean = cleaned.lowercase(Locale.ENGLISH)
        val looksLikeCalendarQa = listOf(
            "ছুটি", "বন্ধ", "holiday", "vacation", "leave", "off day",
            "কোন মাস", "কোন কোন মাস", "চলছে", "which month", "what month",
            "আগামীকাল", "কালকে", "গতকাল", "পরশু", "tomorrow", "yesterday",
            "তারিখ", "date", "tarikh", "কী বার", "কি বার", "কোন বার", "weekday",
            "কত দিন", "কয় দিন", "কয় দিন", "how many days", "days in",
            "বাংলা", "বঙ্গাব্দ", "bangla", "আরবি", "আরবী", "হিজরি", "হিজরী", "hijri",
            "ইংরেজি", "english", "ক্যালেন্ডার", "calendar"
        ).any { lowerClean.contains(it) } &&
            !listOf("নামাজ", "ফজর", "যোহর", "আসর", "মাগরিব", "ইশা", "prayer", "সেহরি", "ইফতার", "রমজান", "sehri", "iftar", "ramadan")
                .any { lowerClean.contains(it) }

        val looksLikeRamadanQa = listOf(
            "সেহরি", "সাহরি", "ইফতার", "রমজান", "রামাদান", "রোজা", "রোযা", "কদর",
            "sehri", "suhoor", "iftar", "ramadan", "ramazan", "qadr"
        ).any { lowerClean.contains(it) || cleaned.contains(it) }
        val looksLikePrayerQa = listOf(
            "নামাজ", "নামায", "ফজর", "যোহর", "জোহর", "আসর", "মাগরিব", "এশা", "ইশা", "জুমা",
            "prayer", "salat", "salah", "fajr", "dhuhr", "zuhr", "asr", "maghrib", "isha", "jumuah"
        ).any { lowerClean.contains(it) || cleaned.contains(it) }

        val queryHasBangla = cleaned.any { it in '\u0980'..'\u09FF' }
        val queryHasLatin = cleaned.any { it in 'A'..'Z' || it in 'a'..'z' }
        val resolvedIsBn = if (queryHasBangla) true else if (queryHasLatin) false else (LexoraPrefs(context.applicationContext).appLanguage == "bn")

        if (looksLikeRamadanQa) {
            val msg = RamadanCalendarEngine.answerQuestion(context.applicationContext, cleaned, defaultIsBn = resolvedIsBn)
            return VoiceAnswerPayload(msg, resolvedIsBn, VoiceSlot.RAMADAN_ALL)
        }
        if (looksLikePrayerQa && !listOf("বন্ধ", "চালু", "off", "on", "disable", "enable").any { lowerClean.contains(it) || cleaned.contains(it) }) {
            val msg = IslamicReminderEngine.buildPrayerAnswer(context.applicationContext, cleaned, resolvedIsBn)
            return VoiceAnswerPayload(msg, resolvedIsBn, VoiceSlot.PRAYER_TIMES)
        }

        val hasSpecificDateOrRichQuery = looksLikeCalendarQa && (
            Regex("[0-9০-৯]{1,2}\\s*(তারিখ|তারিখে|তারিখের|st|nd|rd|th|/|-|জানু|ফেব্রু|মার্চ|এপ্রিল|মে|জুন|জুলাই|আগস্ট|সেপ্টে|অক্টো|নভে|ডিসে|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)").containsMatchIn(lowerClean) ||
            listOf("ছুটি", "বন্ধ", "holiday", "vacation", "কোন মাস", "কোন কোন মাস", "চলছে", "which month", "আগামীকাল", "কালকে", "গতকাল", "পরশু", "tomorrow", "yesterday", "আগামী", "next").any { lowerClean.contains(it) }
        )

        if (hasSpecificDateOrRichQuery) {
            val msg = com.lexora.app.calendar.CalendarQuestionAnswerer.answer(context.applicationContext, cleaned, defaultIsBn = resolvedIsBn)
            return VoiceAnswerPayload(msg, resolvedIsBn, VoiceSlot.CAL_ALL)
        }

        val directSlot = classifySpokenText(cleaned, requireWakeWord = false)
        if (directSlot != null) {
            val forceBangla = if (queryHasBangla) true else if (queryHasLatin) false else null
            if (directSlot == VoiceSlot.RAMADAN_ALL ||
                directSlot == VoiceSlot.RAMADAN_SEHRI ||
                directSlot == VoiceSlot.RAMADAN_IFTAR
            ) {
                val isBn = forceBangla ?: (LexoraPrefs(context.applicationContext).appLanguage == "bn")
                val msg = com.lexora.app.calendar.RamadanQuestionAnswerer.answer(context.applicationContext, cleaned, isBn)
                return VoiceAnswerPayload(msg, isBn, directSlot)
            }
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
                // TripleCalendarEngine keeps the user offsets, the hijri anchor and
                // the imported photo/file rows on top of the Apex calculation.
                val info = TripleCalendarEngine.getToday(appCtx)
                val msg = TripleCalendarEngine.buildVoiceAnswer(info, slot, isBn)
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.RAMADAN_ALL,
            VoiceSlot.RAMADAN_SEHRI,
            VoiceSlot.RAMADAN_IFTAR -> {
                val msg = RamadanCalendarEngine.buildVoiceAnswer(appCtx, slot, isBn)
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.PRAYER_TIMES -> {
                val msg = IslamicReminderEngine.buildPrayerAnswer(appCtx, "", isBn)
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.ISLAMIC_REMINDERS_ON -> {
                prefs.islamicRemindersEnabled = true
                IslamicReminderScheduler.scheduleNext(appCtx)
                val msg = if (isBn) {
                    "ইনশাআল্লাহ। ইসলামিক ভয়েস রিমাইন্ডার চালু করেছি। এখন সেহরি, ইফতার ও পাঁচ ওয়াক্ত নামাজের সময় হলে আমি নিজে থেকেই আপনাকে মনে করিয়ে দেব।"
                } else {
                    "Islamic voice reminders are now enabled. I will announce Sehri, Iftar and the five daily prayers automatically."
                }
                VoiceAnswerPayload(msg, isBn, slot)
            }
            VoiceSlot.ISLAMIC_REMINDERS_OFF -> {
                prefs.islamicRemindersEnabled = false
                IslamicReminderScheduler.cancel(appCtx)
                val msg = if (isBn) {
                    "ইসলামিক ভয়েস রিমাইন্ডার বন্ধ করেছি। আপনি যখন চাইবেন তখন আবার ভয়েসে জিজ্ঞেস করলেই সময় জানিয়ে দেব।"
                } else {
                    "Islamic voice reminders are turned off. You can still ask me the times by voice anytime."
                }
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
