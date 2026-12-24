package com.lexora.app

import com.lexora.app.voice.zonos.MultilingualTextNormalizer
import com.lexora.app.voice.zonos.MultilingualTextNormalizer.ScriptContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultilingualTextNormalizerTest {

    // ----- Unicode NFC & Script Preservation -----

    @Test
    fun nfcComposesBanglaSplitVowelSignsAndPreservesConjuncts() {
        // ে (U+09C7) + া (U+09BE) -> ো (U+09CB), ে + ৗ (U+09D7) -> ৌ (U+09CC)
        assertEquals("\u09CB", MultilingualTextNormalizer.nfcNormalize("\u09C7\u09BE"))
        assertEquals("\u09CC", MultilingualTextNormalizer.nfcNormalize("\u09C7\u09D7"))

        // Conjuncts (যুক্তবর্ণ), ফলা, and vowel signs (কার) must survive full normalization
        val bangla = "বিশ্ববিদ্যালয় ক্ষমা জ্ঞান বিজ্ঞান র\u200D্যাব"
        val out = MultilingualTextNormalizer.normalize(bangla)
        assertTrue(out.contains("বিশ্ববিদ্যালয়"))
        assertTrue(out.contains("ক্ষমা"))
        assertTrue(out.contains("জ্ঞান"))
        assertTrue(out.contains("বিজ্ঞান"))
        // ZWJ inside Bangla word র‍্যাব (U+200D) must be strictly preserved
        assertTrue("Expected Bangla ZWJ to be preserved in: $out", out.contains("র\u200D্যাব"))
    }

    @Test
    fun arabicHarakatAreStrictlyPreservedAndNoBidiIsolatesAdded() {
        // Contains Fatha, Kasra, Damma, Tanween (fathatan/dammatan/kasratan), Shadda, Sukun, superscript alef
        val voweled = "\u2067بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ — الْحَمْدُ لِلَّهِ، كِتَابٌ كِتَابًا كِتَابٍ\u2069"
        val out = MultilingualTextNormalizer.normalize(voweled)

        // All Arabic harakat must remain intact
        assertTrue("Fatha (জবর) missing: $out", out.contains('\u064E'))
        assertTrue("Kasra (জের) missing: $out", out.contains('\u0650'))
        assertTrue("Damma (পেশ) missing: $out", out.contains('\u064F'))
        assertTrue("Shadda (তাশদীদ) missing: $out", out.contains('\u0651'))
        assertTrue("Sukun (সুকূন) missing: $out", out.contains('\u0652'))
        assertTrue("Fathatan (তানবীন) missing: $out", out.contains('\u064B'))
        assertTrue("Dammatan (তানবীন) missing: $out", out.contains('\u064C'))
        assertTrue("Kasratan (তানবীন) missing: $out", out.contains('\u064D'))
        assertTrue("Superscript alef missing: $out", out.contains('\u0670'))

        // Display-only BiDi isolate chars must be stripped for clean TTS prompts
        assertFalse(out.contains('\u2067'))
        assertFalse(out.contains('\u2069'))
    }

    @Test
    fun cleanNoiseStripsMarkdownAndEmojiSequencesWithoutBreakingBangla() {
        val raw = "**Hello** _world_ `ok` \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67 \uD83C\uDF89 র\u200D্যাব!"
        val out = MultilingualTextNormalizer.normalize(raw)
        assertFalse(out.contains('*'))
        assertFalse(out.contains('_'))
        assertFalse(out.contains('`'))
        assertFalse(out.contains("\uD83C\uDF89"))
        assertTrue(out.contains("Hello world ok"))
        assertTrue(out.contains("র\u200D্যাব!"))
    }

    // ----- English Expansions -----

    @Test
    fun englishNumbersDecimalsOrdinalsAndAbbreviationsExpand() {
        assertEquals("zero", MultilingualTextNormalizer.numberToWords(0, ScriptContext.ENGLISH))
        assertEquals(
            "one thousand two hundred fifty",
            MultilingualTextNormalizer.numberToWords(1250, ScriptContext.ENGLISH)
        )
        assertEquals(
            "Doctor Rahman and Mister Karim met Professor Ali.",
            MultilingualTextNormalizer.normalize("Dr. Rahman & Mr. Karim met Prof. Ali.")
        )
        assertEquals(
            "Temperature is minus three point one four degrees.",
            MultilingualTextNormalizer.normalize("Temperature is -3.14 degrees.")
        )
        assertEquals(
            "You won first place with twenty five percent bonus.",
            MultilingualTextNormalizer.normalize("You won 1st place with 25% bonus.")
        )
        assertEquals(
            "Running ZONOS3 version two.",
            MultilingualTextNormalizer.normalize("Running ZONOS3 version 2.")
        )
    }

    @Test
    fun englishTimesDatesAndCurrenciesExpand() {
        assertEquals(
            "Alarm at ten thirty A M and ten oh five P M.",
            MultilingualTextNormalizer.normalize("Alarm at 10:30 AM and 10:05 PM.")
        )
        assertEquals(
            "Lunch at twelve o'clock.",
            MultilingualTextNormalizer.normalize("Lunch at 12:00.")
        )
        assertEquals(
            "Due on twenty fifth December two thousand twenty six.",
            MultilingualTextNormalizer.normalize("Due on 25/12/2026.")
        )
        assertEquals(
            "Event on twenty fifth December two thousand twenty six.",
            MultilingualTextNormalizer.normalize("Event on 2026-12-25.")
        )
        assertEquals(
            "Scheduled for twenty fifth December two thousand twenty six.",
            MultilingualTextNormalizer.normalize("Scheduled for Dec 25, 2026.")
        )
        assertEquals(
            "Paid twelve dollars and fifty cents, one dollar, and five hundred taka.",
            MultilingualTextNormalizer.normalize("Paid $12.50, $1, and ৳500.")
        )
        assertEquals(
            "Total is one hundred riyals and twelve point five percent tax.",
            MultilingualTextNormalizer.normalize("Total is ﷼100 and 12.5% tax.")
        )
        assertEquals(
            "Bill: two hundred fifty taka.",
            MultilingualTextNormalizer.normalize("Bill: Tk. 250.")
        )
    }

    // ----- Bangla Expansions -----

    @Test
    fun banglaNumbersTimesDatesCurrenciesPercentagesAndAbbreviationsExpand() {
        assertEquals(
            "এক লক্ষ পঁচিশ হাজার",
            MultilingualTextNormalizer.numberToWords(125_000, ScriptContext.BANGLA)
        )
        assertEquals(
            "এক কোটি",
            MultilingualTextNormalizer.numberToWords(10_000_000, ScriptContext.BANGLA)
        )
        assertEquals(
            "ডাক্তার মোহাম্মদ রহিমের বিল এক হাজার দুই শত পঞ্চাশ টাকা পঞ্চাশ পয়সা।",
            MultilingualTextNormalizer.normalize("ড. মো. রহিমের বিল ৳১,২৫০.৫০।")
        )
        assertEquals(
            "মিটিং সকাল দশটা ত্রিশ মিনিটে শুরু।",
            MultilingualTextNormalizer.normalize("মিটিং সকাল ১০:৩০ টায় শুরু।")
        )
        assertEquals(
            "ছাড় পঁচিশ শতাংশ এবং তারিখ পঁচিশ ডিসেম্বর দুই হাজার ছাব্বিশ।",
            MultilingualTextNormalizer.normalize("ছাড় ২৫% & তারিখ ২৫/১২/২০২৬।")
        )
        assertEquals(
            "মান তিন দশমিক এক চার, আপনি প্রথম হয়েছেন।",
            MultilingualTextNormalizer.normalize("মান ৩.১৪, আপনি ১ম হয়েছেন।")
        )
        assertEquals(
            "অর্ডার নম্বর পাঁচ শত টাকা।",
            MultilingualTextNormalizer.normalize("অর্ডার নং ৳500।")
        )
        assertEquals(
            "এখন দশটা।",
            MultilingualTextNormalizer.normalize("এখন ১০:০০।")
        )
    }

    // ----- Arabic Expansions -----

    @Test
    fun arabicNumbersTimesDatesCurrenciesPercentagesAndAbbreviationsExpand() {
        assertEquals(
            "ألف ومئتان وخمسون",
            MultilingualTextNormalizer.numberToWords(1250, ScriptContext.ARABIC)
        )
        assertEquals(
            "دكتور أحمد، موعدنا عشرة وثلاثون صباحاً.",
            MultilingualTextNormalizer.normalize("د. أحمد، موعدنا ١٠:٣٠ ص.")
        )
        assertEquals(
            "خصم خمسة وعشرون بالمئة والسعر مئة ريال.",
            MultilingualTextNormalizer.normalize("خصم ٢٥٪ والسعر ١٠٠ ﷼.")
        )
        assertEquals(
            "المبلغ اثنا عشر ريال وخمسون هللة.",
            MultilingualTextNormalizer.normalize("المبلغ ﷼١٢٫٥٠.")
        )
        assertEquals(
            "النسبة ثلاثة فاصلة واحد أربعة في تاريخ خمسة وعشرون ديسمبر ألفان وستة وعشرون.",
            MultilingualTextNormalizer.normalize("النسبة ٣٫١٤ في تاريخ ٢٥/١٢/٢٠٢٦.")
        )
        assertEquals(
            "قال رسول الله صلى الله عليه وسلم.",
            MultilingualTextNormalizer.normalize("قال رسول الله ﷺ.")
        )
    }

    // ----- Mixed 3-Language Unified Prompt -----

    @Test
    fun mixedThreeLanguageNotificationStaysUnifiedInSingleString() {
        val input =
            "Dr. Rahman sent ৳500 at 10:30 AM. " +
                "আপনার নতুন ব্যালেন্স ৳১,২৫০.৫০ সময় ১০:৩০। " +
                "السَّلَامُ عَلَيْكُمْ، خصم ٢٥٪ على ١٠٠ ﷼."

        val out = MultilingualTextNormalizer.normalize(input)

        // All three scripts must remain in ONE unified string in original reading order
        val enPos = out.indexOf("Doctor Rahman sent five hundred taka at ten thirty A M")
        val bnPos = out.indexOf("আপনার নতুন ব্যালেন্স এক হাজার দুই শত পঞ্চাশ টাকা পঞ্চাশ পয়সা সময় দশটা ত্রিশ।")
        val arPos = out.indexOf("السَّلَامُ عَلَيْكُمْ، خصم خمسة وعشرون بالمئة على مئة ريال.")

        assertTrue("English segment missing or wrong in: $out", enPos >= 0)
        assertTrue("Bangla segment missing or wrong in: $out", bnPos > enPos)
        assertTrue("Arabic segment missing or wrong in: $out", arPos > bnPos)

        // No raw currency symbols, percent signs, digits, or BiDi isolate chars left behind
        assertFalse("Raw ৳ left in: $out", out.contains('৳'))
        assertFalse("Raw ﷼ left in: $out", out.contains('﷼'))
        assertFalse("Raw ٪ left in: $out", out.contains('٪'))
        assertFalse("Raw ASCII digits left in: $out", out.any { it in '0'..'9' })
        assertFalse("Raw Bangla digits left in: $out", out.any { it in '\u09E6'..'\u09EF' })
        assertFalse("Raw Arabic digits left in: $out", out.any { it in '\u0660'..'\u0669' })
        assertFalse("BiDi isolate leaked into: $out", out.contains('\u2067') || out.contains('\u2069'))
    }

    // ----- Edge Cases -----

    @Test
    fun blankInputReturnsEmptyString() {
        assertEquals("", MultilingualTextNormalizer.normalize(""))
        assertEquals("", MultilingualTextNormalizer.normalize("   \n\t  "))
    }

    @Test
    fun longNumericCodeIsSpokenDigitByDigit() {
        val out = MultilingualTextNormalizer.normalize("Code 1234567890123")
        assertEquals(
            "Code one two three four five six seven eight nine zero one two three",
            out
        )
    }

    @Test
    fun invalidTimesAndDatesDoNotCrash() {
        val out = MultilingualTextNormalizer.normalize("Score 25:99 and ratio 99/99/2026")
        assertTrue(out.isNotBlank())
    }
}
