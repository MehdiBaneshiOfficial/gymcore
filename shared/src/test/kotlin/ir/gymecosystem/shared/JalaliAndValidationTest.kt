package ir.gymecosystem.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JalaliDateTest {
    // Known reference pairs (verified against jdatetime/jalaali conventions)
    private val cases = listOf(
        Triple(2026, 12, 12) to Triple(1405, 9, 21),
        Triple(2026, 3, 21) to Triple(1405, 1, 1),
        Triple(2025, 3, 21) to Triple(1404, 1, 1),
        Triple(2024, 3, 20) to Triple(1403, 1, 1),
        Triple(2026, 9, 22) to Triple(1405, 6, 31),
        Triple(2026, 9, 23) to Triple(1405, 7, 1),
        Triple(2026, 12, 21) to Triple(1405, 9, 30),
        Triple(2020, 1, 1) to Triple(1398, 10, 11),
    )

    @Test fun gregorianToJalali() {
        for ((g, j) in cases) {
            val r = JalaliDate.fromGregorian(g.first, g.second, g.third)
            assertEquals(Triple(j.first, j.second, j.third), Triple(r.year, r.month, r.day), "$g")
        }
    }

    @Test fun jalaliToGregorianRoundTrip() {
        for ((g, _) in cases) {
            val j = JalaliDate.fromGregorian(g.first, g.second, g.third)
            val back = j.toGregorian()
            assertEquals(Triple(g.first, g.second, g.third), Triple(back.year, back.month, back.day), "roundtrip $g")
        }
    }

    @Test fun roundTripAcrossManyDays() {
        // verify round-trip over ~11 years spanning several leap points
        var y = 2020; var m = 1; var d = 1
        repeat(4000) {
            val j = JalaliDate.fromGregorian(y, m, d)
            val g = j.toGregorian()
            assertEquals(Triple(y, m, d), Triple(g.year, g.month, g.day), "y=$y m=$m d=$d")
            d++
            val mlen = intArrayOf(31,28,31,30,31,30,31,31,30,31,30,31)[m-1].let {
                if (m == 2 && ((y%4==0&&y%100!=0)||y%400==0)) 29 else it
            }
            if (d > mlen) { d = 1; m++; if (m > 12) { m = 1; y++ } }
        }
    }

    @Test fun leapYears() {
        // known Jalali leap years: 1399, 1403, 1408
        assertTrue(JalaliDate.isLeap(1399))
        assertTrue(JalaliDate.isLeap(1403))
        assertTrue(JalaliDate.isLeap(1408))
        assertFalse(JalaliDate.isLeap(1404))
        assertFalse(JalaliDate.isLeap(1400))
    }

    @Test fun rejectsInvalidDates() {
        assertFailsWith<IllegalArgumentException> { JalaliDate(1405, 13, 1) }
        assertFailsWith<IllegalArgumentException> { JalaliDate(1404, 12, 30) } // 1404 not leap
        JalaliDate(1403, 12, 30) // 1403 leap → Esfand 30 valid
    }
}

class ValidationTest {
    @Test fun phoneNormalization() {
        assertEquals("09123456789", IranPhone.normalizeOrNull("09123456789"))
        assertEquals("09123456789", IranPhone.normalizeOrNull("+989123456789"))
        assertEquals("09123456789", IranPhone.normalizeOrNull("9123456789"))
        assertEquals(null, IranPhone.normalizeOrNull("01234567890"))
        assertEquals(null, IranPhone.normalizeOrNull("12345"))
    }
    @Test fun nationalCode() {
        assertTrue(NationalCode.isValid("0012345679"))   // valid checksum sample
        assertFalse(NationalCode.isValid("0012345643"))   // bad checksum
        assertFalse(NationalCode.isValid("0076354438"))   // bad checksum
        assertFalse(NationalCode.isValid("1111111111"))  // all same digits
        assertFalse(NationalCode.isValid("12345"))       // too short
        assertFalse(NationalCode.isValid("1234567890"))   // bad checksum
    }
}
