package com.lexora.app.voice.zonos

import com.ibm.icu.text.Normalizer2

/**
 * Multilingual text normalizer for Zyphra ZONOS3-Mini unified single-pass speech synthesis.
 *
 * Design rules:
 *  - Uses ICU4J Unicode NFC normalization while strictly preserving all Bangla vowel
 *    signs / conjuncts (কার / ফলা / যুক্তবর্ণ, including ZWJ/ZWNJ inside Bangla words)
 *    and Arabic Harakat (জবর, জের, পেশ, তানবীন, তাশদীদ, সুকূন, খাড়া জবর, etc.).
 *  - Keeps mixed-script sentences (English + Bangla + Arabic) unified inside a SINGLE
 *    output string (never splits into separate TTS prompts).
 *  - Does NOT wrap Arabic in BiDi isolate characters (U+2066..U+2069), since those
 *    are display-only formatting marks that waste or confuse TTS tokenizer tokens.
 *  - Expands currency, dates, times, percentages, decimals, numbers, ordinals, and
 *    common abbreviations in their matching local script language context.
 */
object MultilingualTextNormalizer {

    enum class ScriptContext {
        ENGLISH,
        BANGLA,
        ARABIC
    }

    private val nfc: Normalizer2 = Normalizer2.getNFCInstance()

    // ----- Regexes (compiled once) -----

    private val multiSpaceRegex = Regex("[\\s\\u00A0]+")
    private val spaceBeforePunctRegex = Regex("\\s+([,.!?।،؛؟])")
    private val markdownNoiseRegex = Regex("[*_`~#>\\[\\]()|]")
    private val bidiFormatMarksRegex = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val controlCharsRegex = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    // Digit classes covering ASCII, Bangla, Arabic-Indic, and Extended Arabic-Indic
    private const val D = "0-9\\u09E6-\\u09EF\\u0660-\\u0669\\u06F0-\\u06F9"
    private const val NUM_BODY = "[$D]+(?:[,\\u066C][$D]{2,3})*(?:[.٫][$D]+)?"
    private const val INT_BODY = "[$D]+(?:[,\\u066C][$D]{2,3})*"
    private const val INT_PLAIN = "[$D]+"

    // Currency symbols & codes
    private val currencyPrefixRegex = Regex(
        "(?<![A-Za-z0-9\\u0980-\\u09FF\\u0621-\\u064A])" +
            "(৳|\\$|﷼|€|£|₹|Tk\\.|BDT|USD|SAR|EUR|GBP|INR|Rs\\.)\\s*($NUM_BODY)" +
            "(?![A-Za-z0-9\\u09E6-\\u09EF\\u0660-\\u0669\\u06F0-\\u06F9])"
    )
    private val currencyPostfixRegex = Regex(
        "(?<![A-Za-z0-9\\u0980-\\u09FF\\u0621-\\u064A])" +
            "($NUM_BODY)\\s*(৳|\\$|﷼|€|£|₹|ر\\.س\\.?|BDT|USD|SAR|EUR|GBP|INR)" +
            "(?![A-Za-z0-9\\u0980-\\u09FF\\u0621-\\u064A])"
    )

    // Date patterns
    private val isoDateRegex = Regex(
        "(?<![$D\\w])([$D]{4})([-/.])([$D]{1,2})\\2([$D]{1,2})(?![$D\\w])"
    )
    private val numericDateRegex = Regex(
        "(?<![$D\\w])([$D]{1,2})([-/.])([$D]{1,2})\\2([$D]{2}|[$D]{4})(?![$D\\w])"
    )
    private val enMonthNamesPattern =
        "January|February|March|April|May|June|July|August|September|October|November|December|" +
            "Jan\\.?|Feb\\.?|Mar\\.?|Apr\\.?|Jun\\.?|Jul\\.?|Aug\\.?|Sep\\.?|Sept\\.?|Oct\\.?|Nov\\.?|Dec\\.?"
    private val enDayMonthYearRegex = Regex(
        "\\b([$D]{1,2})(?:st|nd|rd|th)?\\s+($enMonthNamesPattern)(?:,?\\s+([$D]{4}))?\\b",
        RegexOption.IGNORE_CASE
    )
    private val enMonthDayYearRegex = Regex(
        "\\b($enMonthNamesPattern)\\s+([$D]{1,2})(?:st|nd|rd|th)?(?:,?\\s+([$D]{4}))?\\b",
        RegexOption.IGNORE_CASE
    )

    // Time pattern: optional seconds + optional AM/PM/a.m./p.m./ص/م or Bangla টা/টায়
    private val timeRegex = Regex(
        "(?<![$D:\\w])([$D]{1,2}):([$D]{2})(?::([$D]{2}))?" +
            "(?:\\s*(a\\.m\\.|p\\.m\\.|AM|PM|am|pm|ص|م|টায়|টা)(?![A-Za-z\\u0621-\\u064A\\u0980-\\u09FF]))?" +
            "(?![$D:])"
    )

    // Percentage pattern (supports % and Arabic ٪ U+066A)
    private val percentRegex = Regex(
        "(?<![$D\\w])($NUM_BODY)\\s*([%٪])"
    )

    // Decimal pattern (supports . and Arabic decimal separator ٫ U+066B)
    private val decimalRegex = Regex(
        "(?<![A-Za-z$D])(-|−)?([$D]+(?:[,\\u066C][$D]{2,3})*)([.٫])([$D]+)(?![A-Za-z$D])"
    )

    // English ordinal pattern (1st, 2nd, 3rd, 4th, 25th...)
    private val enOrdinalRegex = Regex(
        "\\b([0-9]+)(st|nd|rd|th)\\b",
        RegexOption.IGNORE_CASE
    )

    // Bangla ordinal suffix pattern (১ম, ২য়, ৩য়, ৪র্থ, ৫ম, ৬ষ্ঠ, ৭ম, ৮ম, ৯ম, ১০ম)
    private val bnOrdinalRegex = Regex(
        "(?<![\\u09E6-\\u09EF])([\\u09E6-\\u09EF]+)(ম|য়|র্থ|ষ্ঠ)(?![\\u0980-\\u09FF])"
    )

    // Standalone integer pattern (ASCII, Bangla, or Arabic-Indic)
    private val integerRegex = Regex(
        "(?<![A-Za-z${D}_])(-|−)?($INT_BODY)(?![A-Za-z${D}_])"
    )

    // Standalone ampersand
    private val ampersandRegex = Regex("\\s*&\\s*")

    // ----- Abbreviation tables (longest keys first where prefixes overlap) -----

    private val englishAbbreviations: List<Pair<String, String>> = listOf(
        "e.g." to "for example",
        "i.e." to "that is",
        "Prof." to "Professor",
        "Engr." to "Engineer",
        "Capt." to "Captain",
        "Govt." to "Government",
        "Dept." to "Department",
        "Blvd." to "Boulevard",
        "approx." to "approximately",
        "Mrs." to "Missus",
        "Dr." to "Doctor",
        "Mr." to "Mister",
        "Ms." to "Miss",
        "Sr." to "Senior",
        "Jr." to "Junior",
        "St." to "Saint",
        "Rd." to "Road",
        "Ave." to "Avenue",
        "Ltd." to "Limited",
        "Inc." to "Incorporated",
        "Co." to "Company",
        "No." to "number",
        "vs." to "versus",
        "etc." to "etcetera",
        "Tel." to "Telephone",
        "Ext." to "Extension",
        "Ref." to "Reference",
        "Max." to "Maximum",
        "Min." to "Minimum",
        "Gen." to "General",
        "Col." to "Colonel",
        "Hon." to "Honorable"
    )

    private val banglaAbbreviations: List<Pair<String, String>> = listOf(
        "বি.দ্র." to "বিশেষ দ্রষ্টব্য",
        "অধ্যা." to "অধ্যাপক",
        "ইঞ্জি." to "ইঞ্জিনিয়ার",
        "টেলি." to "টেলিফোন",
        "রোড." to "রোড",
        "মোঃ" to "মোহাম্মদ",
        "মো." to "মোহাম্মদ",
        "ড." to "ডাক্তার",
        "মি." to "মিস্টার",
        "তাং" to "তারিখ",
        "তা." to "তারিখ",
        "নং" to "নম্বর",
        "পৃ." to "পৃষ্ঠা",
        "ইং" to "ইংরেজি",
        "বাং" to "বাংলা",
        "হি." to "হিজরি"
    )

    private val arabicAbbreviations: List<Pair<String, String>> = listOf(
        "أ.د." to "أستاذ دكتور",
        "د." to "دكتور",
        "أ." to "أستاذ",
        "ﷺ" to "صلى الله عليه وسلم",
        "ﷻ" to "جل جلاله",
        "رح" to "رحمه الله",
        "رض" to "رضي الله عنه"
    )

    // Precompiled abbreviation regexes
    private val englishAbbrRegexes = englishAbbreviations.map { (abbr, expanded) ->
        Regex("(?<![A-Za-z])" + Regex.escape(abbr) + "(?![A-Za-z])") to expanded
    }
    private val banglaAbbrRegexes = banglaAbbreviations.map { (abbr, expanded) ->
        Regex("(?<![\\u0980-\\u09FF])" + Regex.escape(abbr) + "(?![\\u0980-\\u09FF])") to expanded
    }
    private val arabicAbbrRegexes = arabicAbbreviations.map { (abbr, expanded) ->
        Regex("(?<![\\u0600-\\u06FF])" + Regex.escape(abbr) + "(?![\\u0600-\\u06FF])") to expanded
    }

    // ----- Month name tables -----

    private val enMonths = arrayOf(
        "", "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )
    private val enMonthLookup = mapOf(
        "jan" to 1, "january" to 1,
        "feb" to 2, "february" to 2,
        "mar" to 3, "march" to 3,
        "apr" to 4, "april" to 4,
        "may" to 5,
        "jun" to 6, "june" to 6,
        "jul" to 7, "july" to 7,
        "aug" to 8, "august" to 8,
        "sep" to 9, "sept" to 9, "september" to 9,
        "oct" to 10, "october" to 10,
        "nov" to 11, "november" to 11,
        "dec" to 12, "december" to 12
    )
    private val bnMonths = arrayOf(
        "", "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন",
        "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"
    )
    private val arMonths = arrayOf(
        "", "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
        "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
    )

    // ----- Number-to-word tables -----

    private val enOnes = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )
    private val enTens = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )
    private val enOrdinalOnes = arrayOf(
        "zeroth", "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth",
        "tenth", "eleventh", "twelfth", "thirteenth", "fourteenth", "fifteenth", "sixteenth",
        "seventeenth", "eighteenth", "nineteenth"
    )
    private val enOrdinalTens = arrayOf(
        "", "", "twentieth", "thirtieth", "fortieth", "fiftieth", "sixtieth", "seventieth",
        "eightieth", "ninetieth"
    )

    // Complete standard Bangla (প্রমিত বাংলা) lookup for 0..99
    private val bnUnder100 = arrayOf(
        "শূন্য", "এক", "দুই", "তিন", "চার", "পাঁচ", "ছয়", "সাত", "আট", "নয়",
        "দশ", "এগারো", "বারো", "তেরো", "চৌদ্দ", "পনেরো", "ষোলো", "সতেরো", "আঠারো", "উনিশ",
        "বিশ", "একুশ", "বাইশ", "তেইশ", "চব্বিশ", "পঁচিশ", "ছাব্বিশ", "সাতাশ", "আটাশ", "ঊনত্রিশ",
        "ত্রিশ", "একত্রিশ", "বত্রিশ", "তেত্রিশ", "চৌত্রিশ", "পঁয়ত্রিশ", "ছত্রিশ", "সাঁইত্রিশ", "আটত্রিশ", "ঊনচল্লিশ",
        "চল্লিশ", "একচল্লিশ", "বিয়াল্লিশ", "তেতাল্লিশ", "চুয়াল্লিশ", "পঁয়তাল্লিশ", "ছেচল্লিশ", "সাতচল্লিশ", "আটচল্লিশ", "ঊনপঞ্চাশ",
        "পঞ্চাশ", "একান্ন", "বায়ান্ন", "তিপ্পান্ন", "চুয়ান্ন", "পঞ্চান্ন", "ছাপ্পান্ন", "সাতান্ন", "আটান্ন", "ঊনষাট",
        "ষাট", "একষট্টি", "বাষট্টি", "তেষট্টি", "চৌষট্টি", "পঁয়ষট্টি", "ছেষট্টি", "সাতষট্টি", "আটষট্টি", "ঊনসত্তর",
        "সত্তর", "একাত্তর", "বাহাত্তর", "তিয়াত্তর", "চুয়াত্তর", "পঁচাত্তর", "ছিয়াত্তর", "সাতাত্তর", "আটাত্তর", "ঊনআশি",
        "আশি", "একাশি", "বিরাশি", "তিরাশি", "চুরাশি", "পঁচাশি", "ছিয়াশি", "সাতাশি", "আটাশি", "ঊননব্বই",
        "নব্বই", "একানব্বই", "বিরানব্বই", "তিরানব্বই", "চুরানব্বই", "পঁচানব্বই", "ছিয়ানব্বই", "সাতানব্বই", "আটানব্বই", "নিরানব্বই"
    )
    private val bnOrdinals = mapOf(
        1 to "প্রথম", 2 to "দ্বিতীয়", 3 to "তৃতীয়", 4 to "চতুর্থ", 5 to "পঞ্চম",
        6 to "ষষ্ঠ", 7 to "সপ্তম", 8 to "অষ্টম", 9 to "নবম", 10 to "দশম"
    )

    // Standard Modern Standard Arabic number words
    private val arOnes = arrayOf(
        "صفر", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة",
        "عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر", "خمسة عشر", "ستة عشر",
        "سبعة عشر", "ثمانية عشر", "تسعة عشر"
    )
    private val arTens = arrayOf(
        "", "", "عشرون", "ثلاثون", "أربعون", "خمسون", "ستون", "سبعون", "ثمانون", "تسعون"
    )
    private val arHundreds = arrayOf(
        "", "مئة", "مئتان", "ثلاثمئة", "أربعمئة", "خمسمئة", "ستمئة", "سبعمئة", "ثمانمئة", "تسعمئة"
    )

    // ----- Currency metadata -----

    private data class CurrencyInfo(
        val enSingular: String,
        val enPlural: String,
        val enMinorSingular: String,
        val enMinorPlural: String,
        val bnMajor: String,
        val bnMinor: String,
        val arMajor: String,
        val arMinor: String
    )

    private val currencyBySymbol = mapOf(
        "৳" to CurrencyInfo("taka", "taka", "poisha", "poisha", "টাকা", "পয়সা", "تاكا", "بويشا"),
        "Tk." to CurrencyInfo("taka", "taka", "poisha", "poisha", "টাকা", "পয়সা", "تاكا", "بويشا"),
        "BDT" to CurrencyInfo("taka", "taka", "poisha", "poisha", "টাকা", "পয়সা", "تاكا", "بويشا"),
        "$" to CurrencyInfo("dollar", "dollars", "cent", "cents", "ডলার", "সেন্ট", "دولار", "سنت"),
        "USD" to CurrencyInfo("dollar", "dollars", "cent", "cents", "ডলার", "সেন্ট", "دولار", "سنت"),
        "﷼" to CurrencyInfo("riyal", "riyals", "halala", "halalas", "রিয়াল", "হালালা", "ريال", "هللة"),
        "ر.س" to CurrencyInfo("riyal", "riyals", "halala", "halalas", "রিয়াল", "হালালা", "ريال", "هللة"),
        "ر.س." to CurrencyInfo("riyal", "riyals", "halala", "halalas", "রিয়াল", "হালালা", "ريال", "هللة"),
        "SAR" to CurrencyInfo("riyal", "riyals", "halala", "halalas", "রিয়াল", "হালালা", "ريال", "هللة"),
        "€" to CurrencyInfo("euro", "euros", "cent", "cents", "ইউরো", "সেন্ট", "يورو", "سنت"),
        "EUR" to CurrencyInfo("euro", "euros", "cent", "cents", "ইউরো", "সেন্ট", "يورو", "سنت"),
        "£" to CurrencyInfo("pound", "pounds", "penny", "pence", "পাউন্ড", "পেন্স", "جنيه", "بنس"),
        "GBP" to CurrencyInfo("pound", "pounds", "penny", "pence", "পাউন্ড", "পেন্স", "جنيه", "بنس"),
        "₹" to CurrencyInfo("rupee", "rupees", "paise", "paise", "রুপি", "পয়সা", "روبية", "بيسا"),
        "Rs." to CurrencyInfo("rupee", "rupees", "paise", "paise", "রুপি", "পয়সা", "روبية", "بيسا"),
        "INR" to CurrencyInfo("rupee", "rupees", "paise", "paise", "রুপি", "পয়সা", "روبية", "بيسا")
    )

    // ----- Public API -----

    /**
     * Normalizes [text] into a single unified spoken prompt string suitable for ZONOS3-Mini.
     * Mixed English, Bangla, and Arabic text remain together in reading order.
     */
    fun normalize(text: String): String {
        if (text.isBlank()) return ""

        var s = cleanNoise(text)
        if (s.isEmpty()) return ""

        // Step 1: Expand currency before dates/times/numbers so symbols stay attached to amounts
        s = expandCurrency(s)

        // Step 2: Expand dates before times/numbers
        s = expandDates(s)

        // Step 3: Expand times before standalone numbers
        s = expandTimes(s)

        // Step 4: Expand percentages before decimals/integers
        s = expandPercentages(s)

        // Step 5: Expand common abbreviations (script-aware boundary safe)
        s = expandAbbreviations(s)

        // Step 6: Expand ampersands in their surrounding script context
        s = expandAmpersands(s)

        // Step 7: Expand decimals before integers
        s = expandDecimals(s)

        // Step 8: Expand ordinals (English "25th", Bangla "১ম")
        s = expandOrdinals(s)

        // Step 9: Expand remaining standalone integers
        s = expandIntegers(s)

        // Step 10: Collapse whitespace, tidy punctuation spacing, and ensure final NFC
        s = multiSpaceRegex.replace(s, " ")
        s = spaceBeforePunctRegex.replace(s, "$1")
        return nfcNormalize(s.trim())
    }

    /** Alias for ZONOS3-Mini single-prompt speech preparation. */
    fun normalizeForZonos(text: String): String = normalize(text)

    /**
     * Applies ICU4J Unicode NFC normalization while strictly preserving all Bangla
     * vowel signs / conjuncts (কার/ফলা/যুক্তবর্ণ) and Arabic Harakat.
     */
    fun nfcNormalize(text: String): String = nfc.normalize(text)

    /**
     * Removes emoji sequences, markdown markers, BiDi isolate/format controls, and ASCII
     * control characters while preserving Bangla vowel signs, conjuncts, ZWJ/ZWNJ inside
     * Bangla words, Arabic harakat, digits, currency symbols, and sentence punctuation.
     */
    fun cleanNoise(text: String): String {
        var s = bidiFormatMarksRegex.replace(text, "")
        s = stripEmojiPreservingBanglaJoiners(s)
        s = nfcNormalize(s)
        s = controlCharsRegex.replace(s, " ")
        s = markdownNoiseRegex.replace(s, " ")
        s = multiSpaceRegex.replace(s, " ")
        return s.trim()
    }

    /**
     * Detects the primary script of an entire string, falling back to [ScriptContext.ENGLISH].
     */
    fun detectPrimaryScript(text: String): ScriptContext {
        for (c in text) {
            scriptOfLetter(c)?.let { return it }
        }
        return ScriptContext.ENGLISH
    }

    /**
     * Detects the local script context for a match at `[startIndex, endIndex)` inside [text].
     * Native Bangla/Arabic digits immediately establish their script; otherwise the closest
     * letter within the same clause (preceding preferred, then following) determines context.
     */
    fun detectContext(text: String, startIndex: Int, endIndex: Int): ScriptContext {
        val safeStart = startIndex.coerceIn(0, text.length)
        val safeEnd = endIndex.coerceIn(safeStart, text.length)
        for (i in safeStart until safeEnd) {
            when (text[i]) {
                in '\u09E6'..'\u09EF' -> return ScriptContext.BANGLA
                in '\u0660'..'\u0669', in '\u06F0'..'\u06F9', '\u066A', '\u066B', '\u066C' ->
                    return ScriptContext.ARABIC
            }
        }
        // Look backward inside the same clause first
        for (i in safeStart - 1 downTo 0) {
            val c = text[i]
            if (isClauseBoundary(c, text, i)) break
            scriptOfLetter(c)?.let { return it }
        }
        // Look forward inside the same clause
        for (i in safeEnd until text.length) {
            val c = text[i]
            if (isClauseBoundary(c, text, i)) break
            scriptOfLetter(c)?.let { return it }
        }
        // Fallback across full text (nearest left, then right)
        for (i in safeStart - 1 downTo 0) {
            scriptOfLetter(text[i])?.let { return it }
        }
        for (i in safeEnd until text.length) {
            scriptOfLetter(text[i])?.let { return it }
        }
        return ScriptContext.ENGLISH
    }

    /**
     * Converts a non-negative integer into spoken words for the requested [ScriptContext].
     * Values above 999,999,999,999 are spoken digit-by-digit.
     */
    fun numberToWords(value: Long, context: ScriptContext): String {
        if (value < 0L) {
            val prefix = when (context) {
                ScriptContext.ENGLISH -> "minus"
                ScriptContext.BANGLA -> "মাইনাস"
                ScriptContext.ARABIC -> "ناقص"
            }
            return "$prefix ${numberToWords(-value, context)}"
        }
        if (value > 999_999_999_999L) {
            return digitsToWords(value.toString(), context)
        }
        return when (context) {
            ScriptContext.ENGLISH -> englishNumberToWords(value)
            ScriptContext.BANGLA -> banglaNumberToWords(value)
            ScriptContext.ARABIC -> arabicNumberToWords(value)
        }
    }

    // ----- Pipeline stages -----

    private fun expandCurrency(text: String): String {
        val afterPrefix = currencyPrefixRegex.replace(text) { m ->
            val symbol = m.groupValues[1]
            val rawAmount = m.groupValues[2]
            val info = currencyBySymbol[symbol] ?: return@replace m.value
            val ctx = detectContext(text, m.range.first, m.range.last + 1)
            " ${formatCurrency(rawAmount, info, ctx)} "
        }
        return currencyPostfixRegex.replace(afterPrefix) { m ->
            val rawAmount = m.groupValues[1]
            val symbol = m.groupValues[2]
            val info = currencyBySymbol[symbol] ?: return@replace m.value
            val ctx = detectContext(afterPrefix, m.range.first, m.range.last + 1)
            " ${formatCurrency(rawAmount, info, ctx)} "
        }
    }

    private fun formatCurrency(rawAmount: String, info: CurrencyInfo, ctx: ScriptContext): String {
        val normalized = toAsciiNumber(rawAmount)
        val parts = normalized.split('.', limit = 2)
        val wholeStr = parts[0]
        val fracStr = parts.getOrNull(1)

        if (wholeStr.length > 12) {
            val spoken = expandDecimalOrInt(rawAmount, ctx)
            return "$spoken ${majorCurrencyUnit(info, 2L, ctx)}"
        }
        val whole = wholeStr.toLongOrNull() ?: return expandDecimalOrInt(rawAmount, ctx)
        val majorUnit = majorCurrencyUnit(info, whole, ctx)

        if (fracStr.isNullOrEmpty()) {
            return "${numberToWords(whole, ctx)} $majorUnit"
        }
        // Standard 1-2 digit currency minor units (cents / poisha / halalas / pence)
        if (fracStr.length <= 2) {
            val minorVal = if (fracStr.length == 1) (fracStr + "0").toLongOrNull() ?: 0L
            else fracStr.toLongOrNull() ?: 0L
            if (minorVal == 0L) {
                return "${numberToWords(whole, ctx)} $majorUnit"
            }
            val minorUnit = minorCurrencyUnit(info, minorVal, ctx)
            return when (ctx) {
                ScriptContext.ENGLISH ->
                    "${numberToWords(whole, ctx)} $majorUnit and ${numberToWords(minorVal, ctx)} $minorUnit"
                ScriptContext.BANGLA ->
                    "${numberToWords(whole, ctx)} $majorUnit ${numberToWords(minorVal, ctx)} $minorUnit"
                ScriptContext.ARABIC ->
                    "${numberToWords(whole, ctx)} $majorUnit و${numberToWords(minorVal, ctx)} $minorUnit"
            }
        }
        // 3+ fractional digits: speak as decimal
        val spoken = expandDecimalOrInt(rawAmount, ctx)
        return "$spoken ${majorCurrencyUnit(info, 2L, ctx)}"
    }

    private fun majorCurrencyUnit(info: CurrencyInfo, count: Long, ctx: ScriptContext): String = when (ctx) {
        ScriptContext.ENGLISH -> if (count == 1L) info.enSingular else info.enPlural
        ScriptContext.BANGLA -> info.bnMajor
        ScriptContext.ARABIC -> info.arMajor
    }

    private fun minorCurrencyUnit(info: CurrencyInfo, count: Long, ctx: ScriptContext): String = when (ctx) {
        ScriptContext.ENGLISH -> if (count == 1L) info.enMinorSingular else info.enMinorPlural
        ScriptContext.BANGLA -> info.bnMinor
        ScriptContext.ARABIC -> info.arMinor
    }

    private fun expandDates(text: String): String {
        var s = isoDateRegex.replace(text) { m ->
            val year = toAsciiNumber(m.groupValues[1]).toIntOrNull() ?: return@replace m.value
            val month = toAsciiNumber(m.groupValues[3]).toIntOrNull() ?: return@replace m.value
            val day = toAsciiNumber(m.groupValues[4]).toIntOrNull() ?: return@replace m.value
            if (month !in 1..12 || day !in 1..31) return@replace m.value
            val ctx = detectContext(text, m.range.first, m.range.last + 1)
            formatDate(day, month, year, ctx)
        }

        s = numericDateRegex.replace(s) { m ->
            val first = toAsciiNumber(m.groupValues[1]).toIntOrNull() ?: return@replace m.value
            val second = toAsciiNumber(m.groupValues[3]).toIntOrNull() ?: return@replace m.value
            val rawYear = toAsciiNumber(m.groupValues[4]).toIntOrNull() ?: return@replace m.value
            val year = if (m.groupValues[4].length == 2) 2000 + rawYear else rawYear
            val (day, month) = when {
                first in 1..31 && second in 1..12 -> first to second
                first in 1..12 && second in 13..31 -> second to first
                else -> return@replace m.value
            }
            val ctx = detectContext(s, m.range.first, m.range.last + 1)
            formatDate(day, month, year, ctx)
        }

        s = enDayMonthYearRegex.replace(s) { m ->
            val day = toAsciiNumber(m.groupValues[1]).toIntOrNull() ?: return@replace m.value
            val monthKey = m.groupValues[2].trimEnd('.').lowercase()
            val month = enMonthLookup[monthKey] ?: return@replace m.value
            if (day !in 1..31) return@replace m.value
            val year = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { toAsciiNumber(it).toIntOrNull() }
            formatDate(day, month, year, ScriptContext.ENGLISH)
        }

        s = enMonthDayYearRegex.replace(s) { m ->
            val monthKey = m.groupValues[1].trimEnd('.').lowercase()
            val month = enMonthLookup[monthKey] ?: return@replace m.value
            val day = toAsciiNumber(m.groupValues[2]).toIntOrNull() ?: return@replace m.value
            if (day !in 1..31) return@replace m.value
            val year = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { toAsciiNumber(it).toIntOrNull() }
            formatDate(day, month, year, ScriptContext.ENGLISH)
        }

        return s
    }

    private fun formatDate(day: Int, month: Int, year: Int?, ctx: ScriptContext): String = when (ctx) {
        ScriptContext.ENGLISH -> {
            val base = "${englishOrdinalToWords(day)} ${enMonths[month]}"
            if (year != null) "$base ${englishNumberToWords(year.toLong())}" else base
        }
        ScriptContext.BANGLA -> {
            val base = "${banglaNumberToWords(day.toLong())} ${bnMonths[month]}"
            if (year != null) "$base ${banglaNumberToWords(year.toLong())}" else base
        }
        ScriptContext.ARABIC -> {
            val base = "${arabicNumberToWords(day.toLong())} ${arMonths[month]}"
            if (year != null) "$base ${arabicNumberToWords(year.toLong())}" else base
        }
    }

    private fun expandTimes(text: String): String = timeRegex.replace(text) { m ->
        val hStr = toAsciiNumber(m.groupValues[1])
        val minStr = toAsciiNumber(m.groupValues[2])
        val secStr = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { toAsciiNumber(it) }
        val meridianRaw = m.groupValues[4].trim()

        val hour = hStr.toIntOrNull() ?: return@replace m.value
        val minute = minStr.toIntOrNull() ?: return@replace m.value
        val second = secStr?.toIntOrNull()
        if (hour !in 0..23 || minute !in 0..59) return@replace m.value
        if (second != null && second !in 0..59) return@replace m.value
        val hasAmPm = meridianRaw.equals("AM", ignoreCase = true) ||
            meridianRaw.equals("a.m.", ignoreCase = true) ||
            meridianRaw.equals("PM", ignoreCase = true) ||
            meridianRaw.equals("p.m.", ignoreCase = true) ||
            meridianRaw == "ص" || meridianRaw == "م"
        if (hasAmPm && hour !in 1..12) return@replace m.value

        val ctx = detectTimeContext(text, m.range.first, m.range.last + 1, meridianRaw)
        formatTime(hour, minute, second, meridianRaw, ctx)
    }

    private fun detectTimeContext(
        text: String,
        start: Int,
        end: Int,
        meridianRaw: String
    ): ScriptContext {
        // Explicit script digits win immediately
        for (i in start until end) {
            when (text[i]) {
                in '\u09E6'..'\u09EF' -> return ScriptContext.BANGLA
                in '\u0660'..'\u0669', in '\u06F0'..'\u06F9' -> return ScriptContext.ARABIC
            }
        }
        // Explicit script meridiem/classifier markers win
        if (meridianRaw == "ص" || meridianRaw == "م") return ScriptContext.ARABIC
        if (meridianRaw == "টা" || meridianRaw == "টায়") return ScriptContext.BANGLA
        return detectContext(text, start, end)
    }

    private fun formatTime(
        hour: Int,
        minute: Int,
        second: Int?,
        meridianRaw: String,
        ctx: ScriptContext
    ): String {
        val isAm = meridianRaw.equals("AM", ignoreCase = true) ||
            meridianRaw.equals("a.m.", ignoreCase = true) ||
            meridianRaw == "ص"
        val isPm = meridianRaw.equals("PM", ignoreCase = true) ||
            meridianRaw.equals("p.m.", ignoreCase = true) ||
            meridianRaw == "م"
        val hasBnLocative = meridianRaw == "টায়"

        return when (ctx) {
            ScriptContext.ENGLISH -> {
                val hWord = englishNumberToWords(hour.toLong())
                val core = when {
                    minute == 0 && second == null -> if (isAm || isPm) hWord else "$hWord o'clock"
                    minute < 10 -> "$hWord oh ${englishNumberToWords(minute.toLong())}"
                    else -> "$hWord ${englishNumberToWords(minute.toLong())}"
                }
                val withSec = if (second != null) "$core and ${englishNumberToWords(second.toLong())} seconds" else core
                when {
                    isAm -> "$withSec A M"
                    isPm -> "$withSec P M"
                    else -> withSec
                }
            }
            ScriptContext.BANGLA -> {
                val hWord = banglaNumberToWords(hour.toLong())
                val core = when {
                    minute == 0 && second == null -> if (hasBnLocative) "${hWord}টায়" else "${hWord}টা"
                    second == null -> {
                        val minPart = "${hWord}টা ${banglaNumberToWords(minute.toLong())}"
                        if (hasBnLocative) "$minPart মিনিটে" else minPart
                    }
                    else -> {
                        val secPart = "${hWord}টা ${banglaNumberToWords(minute.toLong())} ${banglaNumberToWords(second.toLong())} সেকেন্ড"
                        if (hasBnLocative) "${secPart}ে" else secPart
                    }
                }
                when {
                    isAm -> "$core এ এম"
                    isPm -> "$core পি এম"
                    else -> core
                }
            }
            ScriptContext.ARABIC -> {
                val hWord = arabicNumberToWords(hour.toLong())
                val core = when {
                    minute == 0 && second == null -> "$hWord تماماً"
                    else -> "$hWord و${arabicNumberToWords(minute.toLong())}"
                }
                val withSec = if (second != null) "$core و${arabicNumberToWords(second.toLong())} ثانية" else core
                when {
                    isAm -> "$withSec صباحاً"
                    isPm -> "$withSec مساءً"
                    else -> withSec
                }
            }
        }
    }

    private fun expandPercentages(text: String): String = percentRegex.replace(text) { m ->
        val rawNum = m.groupValues[1]
        val ctx = detectContext(text, m.range.first, m.range.last + 1)
        val spoken = expandDecimalOrInt(rawNum, ctx)
        val unit = when (ctx) {
            ScriptContext.ENGLISH -> "percent"
            ScriptContext.BANGLA -> "শতাংশ"
            ScriptContext.ARABIC -> "بالمئة"
        }
        "$spoken $unit"
    }

    private fun expandAbbreviations(text: String): String {
        var s = text
        for ((regex, expanded) in englishAbbrRegexes) {
            s = regex.replace(s, expanded)
        }
        for ((regex, expanded) in banglaAbbrRegexes) {
            s = regex.replace(s, expanded)
        }
        for ((regex, expanded) in arabicAbbrRegexes) {
            s = regex.replace(s, expanded)
        }
        return s
    }

    private fun expandAmpersands(text: String): String = ampersandRegex.replace(text) { m ->
        val ctx = detectContext(text, m.range.first, m.range.last + 1)
        when (ctx) {
            ScriptContext.ENGLISH -> " and "
            ScriptContext.BANGLA -> " এবং "
            ScriptContext.ARABIC -> " و"
        }
    }

    private fun expandDecimals(text: String): String = decimalRegex.replace(text) { m ->
        val sign = m.groupValues[1]
        val wholeRaw = m.groupValues[2]
        val fracRaw = m.groupValues[4]
        val ctx = detectContext(text, m.range.first, m.range.last + 1)
        formatDecimal(sign.isNotEmpty(), wholeRaw, fracRaw, ctx)
    }

    private fun expandOrdinals(text: String): String {
        var s = enOrdinalRegex.replace(text) { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            englishOrdinalToWords(n)
        }
        s = bnOrdinalRegex.replace(s) { m ->
            val n = toAsciiNumber(m.groupValues[1]).toIntOrNull() ?: return@replace m.value
            bnOrdinals[n] ?: banglaNumberToWords(n.toLong())
        }
        return s
    }

    private fun expandIntegers(text: String): String = integerRegex.replace(text) { m ->
        val sign = m.groupValues[1]
        val rawInt = m.groupValues[2]
        val digits = toAsciiNumber(rawInt)
        val ctx = detectContext(text, m.range.first, m.range.last + 1)
        val minusWord = if (sign.isNotEmpty()) {
            when (ctx) {
                ScriptContext.ENGLISH -> "minus "
                ScriptContext.BANGLA -> "মাইনাস "
                ScriptContext.ARABIC -> "ناقص "
            }
        } else ""
        val spoken = if (digits.length > 12) {
            digitsToWords(digits, ctx)
        } else {
            val value = digits.toLongOrNull() ?: return@replace m.value
            numberToWords(value, ctx)
        }
        "$minusWord$spoken"
    }

    private fun expandDecimalOrInt(rawNum: String, ctx: ScriptContext): String {
        val cleaned = toAsciiNumber(rawNum)
        val dot = cleaned.indexOf('.')
        return if (dot >= 0) {
            val whole = cleaned.substring(0, dot)
            val frac = cleaned.substring(dot + 1)
            formatDecimal(negative = false, wholeRaw = whole, fracRaw = frac, ctx = ctx)
        } else {
            if (cleaned.length > 12) digitsToWords(cleaned, ctx)
            else numberToWords(cleaned.toLongOrNull() ?: 0L, ctx)
        }
    }

    private fun formatDecimal(
        negative: Boolean,
        wholeRaw: String,
        fracRaw: String,
        ctx: ScriptContext
    ): String {
        val wholeDigits = toAsciiNumber(wholeRaw)
        val fracDigits = toAsciiNumber(fracRaw)
        val wholeWords = if (wholeDigits.length > 12) digitsToWords(wholeDigits, ctx)
        else numberToWords(wholeDigits.toLongOrNull() ?: 0L, ctx)
        val fracWords = digitsToWords(fracDigits, ctx)
        val pointWord = when (ctx) {
            ScriptContext.ENGLISH -> "point"
            ScriptContext.BANGLA -> "দশমিক"
            ScriptContext.ARABIC -> "فاصلة"
        }
        val minusPrefix = if (negative) {
            when (ctx) {
                ScriptContext.ENGLISH -> "minus "
                ScriptContext.BANGLA -> "মাইনাস "
                ScriptContext.ARABIC -> "ناقص "
            }
        } else ""
        return "$minusPrefix$wholeWords $pointWord $fracWords"
    }

    private fun digitsToWords(asciiDigits: String, ctx: ScriptContext): String =
        asciiDigits.mapNotNull { ch ->
            if (ch in '0'..'9') {
                val d = ch - '0'
                when (ctx) {
                    ScriptContext.ENGLISH -> enOnes[d]
                    ScriptContext.BANGLA -> bnUnder100[d]
                    ScriptContext.ARABIC -> arOnes[d]
                }
            } else null
        }.joinToString(" ")

    // ----- Script / Unicode helpers -----

    private fun toAsciiNumber(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            when (c) {
                in '0'..'9' -> sb.append(c)
                in '\u09E6'..'\u09EF' -> sb.append(('0'.code + (c.code - 0x09E6)).toChar())
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (c.code - 0x0660)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (c.code - 0x06F0)).toChar())
                '.', '٫' -> sb.append('.')
                ',', '\u066C' -> { /* strip thousands grouping separator */ }
            }
        }
        return sb.toString()
    }

    private fun isBanglaChar(c: Char): Boolean = c in '\u0980'..'\u09FF'

    private fun isBanglaLetterOrMark(c: Char): Boolean =
        c in '\u0980'..'\u09FF' && (c.isLetter() || c in '\u0981'..'\u0983' || c in '\u09BC'..'\u09CD')

    private fun isArabicLetterOrMark(c: Char): Boolean {
        val inRanges = c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' ||
            c in '\u08A0'..'\u08FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF'
        return inRanges && (c.isLetter() || c in '\u064B'..'\u065F' || c == '\u0670' ||
            c in '\u06D6'..'\u06ED')
    }

    private fun scriptOfLetter(c: Char): ScriptContext? = when {
        isBanglaLetterOrMark(c) -> ScriptContext.BANGLA
        isArabicLetterOrMark(c) -> ScriptContext.ARABIC
        c in 'A'..'Z' || c in 'a'..'z' || c in '\u00C0'..'\u024F' -> ScriptContext.ENGLISH
        else -> null
    }

    private fun isClauseBoundary(c: Char, text: String, index: Int): Boolean = when (c) {
        '\n', '\r', '।', '॥', '؟', '!', '?' -> true
        '.' -> index + 1 >= text.length || text[index + 1].isWhitespace()
        else -> false
    }

    /**
     * Strips emoji codepoints and emoji-only ZWJ/variation selectors while strictly
     * keeping ZWJ (U+200D) and ZWNJ (U+200C) whenever adjacent to Bangla script
     * characters (e.g., র‍্যাব, explicit hasanta non-joining).
     */
    private fun stripEmojiPreservingBanglaJoiners(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            when {
                isEmojiCodePoint(cp) || cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 -> {
                    // Replace pictographic emoji with space so adjacent words never merge
                    if (isEmojiCodePoint(cp)) sb.append(' ')
                }
                cp == 0x200C || cp == 0x200D -> {
                    val prevIsBangla = i > 0 && isBanglaChar(text[i - 1])
                    val nextIsBangla = i + charCount < text.length && isBanglaChar(text[i + charCount])
                    if (prevIsBangla || nextIsBangla) {
                        sb.appendCodePoint(cp)
                    }
                }
                else -> sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF ||
            cp in 0x1FC00..0x1FFFF ||
            cp in 0x2600..0x27BF ||
            cp in 0x2300..0x23FF ||
            cp in 0x2B50..0x2B55 ||
            cp == 0x203C || cp == 0x2049 ||
            cp == 0x2122 || cp == 0x2139 ||
            cp in 0x2194..0x2199 ||
            cp in 0x21A9..0x21AA ||
            cp in 0x2934..0x2935 ||
            cp in 0x3030..0x303D ||
            cp == 0x3297 || cp == 0x3299

    // ----- English number words -----

    private fun englishNumberToWords(value: Long): String {
        if (value == 0L) return "zero"
        val parts = ArrayList<String>(4)
        var n = value

        val billions = n / 1_000_000_000L
        if (billions > 0L) {
            parts.add("${englishUnder1000(billions.toInt())} billion")
            n %= 1_000_000_000L
        }
        val millions = n / 1_000_000L
        if (millions > 0L) {
            parts.add("${englishUnder1000(millions.toInt())} million")
            n %= 1_000_000L
        }
        val thousands = n / 1_000L
        if (thousands > 0L) {
            parts.add("${englishUnder1000(thousands.toInt())} thousand")
            n %= 1_000L
        }
        if (n > 0L) {
            parts.add(englishUnder1000(n.toInt()))
        }
        return parts.joinToString(" ")
    }

    private fun englishUnder1000(n: Int): String {
        val parts = ArrayList<String>(3)
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) parts.add("${enOnes[hundreds]} hundred")
        if (rem >= 20) {
            val t = enTens[rem / 10]
            val o = rem % 10
            parts.add(if (o > 0) "$t ${enOnes[o]}" else t)
        } else if (rem > 0) {
            parts.add(enOnes[rem])
        }
        return parts.joinToString(" ")
    }

    private fun englishOrdinalToWords(n: Int): String = when {
        n < 0 -> "minus ${englishOrdinalToWords(-n)}"
        n < 20 -> enOrdinalOnes[n]
        n < 100 -> {
            val t = n / 10
            val o = n % 10
            if (o == 0) enOrdinalTens[t] else "${enTens[t]} ${enOrdinalOnes[o]}"
        }
        n % 100 == 0 -> "${englishNumberToWords(n.toLong())}th"
        else -> {
            val base = (n / 100) * 100
            "${englishNumberToWords(base.toLong())} ${englishOrdinalToWords(n % 100)}"
        }
    }

    // ----- Bangla number words (South Asian crore/lakh/hajar/shoto system) -----

    private fun banglaNumberToWords(value: Long): String {
        if (value == 0L) return bnUnder100[0]
        val parts = ArrayList<String>(5)
        var n = value

        val crores = n / 10_000_000L
        if (crores > 0L) {
            parts.add("${banglaNumberToWords(crores)} কোটি")
            n %= 10_000_000L
        }
        val lakhs = n / 100_000L
        if (lakhs > 0L) {
            parts.add("${bnUnder100[lakhs.toInt()]} লক্ষ")
            n %= 100_000L
        }
        val thousands = n / 1_000L
        if (thousands > 0L) {
            parts.add("${bnUnder100[thousands.toInt()]} হাজার")
            n %= 1_000L
        }
        val hundreds = n / 100L
        if (hundreds > 0L) {
            parts.add("${bnUnder100[hundreds.toInt()]} শত")
            n %= 100L
        }
        if (n > 0L) {
            parts.add(bnUnder100[n.toInt()])
        }
        return parts.joinToString(" ")
    }

    // ----- Arabic number words (Modern Standard Arabic) -----

    private fun arabicNumberToWords(value: Long): String {
        if (value == 0L) return arOnes[0]
        val parts = ArrayList<String>(4)
        var n = value

        val billions = (n / 1_000_000_000L).toInt()
        if (billions > 0) {
            parts.add(arabicScalePhrase(billions, "مليار", "ملياران", "مليارات"))
            n %= 1_000_000_000L
        }
        val millions = (n / 1_000_000L).toInt()
        if (millions > 0) {
            parts.add(arabicScalePhrase(millions, "مليون", "مليونان", "ملايين"))
            n %= 1_000_000L
        }
        val thousands = (n / 1_000L).toInt()
        if (thousands > 0) {
            parts.add(arabicScalePhrase(thousands, "ألف", "ألفان", "آلاف"))
            n %= 1_000L
        }
        if (n > 0L) {
            parts.add(arabicUnder1000(n.toInt()))
        }
        return parts.joinToString(" و")
    }

    private fun arabicScalePhrase(
        count: Int,
        singular: String,
        dual: String,
        plural: String
    ): String = when (count) {
        1 -> singular
        2 -> dual
        in 3..10 -> "${arOnes[count]} $plural"
        else -> "${arabicUnder1000(count)} $singular"
    }

    private fun arabicUnder1000(n: Int): String {
        val parts = ArrayList<String>(3)
        val hundreds = n / 100
        val rem = n % 100
        if (hundreds > 0) parts.add(arHundreds[hundreds])
        if (rem >= 20) {
            val o = rem % 10
            val t = arTens[rem / 10]
            if (o > 0) {
                parts.add(arOnes[o])
                parts.add(t)
            } else {
                parts.add(t)
            }
        } else if (rem > 0) {
            parts.add(arOnes[rem])
        }
        return parts.joinToString(" و")
    }
}
