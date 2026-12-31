package com.lexora.app.voice

import com.ibm.icu.text.Normalizer2

/**
 * Text clean-up before speaking or storing:
 *  - Unicode NFC (keeps Bangla kar/phala signs joined, e.g. ে + া -> ো)
 *  - Arabic BiDi shielding (U+2067 ... U+2069) so mixed text never flips RTL order
 *  - abbreviation, time and currency expansion into spoken words
 *  - stripping of markdown/emoji noise
 */
object TextNormalizer {

    private val nfc: Normalizer2 = Normalizer2.getNFCInstance()

    private val englishAbbreviations = mapOf(
        "Dr." to "Doctor", "Mr." to "Mister", "Mrs." to "Missus", "Ms." to "Miss",
        "Prof." to "Professor", "St." to "Saint", "Rd." to "Road", "Ave." to "Avenue",
        "No." to "number", "approx." to "approximately", "etc." to "etcetera",
        "e.g." to "for example", "i.e." to "that is", "vs." to "versus", "&" to " and ",
        "Ltd." to "Limited", "Govt." to "Government", "Rs." to "Rupees", "Tk." to "Taka"
    )

    private val banglaAbbreviations = mapOf(
        "ড." to "ডাক্তার", "ডঃ" to "ডক্টর", "শ্রী." to "শ্রী", "তা." to "তারিখ", "তাং" to "তারিখ",
        "ইং" to "ইংরেজি", "বাং" to "বাংলা", "হি." to "হিজরি", "মো." to "মোহাম্মদ", "মোঃ" to "মোহাম্মদ",
        "সাং." to "সংখ্যা", "নং" to "নম্বর", "টেলি." to "টেলিফোন", "রোড." to "রোড"
    )

    private val arabicAbbreviations = mapOf(
        "ص" to "صلى الله عليه وسلم", "رح" to "رحمه الله", "د." to "دكتور"
    )

    // Fixes common Bangla TTS G2P mispronunciations (e.g. স্স -> ছ/চ, আ+হ+ম -> রেহমানী রেহিম)
    // while keeping Bangla conjuncts (যুক্তবর্ণ) and Arabic-origin words Sahih & clear.
    private val banglaPronunciationFixes: List<Pair<Regex, String>> = listOf(
        Regex("আ[স্‌]+সালামু\\s*আলাইকুম") to "আসসালামু আলাইকুম",
        Regex("আসালামু\\s*আলাইকুম") to "আসসালামু আলাইকুম",
        Regex("ওয়া\\s*আলাইকুমু[স্‌]+\\s*সালাম|ওয়ালাইকুমু[স্‌]+\\s*সালাম|ওয়ালাইকুম\\s*আসসালাম") to "ওয়া আলাইকুমুস সালাম",
        Regex("বিসমিল্লাহ[িী][র্র]?\\s*র[াে]?হ্?মানি[র্র]?\\s*র[াে]?হ[ীি]ম") to "বিসমিল্লাহির রাহ\u200Cমানির রাহিম",
        Regex("আলহামদু\\s*লিল্লাহ|আলহামদুলিল্লাহ") to "আলহামদু লিল্লাহ",
        Regex("ইন\\s*শা\\s*আল্লাহ|ইনশাআল্লাহ") to "ইনশা আল্লাহ",
        Regex("মা\\s*শা\\s*আল্লাহ|মাশাআল্লাহ") to "মাশা আল্লাহ",
        Regex("আল্লাহু\\s*আকবার|আল্লাহুআকবার") to "আল্লাহু আকবার",
        Regex("সাল্লাল্লাহু\\s*আলাইহি\\s*ওয়া\\s*সাল্লাম|সাল্লাল্লাহু\\s*আলাইহি\\s*ওয়াসাল্লাম") to "সাল্লাল্লাহু আলাইহি ওয়া সাল্লাম"
    )

    private val markdownChars = Regex("[*_`~#>\\[\\]()|]")
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]")
    private val multiSpace = Regex("[\\s\\u00A0]+")
    private val strayJoiners = Regex("(?<!\\u09CD)[\\u200C\\u200D](?!\\u09CD)")
    private val controlChars = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]")
    private val timePattern = Regex("\\b(\\d{1,2}):(\\d{2})\\b")
    private val englishAbbrevPatterns by lazy {
        englishAbbreviations.map { (k, v) -> Regex("(?<![\\p{L}])" + Regex.escape(k)) to v }
    }
    private val arabicAbbrevPatterns by lazy {
        arabicAbbreviations.map { (k, v) -> Regex("(?<![\\p{L}])" + Regex.escape(k) + "(?![\\p{L}])") to v }
    }

    fun nfcNormalize(text: String): String = nfc.normalize(text)

    /** Removes markdown, emoji, tatweel and control characters while preserving Bangla virama joiners & Arabic harakat. */
    fun clean(text: String): String {
        var s = nfcNormalize(text)
        s = strayJoiners.replace(s, "")
        s = s.replace("\u0640", "") // Arabic tatweel/kashida
        s = emoji.replace(s, " ")
        s = markdownChars.replace(s, " ")
        s = controlChars.replace(s, " ")
        val out = StringBuilder(s.length)
        var lastSpace = false
        for (c in s) {
            val isSpace = c == ' ' || c == '\n' || c == '\t' || c == '\r'
            if (isSpace) {
                if (!lastSpace) out.append(' ')
                lastSpace = true
            } else {
                out.append(c)
                lastSpace = false
            }
        }
        return out.toString().trim()
    }

    /**
     * Wraps every Arabic run with First-Strong-Isolate (U+2067) and Pop-Directional-Isolate (U+2069).
     * Bangla and English parts are untouched, so bidi rendering and reading stay in order.
     */
    fun shieldArabic(text: String): String {
        val out = StringBuilder()
        var inArabic = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val isArabic = TtsScriptRouter.isArabicLetter(c) || c in '\u0660'..'\u0669'
            if (isArabic && !inArabic) {
                out.append('\u2067')
                inArabic = true
            } else if (!isArabic && inArabic) {
                // Keep a closing punctuation that belongs to the Arabic sentence inside the isolate.
                if (c in "،؛؟.,!?" && (i + 1 >= text.length || text[i + 1] == ' ')) {
                    out.append(c)
                    out.append('\u2069')
                    inArabic = false
                    i++
                    continue
                }
                out.append('\u2069')
                inArabic = false
            }
            out.append(c)
            i++
        }
        if (inArabic) out.append('\u2069')
        return out.toString()
    }

    /** Full pipeline for display/storage. */
    fun normalizeForDisplay(text: String): String = shieldArabic(clean(text))

    /** Normalizes Bangla words/conjuncts for accurate, Sahih TTS pronunciation. */
    fun normalizeBanglaPronunciation(text: String): String {
        var s = text
        for ((pattern, replacement) in banglaPronunciationFixes) {
            s = pattern.replace(s, replacement)
        }
        return s
    }

    /** Expands abbreviations, times and currency so TTS reads them naturally. */
    fun expandForSpeech(text: String): String {
        var s = normalizeBanglaPronunciation(text)
        for ((pattern, v) in englishAbbrevPatterns) {
            s = pattern.replace(s, v)
        }
        for ((k, v) in banglaAbbreviations) s = s.replace(k, v)
        for ((pattern, v) in arabicAbbrevPatterns) {
            s = pattern.replace(s, v)
        }
        // Time: 10:30 -> "10 30" (engines read the digits in the surrounding language)
        s = timePattern.replace(s) { m ->
            val h = m.groupValues[1]
            val min = m.groupValues[2]
            if (min == "00") " $h " else "$h $min"
        }
        // Currency symbols
        s = s.replace("৳", " টাকা ").replace("$", " dollar ").replace("€", " euro ")
        return multiSpace.replace(s, " ").trim()
    }

    /** Clean + expand + NFC. Arabic chars remain intact; isolates are added by [normalizeForDisplay]. */
    fun normalizeForSpeech(text: String): String {
        val expanded = expandForSpeech(clean(text))
        return nfcNormalize(expanded)
    }
}
