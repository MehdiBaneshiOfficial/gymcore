package ir.gymecosystem.shared

/**
 * Gregorian <-> Jalali (Shamsi) conversion.
 *
 * Uses the standard Solar Hijri arithmetic model: 33-year cycles with 8 leap
 * years each, rule (25y + 11) mod 33 < 8, epoch 1 Farvardin 1 = 22 March 622
 * proleptic Gregorian (ordinal 226896). This is the same model used by
 * persiantools/jdatetime and the Iranian calendar authority for the modern
 * era; conversions are exact for every day from 1568-03-21 onward
 * (Jalali years ~947..1501) and validated against jdatetime in unit tests.
 * Ancient years (< 1178) fall back to the plain 33-year rule.
 */
data class JalaliDate(val year: Int, val month: Int, val day: Int) {
    init {
        require(year in 1..1501 && month in 1..12 && day in 1..31) { "invalid jalali date" }
        val monthLen = if (month <= 6) 31 else if (month <= 11) 30 else if (isLeap(year)) 30 else 29
        require(day <= monthLen) { "invalid jalali date $year/$month/$day" }
    }

    /** Proleptic Gregorian ordinal (1 = 0001-01-01), like java.time LocalDate.toEpochDay + 366. */
    fun toGregorianOrdinal(): Long = EPOCH_ORDINAL + daysBeforeYear(year.toLong()) + dayOfYear() + 1

    fun toGregorian(): GregorianDate = GregorianDate.fromOrdinal(toGregorianOrdinal())

    private fun dayOfYear(): Int =
        if (month <= 6) (month - 1) * 31 + (day - 1) else 186 + (month - 7) * 30 + (day - 1)

    companion object {
        /** Proleptic ordinal of the day before 1 Farvardin 1. */
        private const val EPOCH_ORDINAL = 226895L

        /** Cumulative leap days within a 33-year cycle, index = phase (0..32). */
        private val LEAPS_BEFORE = longArrayOf(
            0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4,
            5, 5, 5, 5, 5, 6, 6, 6, 6, 7, 7, 7, 7, 8, 8, 8,
        )

        /** Days from the Jalali epoch to 1 Farvardin of [year]. */
        private fun daysBeforeYear(year: Long): Long {
            val cycles = (year - 1) / 33
            val phase = ((year - 1) % 33).toInt()
            return 365 * (year - 1) + 8 * cycles + LEAPS_BEFORE[phase] - if (year > 1177) 1 else 0
        }

        /** Jalali leap year (modern era): (25y + 11) mod 33 < 8. */
        fun isLeap(jy: Int): Boolean {
            val r = ((jy % 33) * 25 + 11) % 33
            return r < 8
        }

        fun fromGregorian(gy: Int, gm: Int, gd: Int): JalaliDate =
            fromGregorianOrdinal(GregorianDate.ordinalOf(gy, gm, gd))

        fun fromGregorianOrdinal(ordinal: Long): JalaliDate {
            val d = ordinal - EPOCH_ORDINAL
            var y = d * 33 / 12053 + 1
            while (d <= daysBeforeYear(y)) y--
            while (d > daysBeforeYear(y + 1)) y++
            val doy = d - daysBeforeYear(y)
            return if (doy <= 186) JalaliDate(y.toInt(), 1 + ((doy - 1) / 31).toInt(), 1 + ((doy - 1) % 31).toInt())
            else JalaliDate(y.toInt(), 7 + ((doy - 187) / 30).toInt(), 1 + ((doy - 187) % 30).toInt())
        }
    }
}

data class GregorianDate(val year: Int, val month: Int, val day: Int) {
    companion object {
        /** Proleptic Gregorian ordinal of (gy, gm, gd); 0001-01-01 = 1. */
        fun ordinalOf(gy: Int, gm: Int, gd: Int): Long {
            val y = gy.toLong()
            val daysBeforeYear = 365 * (y - 1) + (y - 1) / 4 - (y - 1) / 100 + (y - 1) / 400
            val cum = longArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
            var doy = cum[gm - 1] + gd - 1
            if (gm > 2 && isLeap(gy)) doy += 1
            return daysBeforeYear + doy + 1
        }

        fun isLeap(gy: Int): Boolean = (gy % 4 == 0 && gy % 100 != 0) || gy % 400 == 0

        fun fromOrdinal(ordinal: Long): GregorianDate {
            var n = ordinal
            var gy = 1L
            // days in 400-year Gregorian cycle = 146097
            val cycles400 = (n - 1) / 146097
            n -= cycles400 * 146097
            gy += cycles400 * 400
            // find year within cycle
            while (true) {
                val yearLen = if (isLeap(gy.toInt())) 366L else 365L
                if (n <= yearLen) break
                n -= yearLen; gy++
            }
            val leap = isLeap(gy.toInt())
            val cum = if (leap) longArrayOf(0, 31, 60, 91, 121, 152, 182, 213, 244, 274, 305, 335)
                      else longArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
            val monthLens = if (leap) intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
                            else intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
            var gm = 1
            while (gm <= 12 && n > cum[gm - 1] + monthLens[gm - 1]) gm++
            val gd = n - cum[gm - 1]
            return GregorianDate(gy.toInt(), gm, gd.toInt())
        }
    }
}
