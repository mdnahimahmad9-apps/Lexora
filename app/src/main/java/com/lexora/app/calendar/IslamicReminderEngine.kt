package com.lexora.app.calendar

import android.content.Context
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.VoiceSchedule
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

enum class IslamicEventType {
    SEHRI_START,
    SEHRI_TICK,
    SEHRI_END,
    IFTAR_ONE_HOUR,
    IFTAR_HALF_HOUR,
    IFTAR_TIME,
    PRAYER_BEFORE,
    PRAYER_TIME,
    PRAYER_AFTER
}

data class SpokenSegment(
    val text: String,
    val lang: String // "ar", "bn", "en"
)

data class IslamicReminderEvent(
    val triggerAt: LocalDateTime,
    val type: IslamicEventType,
    val titleBn: String,
    val titleEn: String,
    val segments: List<SpokenSegment>
) {
    val key: String get() = "${type.name}|$triggerAt"
}

data class PrayerTime(
    val key: String,
    val nameBn: String,
    val nameEn: String,
    val hour: Int,
    val minute: Int
)

data class IslamicReminderSettings(
    val masterEnabled: Boolean = true,
    val sehriDuaEnabled: Boolean = true,
    val sehriCountdownEnabled: Boolean = true,
    val sehriEndEnabled: Boolean = true,
    val iftarBeforeEnabled: Boolean = true,
    val iftarTimeEnabled: Boolean = true,
    val namazEnabled: Boolean = true,
    val namazBeforeEnabled: Boolean = true,
    val namazAtTimeEnabled: Boolean = true,
    val namazAfterEnabled: Boolean = true,
    val sehriWindowMinutes: Int = 90,
    val namazBeforeMinutes: Int = 15,
    val namazAfterMinutes: Int = 20,
    val isBangla: Boolean = true
)

/**
 * Pure schedule planner for Ramadan and five daily prayers.
 * No Android calls here, so it is fully unit-testable.
 */
object IslamicSchedulePlanner {

    // Authentic Arabic texts (Quran / Sahih hadith / well-known masnun dua)
    const val AR_SUHOOR = "تَسَحَّرُوا فَإِنَّ فِي السَّحُورِ بَرَكَةً"
    const val AR_IFTAR = "ذَهَبَ الظَّمَأُ وَابْتَلَّتِ الْعُرُوقُ وَثَبَتَ الْأَجْرُ إِنْ شَاءَ اللَّهُ"
    const val AR_BISMILLAH = "بِسْمِ اللَّهِ"
    const val AR_HAYYA = "حَيَّ عَلَى الصَّلَاةِ، حَيَّ عَلَى الْفَلَاحِ"
    const val AR_FAJR = "الصَّلَاةُ خَيْرٌ مِنَ النَّوْمِ"

    val defaultPrayers: List<PrayerTime> = listOf(
        PrayerTime("fajr", "ফজর", "Fajr", 5, 0),
        PrayerTime("dhuhr", "যোহর", "Dhuhr", 13, 15),
        PrayerTime("asr", "আসর", "Asr", 16, 15),
        PrayerTime("maghrib", "মাগরিব", "Maghrib", 17, 45),
        PrayerTime("isha", "এশা", "Isha", 19, 30)
    )

    fun prayerKeywords(key: String): List<String> = when (key) {
        "fajr" -> listOf("ফজর", "ফজরের", "fajr", "sobh", "subh")
        "dhuhr" -> listOf("যোহর", "জোহর", "জোহরের", "যোহরের", "dhuhr", "zuhr", "johor", "zohor")
        "asr" -> listOf("আসর", "আসরের", "asr")
        "maghrib" -> listOf("মাগরিব", "মাগরীব", "মাগরিবের", "maghrib", "magrib")
        "isha" -> listOf("এশা", "ইশা", "এশার", "isha", "esha")
        else -> emptyList()
    }

    fun buildPrayerTimes(schedules: List<VoiceSchedule>, ramadanToday: RamadanDay? = null): List<PrayerTime> {
        return defaultPrayers.map { def ->
            val found = schedules.firstOrNull { sch ->
                if (!sch.enabled) return@firstOrNull false
                val lbl = sch.label.lowercase(Locale.ENGLISH)
                val kws = prayerKeywords(def.key) + listOf("নামাজ", "নামায", "prayer", "salat", "salah")
                val hasKey = prayerKeywords(def.key).any { lbl.contains(it) } ||
                    def.nameEn.lowercase(Locale.ENGLISH).let { lbl.contains(it) }
                hasKey && kws.any { lbl.contains(it) }
            }
            if (found != null) {
                def.copy(hour = found.startHour.coerceIn(0, 23), minute = found.startMinute.coerceIn(0, 59))
            } else if (ramadanToday != null && def.key == "fajr") {
                val sehriT = RamadanCalendarEngine.parseTimeToLocalTime(ramadanToday.sehri)
                if (sehriT != null) {
                    val fajrT = sehriT.plusMinutes(4)
                    def.copy(hour = fajrT.hour, minute = fajrT.minute)
                } else def
            } else if (ramadanToday != null && def.key == "maghrib") {
                val iftarT = RamadanCalendarEngine.parseTimeToLocalTime(ramadanToday.iftar)
                if (iftarT != null) def.copy(hour = iftarT.hour, minute = iftarT.minute) else def
            } else {
                def
            }
        }
    }

    private fun seg(lang: String, text: String) = SpokenSegment(text, lang)

    private fun bseg(s: IslamicReminderSettings, bn: String, en: String): SpokenSegment =
        if (s.isBangla) SpokenSegment(bn, "bn") else SpokenSegment(en, "en")

    fun bnNum(n: Int): String = RamadanCalendarEngine.bnNum(n)

    fun formatTime12h(hour24: Int, minute: Int): String {
        val h = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        val suffix = if (hour24 < 12) "AM" else "PM"
        return String.format(Locale.US, "%d:%02d %s", h, minute, suffix)
    }

    fun spokenTimeBn(t: LocalTime): String {
        val h24 = t.hour
        val period = when {
            h24 < 4 -> "রাত"
            h24 < 6 -> "ভোর"
            h24 < 12 -> "সকাল"
            h24 < 16 -> "দুপুর"
            h24 < 18 -> "বিকাল"
            h24 < 20 -> "সন্ধ্যা"
            else -> "রাত"
        }
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        val minPart = if (t.minute == 0) "" else " ${bnNum(t.minute)} মিনিট"
        return "$period ${bnNum(h12)}টা$minPart"
    }

    fun spokenTimeEn(t: LocalTime): String = formatTime12h(t.hour, t.minute)

    fun spokenTime(s: IslamicReminderSettings, t: LocalTime): String =
        if (s.isBangla) spokenTimeBn(t) else spokenTimeEn(t)

    fun spokenDuration(isBn: Boolean, totalMinutes: Long): String {
        val mins = totalMinutes.coerceAtLeast(0L)
        val h = (mins / 60).toInt()
        val m = (mins % 60).toInt()
        return if (isBn) {
            when {
                h > 0 && m > 0 -> "${bnNum(h)} ঘণ্টা ${bnNum(m)} মিনিট"
                h > 0 -> "${bnNum(h)} ঘণ্টা"
                else -> "${bnNum(m)} মিনিট"
            }
        } else {
            when {
                h > 0 && m > 0 -> "$h hours $m minutes"
                h > 0 -> "$h hours"
                else -> "$m minutes"
            }
        }
    }

    fun dayEvents(
        date: LocalDate,
        ramadanDay: RamadanDay?,
        prayers: List<PrayerTime>,
        s: IslamicReminderSettings
    ): List<IslamicReminderEvent> {
        val out = mutableListOf<IslamicReminderEvent>()

        // ---------- Ramadan: Sehri & Iftar ----------
        if (ramadanDay != null) {
            val dayNo = ramadanDay.ramadanDay.coerceAtLeast(1)
            val dayBn = bnNum(dayNo)
            val sehriEndT = RamadanCalendarEngine.parseTimeToLocalTime(ramadanDay.sehri)
            val iftarT = RamadanCalendarEngine.parseTimeToLocalTime(ramadanDay.iftar)

            if (sehriEndT != null) {
                val sehriEndAt = date.atTime(sehriEndT)
                val windowMin = s.sehriWindowMinutes.coerceIn(30, 240).toLong()
                val sehriStartAt = sehriEndAt.minusMinutes(windowMin)
                val endSpoken = spokenTime(s, sehriEndT)

                if (s.sehriDuaEnabled) {
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = sehriStartAt,
                            type = IslamicEventType.SEHRI_START,
                            titleBn = "সেহরি শুরু (রমজান $dayNo)",
                            titleEn = "Sehri Start (Ramadan $dayNo)",
                            segments = listOf(
                                seg("ar", AR_SUHOOR),
                                bseg(
                                    s,
                                    "রোজাদার ভাই ও বোনেরা, আসসালামু আলাইকুম ওয়া রাহমাতুল্লাহ। আজ রমজানের $dayBn তম দিন। সেহরির সময় এখন শুরু হয়েছে। আজ সেহরির শেষ সময় $endSpoken। রোজার নিয়ত মনে মনে করুন, তারপর সুন্নত অনুযায়ী ধীরস্থিরভাবে সেহরি খেয়ে নিন। রাসূলুল্লাহ সাল্লাল্লাহু আলাইহি ওয়া সাল্লাম বলেছেন, তোমরা সেহরি খাও, কারণ সেহরিতে বরকত রয়েছে। আল্লাহ তাআলা আমাদের সবাইকে সহিহভাবে রোজা রাখার তাওফিক দান করুন।",
                                    "Dear fasting brother and sister, Assalamu Alaikum. Today is Ramadan day $dayNo. The time for Sehri has started. Today Sehri ends at $endSpoken. Make your intention to fast in your heart, then eat Sehri calmly. The Messenger of Allah, peace be upon him, said: Take Sehri, for there is blessing in Sehri. May Allah help us all to fast correctly."
                                )
                            )
                        )
                    )
                }

                if (s.sehriCountdownEnabled) {
                    var tickAt = sehriStartAt.plusMinutes(15)
                    var tickIndex = 0
                    while (tickAt.isBefore(sehriEndAt)) {
                        val remaining = Duration.between(tickAt, sehriEndAt).toMinutes()
                        if (remaining >= 15) {
                            val remBn = bnNum(remaining.toInt())
                            val extraBn = when (tickIndex % 3) {
                                0 -> "আল্লাহ তাআলা আপনার সেহরিতে বরকত দান করুন এবং রোজাকে সহজ করে দিন।"
                                1 -> "খাওয়া শেষ হলে দাঁত মিসওয়াক করে অজু করে নিন, এতে ফজরের নামাজের প্রস্তুতিও হয়ে যাবে।"
                                else -> "একটু ধীরে সুস্থিরভাবে খেয়ে নিন, তাড়াহুড়ো করবেন না।"
                            }
                            val extraEn = when (tickIndex % 3) {
                                0 -> "May Allah bless your Sehri and make your fast easy."
                                1 -> "After eating, clean your teeth and make wudu so you are ready for Fajr prayer."
                                else -> "Eat calmly and do not rush."
                            }
                            val body = if (remaining <= 15L) {
                                if (s.isBangla) {
                                    "মনোযোগ দিন। সেহরির শেষ সময় আর মাত্র পনেরো মিনিট বাকি। আজ সেহরির শেষ সময় $endSpoken। এখনই খাওয়া শেষ করে রোজার নিয়ত করে ফেলুন। $extraBn"
                                } else {
                                    "Please pay attention. Only fifteen minutes left until Sehri ends. Today Sehri ends at $endSpoken. Finish eating now and make your intention to fast. $extraEn"
                                }
                            } else {
                                if (s.isBangla) {
                                    "সেহরির শেষ সময় আর মাত্র $remBn মিনিট বাকি। আজ সেহরির শেষ সময় $endSpoken। $extraBn"
                                } else {
                                    "Only $remBn minutes left until Sehri ends. Today Sehri ends at $endSpoken. $extraEn"
                                }
                            }
                            out.add(
                                IslamicReminderEvent(
                                    triggerAt = tickAt,
                                    type = IslamicEventType.SEHRI_TICK,
                                    titleBn = "সেহরি শেষের কাউন্টডাউন ($remBn মিনিট বাকি)",
                                    titleEn = "Sehri Countdown ($remBn min left)",
                                    segments = listOf(bseg(s, body, body))
                                )
                            )
                            tickIndex++
                        }
                        tickAt = tickAt.plusMinutes(15)
                    }
                }

                if (s.sehriEndEnabled) {
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = sehriEndAt,
                            type = IslamicEventType.SEHRI_END,
                            titleBn = "সেহরির সময় শেষ",
                            titleEn = "Sehri Time Ended",
                            segments = listOf(
                                bseg(
                                    s,
                                    "সময় হয়ে গেছে। আজকের সেহরির শেষ সময় শেষ হয়ে গেছে। এখন থেকে রোজা শুরু। আর কোনো কিছু খাওয়া বা পান করা যাবে না। আল্লাহ তাআলা আপনার রোজা কবুল করুন, আপনার গুনাহ ক্ষমা করুন এবং জান্নাতুল ফেরদৌসে উচ্চ মর্যাদা দান করুন। এখন ফজরের নামাজের জন্য মসজিদে চলে যান এবং জামাতে নামাজ আদায় করুন।",
                                    "Time is up. Today's Sehri time has ended. Your fast has now begun. Do not eat or drink anything anymore. May Allah accept your fast, forgive your sins and grant you a high rank in Jannatul Firdaus. Now go to the mosque for Fajr prayer and pray in congregation."
                                )
                            )
                        )
                    )
                }
            }

            if (iftarT != null) {
                val iftarAt = date.atTime(iftarT)
                val iftarSpoken = spokenTime(s, iftarT)

                if (s.iftarBeforeEnabled) {
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = iftarAt.minusMinutes(60),
                            type = IslamicEventType.IFTAR_ONE_HOUR,
                            titleBn = "ইফতার এক ঘণ্টা বাকি",
                            titleEn = "One Hour Until Iftar",
                            segments = listOf(
                                bseg(
                                    s,
                                    "আজকের ইফতারের সময় $iftarSpoken। আর মাত্র একটি ঘণ্টা বাকি। প্রিয় রোজাদার, ধীরে ধীরে ইফতারের প্রস্তুতি নিন, খাবার ও পানীয় গুছিয়ে রাখুন। রাসূলুল্লাহ সাল্লাল্লাহু আলাইহি ওয়া সাল্লাম বলেছেন, রোজাদার যখন ইফতার করে, তখন তার দোয়া কবুল হয়। তাই এই বরকতময় সময়ে আল্লাহর কাছে নিজের জন্য, পরিবারের জন্য, অসুস্থদের জন্য এবং পুরো উম্মাহর জন্য সুন্দর সুন্দর দোয়া করুন। আরও কিছুক্ষণ ধৈর্য ধরুন, আপনার প্রতিদানের ভাণ্ডার প্রস্তুত হচ্ছে। আল্লাহ তাআলা আপনার রোজা কবুল করুন।",
                                    "Today's Iftar time is $iftarSpoken. Only one hour left. Dear fasting person, start preparing for Iftar calmly. The Messenger of Allah, peace be upon him, said: The supplication of the fasting person at the time of Iftar is accepted. So in this blessed time, make beautiful duas to Allah for yourself, your family, the sick and the whole Ummah. Be patient a little longer. May Allah accept your fast."
                                )
                            )
                        )
                    )
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = iftarAt.minusMinutes(30),
                            type = IslamicEventType.IFTAR_HALF_HOUR,
                            titleBn = "ইফতার আধা ঘণ্টা বাকি",
                            titleEn = "Half an Hour Until Iftar",
                            segments = listOf(
                                bseg(
                                    s,
                                    "আজকের ইফতারের সময় $iftarSpoken। আর মাত্র ত্রিশ মিনিট বাকি। খাবার সম্পূর্ণ প্রস্তুত করে ফেলুন, হাত ধুয়ে নিন এবং পরিবারের সবাইকে ইফতারের জন্য ডেকে নিন। ইফতারের দোয়াটি মনে মনে পড়ে নিন। আল্লাহর রাসূল সাল্লাল্লাহু আলাইহি ওয়া সাল্লাম ইফতার করার আগে এই দোয়া পড়তেন: যাহাবায যমাউ ওয়াবতাল্লাতিল উরুকু ওয়া সাবাতাল আজরু ইনশাআল্লাহ। অর্থাৎ, পিপাসা দূর হলো, শিরাগুলো সিক্ত হলো এবং ইনশাআল্লাহ প্রতিদান নিশ্চিত হলো। এই মুহূর্তে বেশি বেশি ইস্তিগফার ও দরুদ শরিফ পড়ুন।",
                                    "Today's Iftar time is $iftarSpoken. Only thirty minutes left. Prepare the food, wash your hands and call your family for Iftar. Remember the Iftar dua. The Messenger of Allah, peace be upon him, used to say before breaking the fast: Dhahaba az-zama'u wabtallatil 'uruqu wa thabatal ajru in sha Allah. Make more istighfar and send salawat on the Prophet."
                                )
                            )
                        )
                    )
                }

                if (s.iftarTimeEnabled) {
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = iftarAt,
                            type = IslamicEventType.IFTAR_TIME,
                            titleBn = "ইফতারের সময়",
                            titleEn = "Iftar Time",
                            segments = listOf(
                                seg("ar", "$AR_BISMILLAH. $AR_IFTAR"),
                                bseg(
                                    s,
                                    "আজকের ইফতারের সময় হয়ে গেছে। আজকের ইফতার হলো $iftarSpoken। আল্লাহর নামে, ডান হাতে ইফতার শুরু করুন। এরপর এই দোয়া পড়ুন: পিপাসা দূর হলো, শিরাগুলো সিক্ত হলো, আর ইনশাআল্লাহ প্রতিদান নিশ্চিত হলো। আল্লাহ তাআলা আপনার রোজা কবুল করুন এবং আপনার খাবারকে বরকতময় করুন। পরিবারের সবাইকে নিয়ে সুন্দরভাবে ইফতার করুন। এখন মাগরিবের নামাজের জন্য মসজিদে চলে যান অথবা জামাতে আদায় করুন।",
                                    "Today's Iftar time has arrived. Today's Iftar is at $iftarSpoken. Begin your Iftar in the name of Allah with your right hand. Then say: Thirst has gone, the veins are moist, and the reward is certain, in sha Allah. May Allah accept your fast and bless your food. Now go to the mosque for Maghrib prayer or pray in congregation."
                                )
                            )
                        )
                    )
                }
            }
        }

        // ---------- Five daily prayers ----------
        if (s.namazEnabled) {
            for (p in prayers) {
                val at = date.atTime(p.hour.coerceIn(0, 23), p.minute.coerceIn(0, 59))
                val isJumua = p.key == "dhuhr" && date.dayOfWeek == DayOfWeek.FRIDAY
                val nameBn = if (isJumua) "জুমা" else p.nameBn
                val nameEn = if (isJumua) "Jumu'ah" else p.nameEn
                val timeBn = spokenTimeBn(at.toLocalTime())
                val timeEn = spokenTimeEn(at.toLocalTime())

                if (s.namazBeforeEnabled) {
                    val beforeMin = s.namazBeforeMinutes.coerceIn(5, 60)
                    val beforeBn = bnNum(beforeMin)
                    val beforeAr = if (p.key == "fajr") "$AR_HAYYA، $AR_FAJR" else AR_HAYYA
                    val jumuaExtraBn = if (isJumua) " আজ জুমার দিন। আগে গোসল করে সুন্দর পোশাক পরে নিন, সুগন্ধি ব্যবহার করুন এবং মসজিদে আগে পৌঁছে সূরা কাহফ তিলাওয়াত করুন এবং বেশি বেশি দরুদ শরিফ পড়ুন।" else ""
                    val jumuaExtraEn = if (isJumua) " Today is Friday. Take a bath, wear clean clothes, use perfume, reach the mosque early, recite Surah Al-Kahf and send many salawat on the Prophet." else ""
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = at.minusMinutes(beforeMin.toLong()),
                            type = IslamicEventType.PRAYER_BEFORE,
                            titleBn = "$nameBn নামাজের $beforeBn মিনিট আগে",
                            titleEn = "$nameEn prayer in $beforeMin minutes",
                            segments = listOf(
                                seg("ar", beforeAr),
                                bseg(
                                    s,
                                    "আসসালামু আলাইকুম ওয়া রাহমাতুল্লাহ। আজকের $nameBn নামাজের সময় আর মাত্র $beforeBn মিনিট বাকি। নামাজ শুরু হবে $timeBn। এখন অজু করে পরিষ্কার পোশাক পরে নিন এবং মসজিদে চলে যান, যাতে প্রথম কাতারে জামাতে শরিক হতে পারেন।$jumuaExtraBn আল্লাহ তাআলা আমাদের সবাইকে পাঁচ ওয়াক্ত নামাজ জামাতে আদায় করার তাওফিক দান করুন।",
                                    "Assalamu Alaikum. Today's $nameEn prayer is only $beforeMin minutes away. It will begin at $timeEn. Make wudu, wear clean clothes and go to the mosque so that you can join the first row in congregation.$jumuaExtraEn May Allah help us all to pray five times a day in congregation."
                                )
                            )
                        )
                    )
                }

                if (s.namazAtTimeEnabled) {
                    val callAr = if (p.key == "fajr") "$AR_HAYYA، $AR_FAJR" else AR_HAYYA
                    val jumuaAtBn = if (isJumua) " আজ পবিত্র জুমার দিন। জুমার খুতবা মনোযোগ দিয়ে শুনুন এবং জামাতে জুমার নামাজ আদায় করুন।" else ""
                    val jumuaAtEn = if (isJumua) " Today is the blessed day of Jumu'ah. Listen to the khutbah attentively and pray Jumu'ah in congregation." else ""
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = at,
                            type = IslamicEventType.PRAYER_TIME,
                            titleBn = "$nameBn নামাজের সময়",
                            titleEn = "$nameEn Prayer Time",
                            segments = listOf(
                                seg("ar", callAr),
                                bseg(
                                    s,
                                    "আসসালামু আলাইকুম। আজকের $nameBn নামাজের সময় হয়ে গেছে, এখন সময় $timeBn। আল্লাহু আকবার। দেরি না করে অজু করে মসজিদে চলে যান এবং জামাতে নামাজ আদায় করুন। রাসূলুল্লাহ সাল্লাল্লাহু আলাইহি ওয়া সাল্লাম বলেছেন, জামাতে নামাজ আদায় করলে একাকী নামাজের চেয়ে সাতাশ গুণ বেশি সওয়াব পাওয়া যায়।$jumuaAtBn আল্লাহ তাআলা আপনার নামাজ কবুল করুন।",
                                    "Assalamu Alaikum. Today's $nameEn prayer time has arrived, at $timeEn. Allahu Akbar. Do not delay, make wudu, go to the mosque and pray in congregation. The Messenger of Allah, peace be upon him, said that praying in congregation gives twenty-seven times more reward than praying alone.$jumuaAtEn May Allah accept your prayer."
                                )
                            )
                        )
                    )
                }

                if (s.namazAfterEnabled) {
                    val afterMin = s.namazAfterMinutes.coerceIn(5, 90)
                    out.add(
                        IslamicReminderEvent(
                            triggerAt = at.plusMinutes(afterMin.toLong()),
                            type = IslamicEventType.PRAYER_AFTER,
                            titleBn = "$nameBn নামাজের অনুস্মারক",
                            titleEn = "$nameEn Prayer Follow-up",
                            segments = listOf(
                                bseg(
                                    s,
                                    "প্রিয় মুসল্লি, আজকের $nameBn নামাজের ওয়াক্ত চলছে। যদি এখনো নামাজ আদায় না করে থাকেন, তাহলে অজু করে দ্রুত নামাজ পড়ে নিন। নামাজ মুমিনের জন্য মিরাজ এবং জান্নাতের চাবিকাঠি। আল্লাহ তাআলা যেন আমাদের প্রতিটি নামাজ সময়মতো আদায় করার তাওফিক দেন। আমিন।",
                                    "Dear worshipper, the time for today's $nameEn prayer is still ongoing. If you have not prayed yet, make wudu and offer the prayer quickly. Prayer is the key to Paradise. May Allah help us offer every prayer on time. Ameen."
                                )
                            )
                        )
                    )
                }
            }
        }

        return out.sortedBy { it.triggerAt }
    }
}

/**
 * Context-aware bridge that reads user prefs, the Ramadan calendar and prayer schedules,
 * and builds the automatic reminder events.
 */
object IslamicReminderEngine {

    fun settingsFrom(prefs: LexoraPrefs): IslamicReminderSettings = IslamicReminderSettings(
        masterEnabled = prefs.islamicRemindersEnabled,
        sehriDuaEnabled = prefs.ramadanSehriDuaEnabled,
        sehriCountdownEnabled = prefs.ramadanSehriCountdownEnabled,
        sehriEndEnabled = prefs.ramadanSehriEndEnabled,
        iftarBeforeEnabled = prefs.ramadanIftarBeforeEnabled,
        iftarTimeEnabled = prefs.ramadanIftarTimeEnabled,
        namazEnabled = prefs.namazRemindersEnabled,
        namazBeforeEnabled = prefs.namazBeforeEnabled,
        namazAtTimeEnabled = prefs.namazAtTimeEnabled,
        namazAfterEnabled = prefs.namazAfterEnabled,
        sehriWindowMinutes = prefs.islamicSehriWindowMinutes,
        namazBeforeMinutes = prefs.namazBeforeMinutes,
        namazAfterMinutes = prefs.namazAfterMinutes,
        isBangla = prefs.appLanguage == "bn"
    )

    fun upcomingEvents(context: Context, from: LocalDateTime = LocalDateTime.now(), days: Int = 3): List<IslamicReminderEvent> {
        val appCtx = context.applicationContext
        val prefs = LexoraPrefs(appCtx)
        val s = settingsFrom(prefs)
        if (!s.masterEnabled) return emptyList()
        val prayers = IslamicSchedulePlanner.buildPrayerTimes(prefs.getVoiceSchedules())
        val ramadanByDate = RamadanCalendarEngine.loadDays(appCtx).associateBy { it.isoDate }
        val out = mutableListOf<IslamicReminderEvent>()
        val startDate = from.toLocalDate()
        for (offset in 0 until days.coerceIn(1, 7)) {
            val d = startDate.plusDays(offset.toLong())
            out.addAll(IslamicSchedulePlanner.dayEvents(d, ramadanByDate[d.toString()], prayers, s))
        }
        return out.sortedBy { it.triggerAt }
    }

    fun nextEvent(context: Context, after: LocalDateTime = LocalDateTime.now()): IslamicReminderEvent? {
        val events = upcomingEvents(context, after, 3)
        return events.firstOrNull { it.triggerAt.isAfter(after.plusSeconds(2)) }
    }

    fun eventsDue(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        lookbackMinutes: Long = 12L,
        lookAheadSeconds: Long = 45L
    ): List<IslamicReminderEvent> {
        val events = upcomingEvents(context, now.minusDays(1), 4)
        val from = now.minusMinutes(lookbackMinutes)
        val to = now.plusSeconds(lookAheadSeconds)
        return events.filter { !it.triggerAt.isBefore(from) && !it.triggerAt.isAfter(to) }
    }

    fun previewSegments(context: Context): List<SpokenSegment> {
        val appCtx = context.applicationContext
        val isBn = LexoraPrefs(appCtx).appLanguage == "bn"
        val msg = if (isBn) {
            "আসসালামু আলাইকুম ওয়া রাহমাতুল্লাহ। এটি ইসলামিক ভয়েস রিমাইন্ডারের নমুনা। সেহরি শুরুর সময় আরবিতে দোয়া ও সেহরির বরকতের কথা শোনাব, সেহরির শেষ সময়ের আগে প্রতি পনেরো মিনিট পরপর কত সময় বাকি আছে জানাব, আর সময় শেষ হলে বাংলায় সুন্দর করে জানিয়ে মসজিদে যেতে বলব। ইফতারের এক ঘণ্টা আগে ও ত্রিশ মিনিট আগে ইফতারের সময় ও বাকি সময় জানাব, আর ইফতারের সময় হলে আরবিতে ইফতারের দোয়া শোনাব। পাঁচ ওয়াক্ত নামাজের সময়ও নিজে থেকেই মনে করিয়ে দেব, ইনশাআল্লাহ।"
        } else {
            "Assalamu Alaikum. This is a sample of the Islamic voice reminder. Before Sehri I will recite the Arabic dua, remind you every fifteen minutes until Sehri ends, and tell you to go to the mosque when the time is up. I will also announce the Iftar time one hour and thirty minutes before, recite the Arabic Iftar dua at Iftar time, and remind you of the five daily prayers, in sha Allah."
        }
        return listOf(
            SpokenSegment(IslamicSchedulePlanner.AR_SUHOOR, "ar"),
            SpokenSegment(msg, if (isBn) "bn" else "en")
        )
    }

    fun buildPrayerAnswer(context: Context, query: String, isBn: Boolean, now: LocalDateTime = LocalDateTime.now()): String {
        val appCtx = context.applicationContext
        val prefs = LexoraPrefs(appCtx)
        val ramadanToday = RamadanCalendarEngine.todayInfo(appCtx, now.toLocalDate()).today
        val prayers = IslamicSchedulePlanner.buildPrayerTimes(prefs.getVoiceSchedules(), ramadanToday)
        val lower = query.lowercase(Locale.ENGLISH)
        val selected = prayers.firstOrNull { p ->
            IslamicSchedulePlanner.prayerKeywords(p.key).any { lower.contains(it) }
        }
        val today = now.toLocalDate()

        fun spokenAt(p: PrayerTime, date: LocalDate): String =
            if (isBn) IslamicSchedulePlanner.spokenTimeBn(LocalTime.of(p.hour, p.minute))
            else IslamicSchedulePlanner.spokenTimeEn(LocalTime.of(p.hour, p.minute))

        if (selected != null) {
            val at = today.atTime(selected.hour, selected.minute)
            val name = if (isBn) selected.nameBn else selected.nameEn
            return if (now.isBefore(at)) {
                val mins = Duration.between(now, at).toMinutes()
                val dur = IslamicSchedulePlanner.spokenDuration(isBn, mins)
                if (isBn) {
                    "আজকের $name নামাজের সময় ${spokenAt(selected, today)}। আর মাত্র $dur বাকি। এখন অজু ও প্রস্তুতি নিন এবং সময়মতো জামাতে মসজিদে চলে যান, ইনশাআল্লাহ।"
                } else {
                    "Today's $name prayer time is ${spokenAt(selected, today)}. Only $dur left. Make wudu, prepare and go to the mosque in time for congregation, in sha Allah."
                }
            } else {
                if (isBn) {
                    "আজকের $name নামাজের সময় ${spokenAt(selected, today)}। এই ওয়াক্ত শুরু হয়ে গেছে। যদি এখনো না পড়ে থাকেন, অজু করে দ্রুত নামাজ আদায় করে নিন। আল্লাহ তাআলা আপনার নামাজ কবুল করুন।"
                } else {
                    "Today's $name prayer time was ${spokenAt(selected, today)}. This prayer time has already started. If you have not prayed yet, make wudu and offer it quickly. May Allah accept your prayer."
                }
            }
        }

        val todays = prayers.map { it to today.atTime(it.hour, it.minute) }
        val nextPair = todays.firstOrNull { it.second.isAfter(now) }
            ?: prayers.firstOrNull()?.let { it to today.plusDays(1).atTime(it.hour, it.minute) }
        val listText = prayers.joinToString(if (isBn) "। " else ". ") { p ->
            val nm = if (isBn) p.nameBn else p.nameEn
            "$nm ${spokenAt(p, today)}"
        }
        val nextText = if (nextPair != null) {
            val (p, at) = nextPair
            val mins = Duration.between(now, at).toMinutes()
            val dur = IslamicSchedulePlanner.spokenDuration(isBn, mins.coerceAtLeast(0L))
            val nm = if (isBn) p.nameBn else p.nameEn
            val tomorrow = at.toLocalDate() != today
            if (isBn) {
                if (tomorrow) "এরপর আগামীকালের ${nm} নামাজের সময় ${spokenAt(p, today)}।"
                else "এরপরের নামাজ ${nm}, সময় ${spokenAt(p, today)}, আর মাত্র $dur বাকি।"
            } else {
                if (tomorrow) "Next is tomorrow's ${nm} prayer at ${spokenAt(p, today)}."
                else "The next prayer is ${nm} at ${spokenAt(p, today)}, in $dur."
            }
        } else ""
        return if (isBn) {
            "আজকের পাঁচ ওয়াক্ত নামাজের সময়। $listText। $nextText জামাতে নামাজ আদায় করুন, কারণ জামাতের নামাজে সাতাশ গুণ বেশি সওয়াব রয়েছে। আল্লাহ তাআলা আপনার সব নামাজ কবুল করুন।"
        } else {
            "Today's five daily prayer times. $listText. $nextText Pray in congregation, for congregation gives twenty-seven times more reward. May Allah accept all your prayers."
        }
    }
}
