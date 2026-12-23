package com.lexora.knowledge.calendar

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * Converts OCR tokens from a calendar page into a full tri-date table.
 *
 * Step by step:
 *  1. Read the header: English month + year, two Bangla months and two Hijri months.
 *  2. Cluster the number tokens into cells by their pixel position.
 *  3. In each cell the biggest English number is the English day; the small Bangla
 *     and Arabic-Indic numbers are the Bangla and Hijri days.
 *  4. Red ink on a cell marks a holiday; the legend at the bottom gives the name.
 *  5. The cell where the small Bangla/Hijri number becomes 1 switches to the
 *     second month printed in the header.
 *  6. Missing cells are healed from the Bangla Academy / Hijri formulas. Printed
 *     numbers always win over the formula.
 *
 * This class is pure Kotlin (no Android classes) so it can be unit-tested on the JVM.
 */
object CalendarGridParser {

    private enum class DigitScript { ENGLISH, BANGLA, ARABIC }

    private data class DigitToken(
        val script: DigitScript,
        val value: Int,
        val token: OcrToken
    )

    private class Cell(
        var sumX: Float = 0f,
        var sumY: Float = 0f,
        var count: Int = 0
    ) {
        val cx: Float get() = sumX / count
        val cy: Float get() = sumY / count
        val tokens = ArrayList<DigitToken>()
    }

    private val gregorianMonthAliases: Map<String, Int> = buildMap {
        val en = listOf(
            "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december"
        )
        en.forEachIndexed { i, name ->
            put(name, i + 1)
            put(name.take(3), i + 1)
        }
        val shortEn = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        shortEn.forEachIndexed { i, name -> put(name, i + 1) }

        val bn = listOf(
            "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
            "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
        )
        bn.forEachIndexed { i, name -> put(name, i + 1) }
        put("জানুয়ারী", 1)
        put("ফেব্রুয়ারী", 2)
        put("সেপ্টে", 9)
        put("অক্টো", 10)
        put("নভে", 11)
        put("ডিসে", 12)
    }

    private val banglaMonthAliases: Map<String, Int> = buildMap {
        val canonical = TripleDateEngine.banglaMonthsBn
        canonical.forEachIndexed { i, n -> put(n, i) }
        put("বৈশাখ", 0); put("বৈসাখ", 0)
        put("জ্যৈষ্ঠ", 1); put("জৈষ্ঠ", 1); put("জ্যৈষ্ঠ", 1)
        put("আষাঢ়", 2); put("আষাঢ", 2); put("আষাঢ়", 2); put("আসাঢ়", 2)
        put("শ্রাবণ", 3); put("শ্রবণ", 3); put("স্রাবণ", 3)
        put("ভাদ্র", 4); put("ভাদুর", 4)
        put("আশ্বিন", 5); put("আশ্বিন", 5); put("আশিন", 5); put("অশ্বিন", 5)
        put("কার্তিক", 6); put("কার্তিক", 6); put("কার্তিক", 6); put("কার্তিক", 6); put("কার্তিক", 6)
        put("কার্তিক", 6); put("কার্তিক", 6)
        put("অগ্রহায়ণ", 7); put("অগ্রাহায়ণ", 7); put("অগ্রহাযন", 7); put("অগ্রহায়ন", 7)
        put("পৌষ", 8); put("পৌস", 8)
        put("মাঘ", 9)
        put("ফাল্গুন", 10); put("ফাল্গুন", 10); put("ফাল্গুন", 10); put("ফাগুন", 10); put("ফালগুন", 10)
        put("চৈত্র", 11); put("চৈত্র", 11); put("চৈত্র", 11); put("চৈত্র", 11); put("চৈত্র", 11); put("চৈত্র", 11); put("চৈত্র", 11)
    }

    private val hijriMonthAliases: Map<String, Int> = buildMap {
        TripleDateEngine.hijriMonthsBn.forEachIndexed { i, n -> put(normalizeArabic(n), i) }
        TripleDateEngine.hijriMonthsAr.forEachIndexed { i, n -> put(normalizeArabic(n), i) }
        val variants = listOf(
            listOf("মহররম", "মুহাররম", "মহাররম"),
            listOf("সফর", "সফর"),
            listOf("রবিউল আউয়াল", "রবিউলআউয়াল", "রবিউল আউয়াল"),
            listOf("রবিউস সানি", "রবিউস সানী", "রবিউস সানি"),
            listOf("জমাদিউল আউয়াল", "জমাদিউল আউয়াল", "জুমাদাল আউয়াল"),
            listOf("জমাদিউস সানি", "জমাদিউস সানী", "জুমাদাল সানি", "জমাদিউস সানি"),
            listOf("রজব", "রজব"),
            listOf("শাবান", "শাবান", "শাবান"),
            listOf("রমজান", "রমজান", "রমজান"),
            listOf("শাওয়াল", "শাওয়াল", "শাওয়াল"),
            listOf("জিলকদ", "জিলকাদ", "জিলকদ", "জিলকদ"),
            listOf("জিলহজ্জ", "জিলহজ", "জিলহজ্জ", "জিলহজ")
        )
        variants.forEachIndexed { i, list -> list.forEach { put(normalizeArabic(it), i) } }
    }

    private val weekdayWords = setOf(
        "শনিবার", "রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার",
        "শনি", "রবি", "সোম", "মঙ্গল", "বুধ", "বৃহঃ", "শুক্র",
        "saturday", "sunday", "monday", "tuesday", "wednesday", "thursday", "friday",
        "sat", "sun", "mon", "tue", "wed", "thu", "fri"
    )

    private fun normalizeArabic(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when {
                c in '\u064B'..'\u065F' || c == '\u0640' || c == '\u0670' -> {}
                c == 'أ' || c == 'إ' || c == 'آ' || c == 'ٱ' -> sb.append('ا')
                c == 'ة' -> sb.append('ه')
                c == 'ى' -> sb.append('ي')
                c == 'ؤ' -> sb.append('و')
                c == 'ئ' -> sb.append('ي')
                c == ' ' -> {}
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun normalizeBn(s: String): String = s.filter { it !in " \u200C\u200D" }

    private fun scriptOf(c: Char): Int = when {
        c in '\u09E6'..'\u09EF' -> 1
        c in '\u0660'..'\u0669' -> 2
        else -> 0
    }

    private fun parseDigitToken(token: OcrToken): DigitToken? {
        val cleaned = token.text.trim().trim('.', '।', ',', ':', '(', ')', '|', '[', ']', '-', '_', '\u0964')
        if (cleaned.isEmpty() || cleaned.length > 3) return null
        var script: DigitScript? = null
        val digits = StringBuilder()
        for (c in cleaned) {
            when {
                c in '0'..'9' -> {
                    if (script != null && script != DigitScript.ENGLISH) return null
                    script = DigitScript.ENGLISH
                    digits.append(c)
                }
                c in '\u09E6'..'\u09EF' -> {
                    if (script != null && script != DigitScript.BANGLA) return null
                    script = DigitScript.BANGLA
                    digits.append('0' + (c - '\u09E6'))
                }
                c in '\u0660'..'\u0669' -> {
                    if (script != null && script != DigitScript.ARABIC) return null
                    script = DigitScript.ARABIC
                    digits.append('0' + (c - '\u0660'))
                }
                else -> return null
            }
        }
        if (script == null || digits.isEmpty() || digits.length > 2) return null
        val value = digits.toString().toIntOrNull() ?: return null
        return DigitToken(script, value, token)
    }

    /** Groups tokens into text lines by vertical position. */
    private fun buildLines(tokens: List<OcrToken>, height: Float): List<Pair<Float, String>> {
        if (tokens.isEmpty()) return emptyList()
        val tol = (height * 0.018f).coerceAtLeast(6f)
        val sorted = tokens.sortedBy { it.cy }
        val lines = ArrayList<Pair<Float, StringBuilder>>()
        val lineY = ArrayList<Float>()
        for (t in sorted) {
            val lastY = lineY.lastOrNull()
            if (lastY != null && abs(t.cy - lastY) <= tol) {
                lines[lines.size - 1].second.append(' ').append(t.text)
            } else {
                lineY.add(t.cy)
                lines.add(t.cy to StringBuilder(t.text))
            }
        }
        return lines.map { it.first to it.second.toString() }
    }

    fun parse(
        tokens: List<OcrToken>,
        imageWidth: Float,
        imageHeight: Float,
        hijriOffsetDays: Int = 0,
        fallbackYear: Int = LocalDate.now().year
    ): CalendarParseResult {
        val warnings = ArrayList<String>()
        if (tokens.isEmpty() || imageWidth <= 0f || imageHeight <= 0f) {
            return CalendarParseResult(null, null, null, emptyList(), emptyList(), emptyList(), listOf("No text found on the page"))
        }

        val lines = buildLines(tokens, imageHeight)
        val headerLines = lines.filter { it.first < imageHeight * 0.34f }
        val headerText = headerLines.joinToString(" ") { it.second }
        val fullText = lines.joinToString(" ") { it.second }

        // ---- 1. Header: English month + year ----
        var englishMonth: Int? = null
        var englishYear: Int? = null
        val lowerHeader = headerText.lowercase(Locale.ENGLISH)
        // Prefer months with 4+ letters to avoid catching "may" inside a word.
        for ((alias, idx) in gregorianMonthAliases.entries.sortedByDescending { it.key.length }) {
            if (alias.length < 3) continue
            if (Regex("(?<![\\p{L}])" + Regex.escape(alias) + "(?![\\p{L}])").containsMatchIn(lowerHeader)) {
                englishMonth = idx
                break
            }
        }
        if (englishMonth == null) {
            val lowerFull = fullText.lowercase(Locale.ENGLISH)
            for ((alias, idx) in gregorianMonthAliases.entries.sortedByDescending { it.key.length }) {
                if (alias.length < 4) continue
                if (Regex("(?<![\\p{L}])" + Regex.escape(alias) + "(?![\\p{L}])").containsMatchIn(lowerFull)) {
                    englishMonth = idx
                    break
                }
            }
        }
        englishYear = Regex("\\b(20[2-4][0-9])\\b").find(headerText)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("\\b(20[2-4][0-9])\\b").find(fullText)?.groupValues?.get(1)?.toIntOrNull()
        val year = englishYear ?: fallbackYear
        if (englishMonth == null) warnings.add("English month name was not found in the header")

        // ---- Header: Bangla months (ordered) ----
        val banglaMonths = orderedMonths(headerLines, { normalizeBn(it) }, banglaMonthAliases)
            .ifEmpty { orderedMonths(lines, { normalizeBn(it) }, banglaMonthAliases) }
        if (banglaMonths.isEmpty()) warnings.add("Bangla month name was not found")

        // ---- Header: Hijri months (ordered) ----
        val hijriMonths = orderedHijriMonths(headerLines)
            .ifEmpty { orderedHijriMonths(lines) }
        if (hijriMonths.isEmpty()) warnings.add("Hijri month name was not found")

        // ---- 2. Digit tokens (grid only) ----
        val allDigits = tokens.mapNotNull { parseDigitToken(it) }
        // Legend sits in the bottom part of the page; keep those tokens for step 4.
        val gridTokens = allDigits.filter { it.token.cy in (imageHeight * 0.08f)..(imageHeight * 0.90f) }
        val cells = clusterCells(gridTokens, imageWidth, imageHeight)
        val legendTokens = tokens.filter { it.top > imageHeight * 0.74f }
        val legend = parseLegend(legendTokens, imageHeight)

        // Pick one cell per English day: the one with the most script evidence.
        val best = HashMap<Int, Cell>()
        for (cell in cells) {
            val eng = cell.tokens.filter { it.script == DigitScript.ENGLISH && it.value in 1..31 }
                .maxByOrNull { it.token.height * (it.token.right - it.token.left) } ?: continue
            val bangla = cell.tokens.firstOrNull { it.script == DigitScript.BANGLA && it.value in 1..31 }
            val arabic = cell.tokens.firstOrNull { it.script == DigitScript.ARABIC && it.value in 1..30 }
            if (eng.value !in 1..31) continue
            val score = cell.tokens.size * 10 + (if (bangla != null) 6 else 0) + (if (arabic != null) 6 else 0)
            val prev = best[eng.value]
            if (prev == null || score > prev.score()) best[eng.value] = cell
        }
        // Remove legend clusters that accidentally landed inside the grid band.
        val legendDayNumbers = legend.keys
        for (d in legendDayNumbers) {
            val c = best[d] ?: continue
            val eng = c.tokens.firstOrNull { it.script == DigitScript.ENGLISH && it.value == d }
            val hasSmall = c.tokens.any { it.script != DigitScript.ENGLISH }
            if (eng != null && eng.token.cy > imageHeight * 0.84f && !hasSmall) best.remove(d)
        }

        if (englishMonth == null || best.isEmpty()) {
            return CalendarParseResult(
                year = englishYear,
                month = englishMonth,
                englishMonthLabel = englishMonth?.let { TripleDateEngine.gregorianMonthsEn[it - 1] },
                banglaMonthsFound = banglaMonths,
                hijriMonthsFound = hijriMonths,
                days = emptyList(),
                warnings = warnings + "No calendar grid could be read"
            )
        }

        val monthLen = runCatching { YearMonth.of(year, englishMonth).lengthOfMonth() }.getOrDefault(31)
        val sortedDays = best.keys.filter { it in 1..monthLen }.sorted()

        // ---- 3-5. Build each day ----
        var banglaMonthCurrent: Int? = banglaMonths.firstOrNull()
        var hijriMonthCurrent: Int? = hijriMonths.firstOrNull()
        var banglaSwitched = banglaMonths.size < 2
        var hijriSwitched = hijriMonths.size < 2

        val records = ArrayList<CalendarDayRecord>()
        for (day in sortedDays) {
            val cell = best[day] ?: continue
            val date = LocalDate.of(year, englishMonth, day)
            val computed = TripleDateEngine.triple(date, hijriOffsetDays)

            val printedBn = cell.tokens.firstOrNull { it.script == DigitScript.BANGLA }?.value?.takeIf { it in 1..31 }
            val printedAr = cell.tokens.firstOrNull { it.script == DigitScript.ARABIC }?.value?.takeIf { it in 1..30 }

            // Month switch: the cell where the small number becomes 1 belongs to the second header month.
            if (!banglaSwitched && printedBn == 1) {
                banglaMonthCurrent = banglaMonths.getOrNull(1) ?: banglaMonthCurrent
                banglaSwitched = true
            }
            if (!hijriSwitched && printedAr == 1) {
                hijriMonthCurrent = hijriMonths.getOrNull(1) ?: hijriMonthCurrent
                hijriSwitched = true
            }

            val bnMonth = banglaMonthCurrent ?: computed.bangla.monthIndex
            val bnYear = banglaYearFor(date, bnMonth) ?: computed.bangla.year
            val bnDay = printedBn?.takeIf { it <= TripleDateEngine.banglaMonthLength(bnYear, bnMonth) }
                ?: computed.bangla.day

            val arMonth = hijriMonthCurrent ?: computed.hijri.monthIndex
            val arYear = hijriYearFor(date, arMonth, hijriOffsetDays) ?: computed.hijri.year
            val arDay = printedAr ?: computed.hijri.day

            val isRed = cell.tokens.any { it.token.isRed }
            val legendName = legend[day]
            val holiday = isRed || legendName != null
            val holidayName = if (holiday) legendName else null

            records.add(
                CalendarDayRecord(
                    date = date,
                    englishDay = day,
                    banglaDay = bnDay,
                    banglaMonthIndex = bnMonth,
                    banglaYear = bnYear,
                    hijriDay = arDay,
                    hijriMonthIndex = arMonth,
                    hijriYear = arYear,
                    isHoliday = holiday,
                    holidayName = holidayName,
                    source = "ocr",
                    confidence = 1f
                )
            )
        }

        val parsedCount = records.size
        if (parsedCount < 8) {
            warnings.add("Only $parsedCount day cells were recognised; import the page again with a sharper photo")
        }

        // ---- 6. Self-healing: fill missing days from the formulas ----
        var filled = 0
        if (parsedCount >= 8) {
            val byDay = records.associateBy { it.englishDay }
            val complete = ArrayList<CalendarDayRecord>(monthLen)
            for (day in 1..monthLen) {
                val existing = byDay[day]
                if (existing != null) {
                    complete.add(existing)
                } else {
                    val date = LocalDate.of(year, englishMonth, day)
                    val t = TripleDateEngine.triple(date, hijriOffsetDays)
                    val legendName = legend[day]
                    complete.add(
                        CalendarDayRecord(
                            date = date,
                            englishDay = day,
                            banglaDay = t.bangla.day,
                            banglaMonthIndex = t.bangla.monthIndex,
                            banglaYear = t.bangla.year,
                            hijriDay = t.hijri.day,
                            hijriMonthIndex = t.hijri.monthIndex,
                            hijriYear = t.hijri.year,
                            isHoliday = legendName != null,
                            holidayName = legendName,
                            source = "auto",
                            confidence = 0.55f
                        )
                    )
                    filled++
                }
            }
            if (filled > 0) warnings.add("$filled missing day(s) were healed with the Bangla/Hijri formula")
            return CalendarParseResult(
                year = year,
                month = englishMonth,
                englishMonthLabel = TripleDateEngine.gregorianMonthsEn[englishMonth - 1],
                banglaMonthsFound = banglaMonths,
                hijriMonthsFound = hijriMonths,
                days = complete,
                warnings = warnings
            )
        }

        return CalendarParseResult(
            year = year,
            month = englishMonth,
            englishMonthLabel = TripleDateEngine.gregorianMonthsEn[englishMonth - 1],
            banglaMonthsFound = banglaMonths,
            hijriMonthsFound = hijriMonths,
            days = records,
            warnings = warnings
        )
    }

    private fun Cell.score(): Int = tokens.size * 10 + (if (tokens.any { it.script == DigitScript.BANGLA }) 6 else 0) +
        (if (tokens.any { it.script == DigitScript.ARABIC }) 6 else 0)

    private fun clusterCells(tokens: List<DigitToken>, width: Float, height: Float): List<Cell> {
        val xTol = width * 0.055f
        val yTol = height * 0.042f
        val cells = ArrayList<Cell>()
        for (t in tokens.sortedBy { it.token.cy }) {
            val match = cells.firstOrNull { c ->
                abs(c.cx - t.token.cx) <= xTol && abs(c.cy - t.token.cy) <= yTol
            }
            if (match != null) {
                match.tokens.add(t)
                match.sumX += t.token.cx
                match.sumY += t.token.cy
                match.count++
            } else {
                val c = Cell()
                c.tokens.add(t)
                c.sumX = t.token.cx
                c.sumY = t.token.cy
                c.count = 1
                cells.add(c)
            }
        }
        return cells
    }

    private fun orderedMonths(
        lines: List<Pair<Float, String>>,
        norm: (String) -> String,
        aliases: Map<String, Int>
    ): List<Int> {
        val found = ArrayList<Int>()
        val normalizedAliases = aliases.entries.sortedByDescending { it.key.length }
        for ((_, rawLine) in lines.sortedBy { it.first }) {
            val line = norm(rawLine)
            if (line.isEmpty()) continue
            // Scan left to right, preferring the longest alias at each position.
            var i = 0
            var lastMatchEnd = -1
            while (i < line.length) {
                var matched = false
                for ((alias, idx) in normalizedAliases) {
                    if (alias.isNotEmpty() && line.startsWith(alias, i)) {
                        if (i >= lastMatchEnd) {
                            if (found.lastOrNull() != idx) found.add(idx)
                            lastMatchEnd = i + alias.length
                        }
                        i += alias.length
                        matched = true
                        break
                    }
                }
                if (!matched) i++
            }
        }
        return found
    }

    private fun orderedHijriMonths(lines: List<Pair<Float, String>>): List<Int> {
        val found = ArrayList<Int>()
        val aliases = hijriMonthAliases.entries.sortedByDescending { it.key.length }
        for ((_, rawLine) in lines.sortedBy { it.first }) {
            val normLine = normalizeArabic(rawLine)
            val compact = normLine.filter { it !in " \u200C\u200D" }
            var i = 0
            var lastEnd = -1
            while (i < compact.length) {
                var matched = false
                for ((alias, idx) in aliases) {
                    if (alias.isNotEmpty() && compact.startsWith(alias, i)) {
                        if (i >= lastEnd) {
                            if (found.lastOrNull() != idx) found.add(idx)
                            lastEnd = i + alias.length
                        }
                        i += alias.length
                        matched = true
                        break
                    }
                }
                if (!matched) i++
            }
        }
        return found
    }

    private fun banglaYearFor(date: LocalDate, monthIndex: Int): Int? {
        val approx = TripleDateEngine.banglaDate(date).year
        for (y in intArrayOf(approx - 1, approx, approx + 1)) {
            val start = TripleDateEngine.banglaMonthStart(y, monthIndex)
            val len = TripleDateEngine.banglaMonthLength(y, monthIndex)
            if (date >= start && date < start.plusDays(len.toLong())) return y
        }
        return null
    }

    private fun hijriYearFor(date: LocalDate, monthIndex: Int, offset: Int): Int? {
        val approx = TripleDateEngine.hijriDate(date, offset).year
        var best: Int? = null
        var bestDelta = Long.MAX_VALUE
        for (y in intArrayOf(approx - 1, approx, approx + 1)) {
            val mid = TripleDateEngine.hijriToGregorian(y, monthIndex, 15, offset) ?: continue
            val delta = abs(ChronoUnit.DAYS.between(mid, date))
            if (delta < bestDelta) {
                bestDelta = delta
                best = y
            }
        }
        return best
    }

    /**
     * Reads holiday legend lines such as "২৫ ডিসেম্বর : বড়দিন" or
     * "16 December - Victory Day" and maps day number -> holiday name.
     */
    private fun parseLegend(tokens: List<OcrToken>, imageHeight: Float): Map<Int, String> {
        if (tokens.isEmpty()) return emptyMap()
        val lines = buildLines(tokens, imageHeight)
        val out = LinkedHashMap<Int, String>()
        val digitRegex = Regex("([0-9]{1,2}|[\\u09E6-\\u09EF]{1,2}|[\\u0660-\\u0669]{1,2})")
        for ((_, rawLine) in lines.sortedBy { it.first }) {
            val line = rawLine.trim()
            if (line.length < 4) continue
            val lower = line.lowercase(Locale.ENGLISH)
            val words = line.split(' ').filter { it.isNotBlank() }
            // Skip weekday header rows.
            if (words.all { w -> weekdayWords.contains(w.lowercase(Locale.ENGLISH)) || parseDigitToken(OcrToken(w, 0f, 0f, 0f, 0f)) != null || w == "|" }) continue
            val m = Regex("^[^\\p{L}\\p{N}]*" + digitRegex.pattern + "\\s*(?:শে|ই|লা|রা|ঠা|st|nd|rd|th)?\\s*[,\\.।\\-–—:]*\\s*(.+)$").find(line)
                ?: continue
            val dayNum = parseDigitValue(m.groupValues[1]) ?: continue
            if (dayNum !in 1..31) continue
            var name = m.groupValues[2].trim().trim('|', '-', '–', '—', ':', '.', ',', '।', ' ')
            // Remove a leading Gregorian month name (keeps the reason text).
            val firstWord = name.split(' ').firstOrNull()?.lowercase(Locale.ENGLISH) ?: ""
            if (gregorianMonthAliases.containsKey(firstWord)) {
                name = name.removePrefix(name.split(' ').first()).trim().trim(':','-','–','—','.', ',')
            }
            name = name.replace(Regex("^[:\\-–—\\s।]+"), "").trim()
            if (name.length < 2 || name.lowercase(Locale.ENGLISH) in weekdayWords) continue
            // Reject grid-like lines.
            if (digitRegex.findAll(line).count() > 2) continue
            if (!out.containsKey(dayNum)) out[dayNum] = name
        }
        return out
    }

    private fun parseDigitValue(raw: String): Int? {
        val t = OcrToken(raw, 0f, 0f, 0f, 0f)
        return parseDigitToken(t)?.value
    }
}
