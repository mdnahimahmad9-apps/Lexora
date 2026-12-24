package com.lexora.app.calendar

import android.content.Context
import com.lexora.app.security.LexoraHardwareCrypto
import java.time.LocalDate
import java.time.ZoneId

enum class CalendarMode {
    OFFLINE, ONLINE, AUTO;

    companion object {
        fun fromKey(key: String?): CalendarMode =
            entries.firstOrNull { it.name.equals(key, true) } ?: OFFLINE
    }
}

data class OnlineDate(
    val isoDate: String,
    val bnDay: Int,
    val bnMonthIndex: Int,
    val bnYear: Int,
    val arDay: Int,
    val arMonthIndex: Int,
    val arYear: Int,
    val fetchedAt: Long = 0L
)

/**
 * Apex-Edge verified date source.
 *
 * The old build read this class from a calendar website. Lexora has no INTERNET
 * permission, so the same shape is now filled from the on-device Apex engine:
 * a user-verified SQLite row first, then the deterministic Umm al-Qura / Bangla
 * reform calculation. The cache below only mirrors verified rows for other
 * callers; no byte leaves the phone.
 */
object OnlineCalendarEngine {

    private const val PREFS_NAME = "lexora_online_calendar_cache"
    private const val KEY_CACHE_ENC = "online_cache_enc"
    private const val MAX_CACHE = 120

    private val lock = Any()
    @Volatile
    private var cache: MutableMap<String, OnlineDate>? = null

    /** Returns the date from the Apex layer: verified row if present, else the calculation. */
    fun fetch(date: LocalDate): OnlineDate? = fromApex(date)

    private fun fromApex(date: LocalDate): OnlineDate? {
        val instant = date.atStartOfDay(ZoneId.systemDefault()).toInstant()
        val javaDate = java.util.Date.from(instant)
        val (bnDay, bnMonth, bnYear) = ApexCalendarEngine.banglaParts(javaDate)
        val (arDay, arMonth, arYear) = ApexCalendarEngine.hijriParts(javaDate)
        if (bnDay !in 1..31 || bnMonth !in 1..12) return null
        if (arDay !in 1..30 || arMonth !in 1..12) return null
        return OnlineDate(
            isoDate = date.toString(),
            bnDay = bnDay,
            bnMonthIndex = bnMonth,
            bnYear = bnYear,
            arDay = arDay,
            arMonthIndex = arMonth,
            arYear = arYear,
            fetchedAt = System.currentTimeMillis()
        )
    }

    /** Kept for unit tests: checks the shape of a verified JSON row. */
    internal fun parseResponse(json: String, expectedIso: String? = null): OnlineDate? {
        val iso = Regex("\"date\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"").find(json)
            ?.groupValues?.getOrNull(1) ?: return null
        if (expectedIso != null && iso != expectedIso) return null
        val bn = extractObject(json, "bengali") ?: return null
        val ar = extractObject(json, "hijri") ?: return null
        val bnDay = intField(bn, "day") ?: return null
        val bnMonth = intField(bn, "month") ?: return null
        val bnYear = intField(bn, "year") ?: return null
        val arDay = intField(ar, "day") ?: return null
        val arMonth = intField(ar, "month") ?: return null
        val arYear = intField(ar, "year") ?: return null
        if (bnDay !in 1..31 || bnMonth !in 1..12 || bnYear !in 1300..1500) return null
        if (arDay !in 1..30 || arMonth !in 1..12 || arYear !in 1300..1600) return null
        return OnlineDate(
            isoDate = iso,
            bnDay = bnDay,
            bnMonthIndex = bnMonth,
            bnYear = bnYear,
            arDay = arDay,
            arMonthIndex = arMonth,
            arYear = arYear
        )
    }

    private fun extractObject(json: String, key: String): String? {
        val keyIdx = json.indexOf("\"$key\"")
        if (keyIdx < 0) return null
        val start = json.indexOf('{', keyIdx)
        if (start < 0) return null
        var depth = 0
        for (i in start until json.length) {
            when (json[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return json.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun intField(obj: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(obj)?.groupValues?.getOrNull(1)?.toIntOrNull()

    /** Reads a verified Apex row for this date, if the user confirmed one. */
    @Synchronized
    fun cached(context: Context, date: LocalDate): OnlineDate? {
        val javaDate = java.util.Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant())
        val verified = ApexCalendarEngine.verified(context.applicationContext, javaDate)
            ?: return loadCache(context.applicationContext)[date.toString()]
        val bnIdx = ApexCalendarEngine.banglaMonthIndexOf(verified.banglaMonth)
            .let { if (it >= 0) it + 1 else ApexCalendarEngine.banglaParts(javaDate).second }
        val arIdx = ApexCalendarEngine.hijriMonthIndexOf(verified.hijriMonth)
            .let { if (it >= 0) it + 1 else ApexCalendarEngine.hijriParts(javaDate).second }
        return OnlineDate(
            isoDate = date.toString(),
            bnDay = verified.banglaDay,
            bnMonthIndex = bnIdx,
            bnYear = verified.banglaYear,
            arDay = verified.hijriDay,
            arMonthIndex = arIdx,
            arYear = verified.hijriYear,
            fetchedAt = System.currentTimeMillis()
        )
    }

    @Synchronized
    fun putCached(context: Context, data: OnlineDate): Boolean {
        val appCtx = context.applicationContext
        val map = loadCache(appCtx).toMutableMap()
        val old = map[data.isoDate]
        val changed = old == null ||
            old.bnDay != data.bnDay || old.bnMonthIndex != data.bnMonthIndex || old.bnYear != data.bnYear ||
            old.arDay != data.arDay || old.arMonthIndex != data.arMonthIndex || old.arYear != data.arYear
        map[data.isoDate] = data
        if (map.size > MAX_CACHE) {
            val keep = map.values.sortedByDescending { it.fetchedAt }.take(MAX_CACHE)
            map.clear()
            keep.forEach { map[it.isoDate] = it }
        }
        cache = map
        saveCache(appCtx, map)
        return changed
    }

    @Synchronized
    fun clearCache(context: Context) {
        val appCtx = context.applicationContext
        cache = emptyMap<String, OnlineDate>().toMutableMap()
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_CACHE_ENC).apply()
    }

    private fun loadCache(appCtx: Context): Map<String, OnlineDate> {
        cache?.let { return it }
        val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CACHE_ENC, null) ?: return emptyMap<String, OnlineDate>().also { cache = it.toMutableMap() }
        val plain = runCatching {
            LexoraHardwareCrypto.decrypt(appCtx, raw)
        }.getOrNull()
            ?: runCatching { raw }.getOrNull()
        val map = parseCache(plain ?: "")
        cache = map.toMutableMap()
        return map
    }

    private fun saveCache(appCtx: Context, map: Map<String, OnlineDate>) {
        val plain = map.values.joinToString("\n") { d ->
            listOf(
                d.isoDate, d.bnDay, d.bnMonthIndex, d.bnYear,
                d.arDay, d.arMonthIndex, d.arYear, d.fetchedAt
            ).joinToString(",")
        }
        val enc = runCatching {
            LexoraHardwareCrypto.encrypt(appCtx, plain)
        }.getOrNull() ?: plain
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CACHE_ENC, enc).apply()
    }

    internal fun parseCache(raw: String): Map<String, OnlineDate> {
        val out = linkedMapOf<String, OnlineDate>()
        raw.lineSequence().forEach { line ->
            val f = line.split(',')
            if (f.size != 8) return@forEach
            val iso = f[0]
            if (!iso.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) return@forEach
            out[iso] = OnlineDate(
                isoDate = iso,
                bnDay = f[1].toIntOrNull() ?: return@forEach,
                bnMonthIndex = f[2].toIntOrNull() ?: return@forEach,
                bnYear = f[3].toIntOrNull() ?: return@forEach,
                arDay = f[4].toIntOrNull() ?: return@forEach,
                arMonthIndex = f[5].toIntOrNull() ?: return@forEach,
                arYear = f[6].toIntOrNull() ?: return@forEach,
                fetchedAt = f[7].toLongOrNull() ?: 0L
            )
        }
        return out
    }
}
