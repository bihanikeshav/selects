package app.selects.mobile.util

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class WordsTest {
    @Test
    fun countsReadAsBefore() {
        assertEquals("0 photos", count(0, "photo"))
        assertEquals("1 photo", count(1, "photo"))
        assertEquals("2 photos", count(2, "photo"))
        assertEquals("%,d photos".format(1204), count(1204, "photo"))
        assertEquals("1 copy", count(1, "copy", "copies"))
        assertEquals("3 copies", count(3, "copy", "copies"))
    }

    @Test
    fun datesInEnglish() {
        val day = LocalDate.of(2025, 3, 4)
        assertEquals("4 Mar 2025", day.format(DayMonthYear))
        assertEquals("4 Mar", day.format(DayMonth))
    }
}
