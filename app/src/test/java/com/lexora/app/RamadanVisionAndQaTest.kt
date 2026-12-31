package com.lexora.app

import com.lexora.app.calendar.GeminiRamadanVisionReader
import com.lexora.app.calendar.RamadanCalendarEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RamadanVisionAndQaTest {

    @Test
    fun parseRamadanText_handlesThreeColumnsAndDotTimesAndEveningIftar() {
        val sample = """
            রমজান ২০২৬ (ফেব্রুয়ারি)
            ১   ১৯ ফেব্রুয়ারি   ৫.১২   ৫.১৮   ৬.০৫
            ২   ২০ ফেব্রুয়ারি   ৫.১১   ৫.১৭   ৬.০৬
        """.trimIndent()
        val days = RamadanCalendarEngine.parseRamadanText(sample, LocalDate.of(2026, 2, 1))
        assertEquals(2, days.size)
        assertEquals("2026-02-19", days[0].isoDate)
        assertEquals("05:12", days[0].sehri)
        assertEquals("18:05", days[0].iftar)
        assertEquals("2026-02-20", days[1].isoDate)
        assertEquals("05:11", days[1].sehri)
        assertEquals("18:06", days[1].iftar)
    }

    @Test
    fun parseRamadanJson_parsesMarkdownWrappedJsonAndFixesPmIftar() {
        val raw = """
            ```json
            {
              "days": [
                {"day": 1, "date": "2026-02-19", "sehri": "05:12", "iftar": "06:01"},
                {"day": 2, "date": "2026-02-20", "sehri": "05:11", "iftar": "18:02"}
              ]
            }
            ```
        """.trimIndent()
        val days = GeminiRamadanVisionReader.parseRamadanJson(raw)
        assertEquals(2, days.size)
        assertEquals(1, days[0].ramadanDay)
        assertEquals("05:12", days[0].sehri)
        assertEquals("18:01", days[0].iftar)
        assertTrue(days[1].iftar == "18:02")
    }

    @Test
    fun parseRamadanText_handlesDualMonthRollover() {
        val sample = """
            Ramadan 2026 February
            9   27   05:06   18:01
            10  28   05:05   18:02
            11   1   05:04   18:03
            12   2   05:03   18:04
        """.trimIndent()
        val days = RamadanCalendarEngine.parseRamadanText(sample, LocalDate.of(2026, 2, 1))
        assertEquals(4, days.size)
        assertEquals("2026-02-27", days[0].isoDate)
        assertEquals("2026-02-28", days[1].isoDate)
        assertEquals("2026-03-01", days[2].isoDate)
        assertEquals("2026-03-02", days[3].isoDate)
        assertEquals("18:03", days[2].iftar)
    }

    @Test
    fun parseRamadanText_handlesDecemberToJanuaryRollover() {
        val sample = """
            December 2026
            1  30  05:10  17:20
            2  31  05:10  17:21
            3   1  05:11  17:22
        """.trimIndent()
        val days = RamadanCalendarEngine.parseRamadanText(sample, LocalDate.of(2026, 12, 1))
        assertEquals(3, days.size)
        assertEquals("2026-12-30", days[0].isoDate)
        assertEquals("2026-12-31", days[1].isoDate)
        assertEquals("2027-01-01", days[2].isoDate)
    }
}
