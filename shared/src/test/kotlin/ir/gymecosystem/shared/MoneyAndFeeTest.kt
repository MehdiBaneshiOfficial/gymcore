package ir.gymecosystem.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MoneyTest {
    @Test fun basicArithmetic() {
        val a = Money(2_000_000)
        assertEquals(Money(2_100_000), a + Money(100_000))
        assertEquals(Money(1_900_000), a - Money(100_000))
        assertEquals(Money(6_000_000), a * 3)
    }
    @Test fun percentHalfUp() {
        assertEquals(Money(100_000), Money(2_000_000).percent(5.0))
        assertEquals(Money(1), Money(1).percent(50.0))      // 0.5 rounds up
        assertEquals(Money(0), Money(1).percent(49.999))   // 0.49 rounds down
    }
    @Test fun rejectsNegative() {
        assertFailsWith<IllegalArgumentException> { Money(-1) }
        assertFailsWith<IllegalArgumentException> { Money(5) - Money(6) }
    }
}

class PlatformFeeTest {
    private val tuition = Money(2_000_000)

    @Test fun defaultFivePercentAddedOnTop() {
        val b = PlatformFeePolicy().calculate(tuition)
        assertEquals(Money(100_000), b.platformFee)             // 5% on top
        assertEquals(Money(2_100_000), b.payable)              // athlete pays 2,100,000
        assertEquals(tuition, b.tuition)                        // gym keeps full tuition
    }
    @Test fun gymOverride() {
        val b = PlatformFeePolicy(defaultPercent = 5.0, gymOverridePercent = 3.0).calculate(tuition)
        assertEquals(Money(60_000), b.platformFee)
    }
    @Test fun disabledGym() {
        val b = PlatformFeePolicy(disabled = true).calculate(tuition)
        assertEquals(Money.ZERO, b.platformFee)
        assertEquals(tuition, b.payable)
    }
    @Test fun minMaxCaps() {
        assertEquals(Money(50_000), PlatformFeePolicy(defaultPercent = 5.0, minFeeToman = 50_000).calculate(Money(100_000)).platformFee)
        assertEquals(Money(80_000), PlatformFeePolicy(defaultPercent = 5.0, maxFeeToman = 80_000).calculate(Money(4_000_000)).platformFee)
    }
    @Test fun campaignDiscountNeverNegative() {
        val b = PlatformFeePolicy(campaignDiscountToman = 500_000).calculate(Money(100_000))
        assertEquals(Money(0), b.platformFee)      // fee 5,000 fully absorbed by discount
        assertEquals(Money(5_000), b.discount)     // discount clamped to the fee
        assertEquals(Money(100_000), b.payable)
    }
    @Test fun breakdownInvariant() {
        // payable == tuition + fee always (constructor enforces)
        val b = PlatformFeePolicy(defaultPercent = 7.25).calculate(Money(987_654))
        assertEquals(b.tuition + b.platformFee, b.payable)
    }
    @Test fun rejectsBadPolicy() {
        assertFailsWith<IllegalArgumentException> { PlatformFeePolicy(defaultPercent = 150.0) }
        assertFailsWith<IllegalArgumentException> { PlatformFeePolicy(defaultPercent = 5.0, gymOverridePercent = -1.0) }
    }
}
