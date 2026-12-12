package ir.gymecosystem.shared

/** Validation of an Iranian mobile number (09xxxxxxxxx, also accepts +98 9...). */
object IranPhone {
    private val NORMALIZED = Regex("""\+?0?9\d{9}$""")

    fun normalizeOrNull(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.length == 10 && digits.startsWith("9") -> "0$digits"
            digits.length == 11 && digits.startsWith("09") -> digits
            digits.length == 12 && digits.startsWith("989") -> "0" + digits.substring(2)
            else -> null
        }?.takeIf { NORMALIZED.matches(it) }
    }

    fun isValid(raw: String): Boolean = normalizeOrNull(raw) != null
}

/** Iranian national code (کد ملی) with checksum validation. */
object NationalCode {
    fun isValid(raw: String): Boolean {
        val code = raw.filter { it.isDigit() }
        if (code.length != 10 || code.all { it == code[0] }) return false
        val sum = code.take(9).mapIndexed { i, c -> Character.getNumericValue(c) * (10 - i) }.sum()
        val rem = sum % 11
        val check = Character.getNumericValue(code[9])
        return rem < 2 && check == rem || rem >= 2 && check == 11 - rem
    }
}
