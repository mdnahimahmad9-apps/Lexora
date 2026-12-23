package com.lexora.app.calendar

import android.content.Context
import com.lexora.app.security.LexoraHardwareCrypto
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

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
 * Optional online calendar reader for Bangladesh dates.
 * Source: bangladatetoday.com public JSON API (Bangla Academy + Bangladesh-adjusted Hijri).
 * Network is used only when the user selects Online or Auto mode; otherwise nothing leaves the phone.
 */
object OnlineCalendarEngine {

    private const val PREFS_NAME = "lexora_online_calendar_cache"
    private const val KEY_CACHE_ENC = "online_cache_enc"
    private const val MAX_CACHE = 120
    private const val ENDPOINT = "https://www.bangladatetoday.com/api/convert?date="

    private val lock = Any()
    @Volatile
    private var cache: MutableMap<String, OnlineDate>? = null

    /** Fetches one Gregorian date from the online Bangladesh calendar. Returns null on any failure. */
    fun fetch(date: LocalDate): OnlineDate? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(ENDPOINT + date).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Lexora/1.5")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseResponse(body, date.toString())?.copy(fetchedAt = System.currentTimeMillis())
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** Reads a simple JSON object block such as "bengali": { ... } without Android APIs. */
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

    /** Parses the JSON response. Pure Kotlin so unit tests can check the format without network or Android. */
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

    @Synchronized
    fun cached(context: Context, date: LocalDate): OnlineDate? {
        val map = loadCache(context.applicationContext)
        return map[date.toString()]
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
        val plain = runCatching { LexoraHardwareCrypto.decrypt(appCtx, raw) }.getOrDefault("")
        val map = mutableMapOf<String, OnlineDate>()
        if (plain.isNotBlank()) {
            runCatching {
                val root = JSONObject(plain)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val iso = keys.next()
                    val o = root.optJSONObject(iso) ?: continue
                    map[iso] = OnlineDate(
                        isoDate = iso,
                        bnDay = o.optInt("bnd", 0),
                        bnMonthIndex = o.optInt("bnm", 0),
                        bnYear = o.optInt("bny", 0),
                        arDay = o.optInt("ard", 0),
                        arMonthIndex = o.optInt("arm", 0),
                        arYear = o.optInt("ary", 0),
                        fetchedAt = o.optLong("at", 0L)
                    )
                }
            }
        }
        cache = map
        return map
    }

    private fun saveCache(appCtx: Context, map: Map<String, OnlineDate>) {
        runCatching {
            val root = JSONObject()
            map.forEach { (iso, d) ->
                root.put(iso, JSONObject().apply {
                    put("bnd", d.bnDay)
                    put("bnm", d.bnMonthIndex)
                    put("bny", d.bnYear)
                    put("ard", d.arDay)
                    put("arm", d.arMonthIndex)
                    put("ary", d.arYear)
                    put("at", d.fetchedAt)
                })
            }
            val enc = LexoraHardwareCrypto.encrypt(appCtx, root.toString())
            if (enc.isNotBlank()) {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_CACHE_ENC, enc).apply()
            }
        }
    }
}
