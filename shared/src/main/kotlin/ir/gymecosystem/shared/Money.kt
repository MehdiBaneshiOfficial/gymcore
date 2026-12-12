package ir.gymecosystem.shared

/**
 * Money is stored as a signed amount of Tomans in a Long — never floating point.
 * All financial records keep [amountToman]; precision loss is not acceptable.
 */
@JvmInline
value class Money(val amountToman: Long) : Comparable<Money> {
    init { require(amountToman >= 0) { "negative money not allowed: $amountToman" } }

    operator fun plus(other: Money) = Money(amountToman + other.amountToman)
    operator fun minus(other: Money): Money {
        require(amountToman >= other.amountToman) { "insufficient funds: $amountToman - ${other.amountToman}" }
        return Money(amountToman - other.amountToman)
    }
    operator fun times(factor: Int) = Money(amountToman * factor)
    override fun compareTo(other: Money) = amountToman.compareTo(other.amountToman)

    /** Half-up rounding to the nearest Toman; Iranian invoices are issued in Tomans. */
    fun percent(percent: Double): Money = Money(Math.round(amountToman * percent / 100.0))

    companion object {
        val ZERO = Money(0)
    }
}
