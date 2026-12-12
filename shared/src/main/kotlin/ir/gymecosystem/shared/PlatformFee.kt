package ir.gymecosystem.shared

/**
 * Platform service fee policy (§6 of the master prompt).
 *
 * IMPORTANT BUSINESS RULE: the fee is ADDED ON TOP of the gym's tuition — it is
 * never deducted from the gym's share. The athlete pays tuition + fee.
 */
data class PlatformFeePolicy(
    /** Global default percentage, e.g. 5.0 (%). */
    val defaultPercent: Double = 5.0,
    /** Optional per-gym override; null = use default. */
    val gymOverridePercent: Double? = null,
    /** Set true to disable the fee entirely for a gym (campaign / manual exemption). */
    val disabled: Boolean = false,
    /** Optional floor / cap in Tomans applied after percentage calculation. */
    val minFeeToman: Long? = null,
    val maxFeeToman: Long? = null,
    /** Flat discounts (campaign) subtracted from the fee, never below zero. */
    val campaignDiscountToman: Long = 0,
) {
    init {
        require(defaultPercent in 0.0..100.0) { "percent out of range" }
        gymOverridePercent?.let { require(it in 0.0..100.0) { "percent out of range" } }
        require(campaignDiscountToman >= 0) { "negative discount" }
    }

    /** Effective percentage for a specific gym (override > default). */
    val effectivePercent: Double get() = gymOverridePercent ?: defaultPercent

    /**
     * Breakdown of a single payable amount. The gross tuition set by the gym is
     * preserved; the fee is calculated on top of it.
     */
    fun calculate(grossTuition: Money, kind: FeeKind = FeeKind.RENEWAL): FeeBreakdown {
        if (disabled) {
            return FeeBreakdown(tuition = grossTuition, platformFee = Money.ZERO,
                discount = Money.ZERO, payable = grossTuition)
        }
        val percent = effectivePercent   // per-kind rates can be introduced here later
        var fee = grossTuition.percent(percent)
        minFeeToman?.let { if (fee.amountToman < it) fee = Money(it) }
        maxFeeToman?.let { if (fee.amountToman > it) fee = Money(it) }
        val discount = Money(campaignDiscountToman.coerceAtMost(fee.amountToman))
        val finalFee = fee - discount
        return FeeBreakdown(tuition = grossTuition, platformFee = finalFee,
            discount = discount, payable = grossTuition + finalFee)
    }
}

enum class FeeKind { FIRST_REGISTRATION, RENEWAL, SERVICE, PRODUCT }

/**
 * Immutable financial breakdown: gym tuition and platform fee are two
 * independent financial lines, stored and settled separately.
 */
data class FeeBreakdown(
    val tuition: Money,
    val platformFee: Money,
    val discount: Money,
    val payable: Money,
) {
    init {
        require(payable.amountToman == tuition.amountToman + platformFee.amountToman) {
            "payable must equal tuition + fee (audit invariant)"
        }
    }
}
