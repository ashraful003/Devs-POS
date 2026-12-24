package com.devsstream.pos.engine

import com.devsstream.pos.engine.Fx.at
import com.devsstream.pos.engine.Fx.p
import com.devsstream.pos.engine.Fx.tc06Lines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PricingTest {
    private val cat = Fx.catalog

    @Test
    fun `TC-05 unit price of X Y Z`() {
        assertEquals(p("410.00"), unitPriceOf(Fx.X, cat))
        assertEquals(p("310.00"), unitPriceOf(Fx.Y, cat))
        assertEquals(p("180.00"), unitPriceOf(Fx.Z, cat))
    }

    @Test
    fun `TC-06 X x2 croissant x2 brownie x2 at 20 Nov 15-30 with DEVS10`() {
        val b = priceOrder(tc06Lines(), cat, "DEVS10", at(2026, 11, 20, 15, 30))
        assertEquals(p("1360.00"), b.grossTotal)
        assertEquals(p("120.00"), b.promoAmount("P1"))
        assertEquals(p("82.00"), b.promoAmount("P2"))
        assertEquals(p("1158.00"), b.subtotal)
        assertEquals(p("80.00"), b.candidateAmount("T1"))
        assertEquals(p("115.80"), b.candidateAmount("C1"))
        assertEquals("C1", b.appliedDiscountId)
        assertEquals(CouponStatus.APPLIED, b.couponStatus)
        assertEquals(p("115.80"), b.orderDiscount)
        assertEquals(p("1042.20"), b.discountedSubtotal)
        assertEquals(p("52.11"), b.vat)
        assertEquals(p("1094.31"), b.totalExact)
        assertEquals(p("1094.00"), b.payable)
        assertEquals(-31L, b.roundingAdjustment)
    }

    @Test
    fun `TC-06 line items are shown in the breakdown`() {
        val b = priceOrder(tc06Lines(), cat, "DEVS10", at(2026, 11, 20, 15, 30))
        assertEquals(3, b.lines.size)
        assertEquals(p("410.00"), b.lines[0].unitPrice)
        assertEquals(p("820.00"), b.lines[0].lineTotal)
        assertEquals(p("300.00"), b.lines[1].lineTotal)
        assertEquals(p("240.00"), b.lines[2].lineTotal)
        assertEquals(p("82.00"), b.lines[0].timedDiscount)
        assertEquals(1, b.lines[2].freeUnits)
        assertEquals(p("120.00"), b.lines[2].bundleDiscount)
        assertEquals(2, b.lines[2].quantity)
    }

    @Test
    fun `TC-07 same order at 17-00-00 has no happy hour and C1 is capped`() {
        val b = priceOrder(tc06Lines(), cat, "DEVS10", at(2026, 11, 20, 17, 0, 0))
        assertEquals(0L, b.promoAmount("P2"))
        assertEquals(p("1240.00"), b.subtotal)
        assertEquals(p("120.00"), b.candidateAmount("C1"))
        assertEquals("C1", b.appliedDiscountId)
        assertEquals(p("1120.00"), b.discountedSubtotal)
        assertEquals(p("56.00"), b.vat)
        assertEquals(p("1176.00"), b.payable)
    }

    @Test
    fun `TC-08 on 1 Dec 2026 15-30 the coupon is expired and T1 applies`() {
        val b = priceOrder(tc06Lines(), cat, "DEVS10", at(2026, 12, 1, 15, 30))
        assertEquals(CouponStatus.EXPIRED, b.couponStatus)
        assertEquals("T1", b.appliedDiscountId)
        assertEquals(p("80.00"), b.orderDiscount)
        assertEquals(p("1158.00"), b.subtotal)
        assertEquals(p("1078.00"), b.discountedSubtotal)
        assertEquals(p("53.90"), b.vat)
        assertEquals(p("1132.00"), b.payable)
    }

    @Test
    fun `Q6 one more brownie - P1 stays 120 because floor(5 div 3) is still 1`() {
        val b = priceOrder(tc06Lines(extraBrownies = 1), cat, "DEVS10", at(2026, 11, 20, 15, 30))
        assertEquals(p("120.00"), b.promoAmount("P1"))
        assertEquals(1, b.lines[2].freeUnits)
        assertEquals(p("1480.00"), b.grossTotal)
        assertEquals(p("1278.00"), b.subtotal)
        assertEquals(p("120.00"), b.orderDiscount)
        assertEquals(p("1158.00"), b.discountedSubtotal)
        assertEquals(p("57.90"), b.vat)
        assertEquals(p("1216.00"), b.payable)
    }

    @Test
    fun `happy hour window is 15-00-00 inclusive to 17-00-00 exclusive`() {
        val lines = listOf(CartLine(Fx.Z, 1))
        fun p2(h: Int, m: Int, s: Int, nano: Int = 0) =
            priceOrder(lines, cat, null, at(2026, 11, 20, h, m, s, nano)).promoAmount("P2")
        assertEquals(0L, p2(14, 59, 59, 999_000_000))
        assertEquals(p("18.00"), p2(15, 0, 0))
        assertEquals(p("18.00"), p2(16, 59, 59, 999_000_000))
        assertEquals(0L, p2(17, 0, 0))
    }

    @Test
    fun `happy hour only touches BEVERAGE lines`() {
        val b = priceOrder(listOf(CartLine(Selection("veg-wrap"), 1)), cat, null, at(2026, 11, 20, 15, 30))
        assertEquals(0L, b.timedTotal)
    }

    @Test
    fun `coupon is valid until 1 Dec 00-00 Dhaka exclusive`() {
        val lines = listOf(CartLine(Selection("veg-wrap"), 1))
        val before = priceOrder(lines, cat, "DEVS10", at(2026, 11, 30, 23, 59, 59))
        assertEquals(CouponStatus.APPLIED, before.couponStatus)
        assertEquals(p("26.00"), before.orderDiscount)
        val at = priceOrder(lines, cat, "DEVS10", at(2026, 12, 1, 0, 0, 0))
        assertEquals(CouponStatus.EXPIRED, at.couponStatus)
        assertEquals(0L, at.orderDiscount)
    }

    @Test
    fun `coupon code is case insensitive and unknown codes are reported`() {
        val lines = listOf(CartLine(Selection("veg-wrap"), 1))
        assertEquals(CouponStatus.APPLIED, priceOrder(lines, cat, " devs10 ", at(2026, 11, 20, 9, 0)).couponStatus)
        assertEquals(CouponStatus.UNKNOWN_CODE, priceOrder(lines, cat, "NOPE", at(2026, 11, 20, 9, 0)).couponStatus)
        assertEquals(CouponStatus.NONE, priceOrder(lines, cat, null, at(2026, 11, 20, 9, 0)).couponStatus)
        assertEquals(CouponStatus.NONE, priceOrder(lines, cat, "  ", at(2026, 11, 20, 9, 0)).couponStatus)
    }

    @Test
    fun `T1 applies at exactly the threshold and not one poisha below - data driven`() {
        val one = listOf(CartLine(Selection("chicken-sandwich"), 1))
        fun withMin(min: Long) = cat.copy(
            promotions = cat.promotions.copy(
                orderDiscounts = cat.promotions.orderDiscounts.map { if (it.id == "T1") it.copy(minSubtotal = min) else it },
            ),
        )
        val at = priceOrder(one, withMin(32000), null, at(2026, 11, 20, 9, 0))
        assertEquals("T1", at.appliedDiscountId)
        val below = priceOrder(one, withMin(32001), null, at(2026, 11, 20, 9, 0))
        assertNull(below.appliedDiscountId)
        assertEquals(0L, below.orderDiscount)
    }

    @Test
    fun `a tie between T1 and C1 goes to T1 and only one discount applies`() {
        val tied = cat.copy(
            promotions = cat.promotions.copy(
                orderDiscounts = cat.promotions.orderDiscounts.map { if (it.id == "T1") it.copy(amountOff = 12000) else it },
            ),
        )
        val b = priceOrder(tc06Lines(), tied, "DEVS10", at(2026, 11, 20, 17, 0, 0))
        assertEquals(p("1240.00"), b.subtotal)
        assertEquals(p("120.00"), b.candidateAmount("T1"))
        assertEquals(p("120.00"), b.candidateAmount("C1"))
        assertEquals("T1", b.appliedDiscountId)
        assertEquals(p("120.00"), b.orderDiscount)
        assertEquals(CouponStatus.NOT_BEST, b.couponStatus)
    }

    @Test
    fun `when the coupon is bigger than T1 it wins and when T1 is bigger the coupon is not used`() {
        val lines = listOf(CartLine(Selection("chicken-sandwich"), 2), CartLine(Selection("veg-wrap"), 2))
        val capped = cat.copy(
            promotions = cat.promotions.copy(
                orderDiscounts = cat.promotions.orderDiscounts.map { if (it.id == "C1") it.copy(cap = 5000) else it },
            ),
        )
        val b = priceOrder(lines, capped, "DEVS10", at(2026, 11, 20, 9, 0))
        assertEquals("T1", b.appliedDiscountId)
        assertEquals(CouponStatus.NOT_BEST, b.couponStatus)
        assertEquals(p("80.00"), b.orderDiscount)
    }

    @Test
    fun `P1 takes the cheapest bakery units across lines`() {
        val b = priceOrder(
            listOf(CartLine(Selection("croissant"), 4), CartLine(Selection("brownie"), 2)),
            cat, null, at(2026, 11, 20, 9, 0),
        )
        assertEquals(p("240.00"), b.promoAmount("P1"))
        assertEquals(2, b.lines[1].freeUnits)
        assertEquals(0, b.lines[0].freeUnits)
    }

    @Test
    fun `P1 spills over to the next cheapest line`() {
        val b = priceOrder(
            listOf(CartLine(Selection("croissant"), 6), CartLine(Selection("brownie"), 1)),
            cat, null, at(2026, 11, 20, 9, 0),
        )
        assertEquals(p("270.00"), b.promoAmount("P1"))
        assertEquals(1, b.lines[0].freeUnits)
        assertEquals(1, b.lines[1].freeUnits)
    }

    @Test
    fun `below 3 bakery units there is no P1`() {
        val b = priceOrder(listOf(CartLine(Selection("croissant"), 2)), cat, null, at(2026, 11, 20, 9, 0))
        assertEquals(0L, b.bundleTotal)
    }

    @Test
    fun `empty order prices to zero`() {
        val b = priceOrder(emptyList(), cat, "DEVS10", at(2026, 11, 20, 9, 0))
        assertEquals(0L, b.payable)
        assertEquals(0L, b.vat)
    }

    @Test
    fun `VAT 47_025 rounds half-up to 47_03 and payable rounds to whole BDT`() {
        assertEquals(p("47.03"), Money.percentOf(p("940.50"), 500))
        assertEquals(p("988.00"), Money.roundToWholeBdt(p("987.53")))
    }

    @Test
    fun `half-up edge cases in integer arithmetic`() {
        assertEquals(1L, Money.percentOf(1, 5000))
        assertEquals(0L, Money.percentOf(1, 4999))
        assertEquals(p("1095.00"), Money.roundToWholeBdt(p("1094.50")))
        assertEquals(p("1094.00"), Money.roundToWholeBdt(p("1094.49")))
        assertEquals(0L, Money.roundToWholeBdt(49))
        assertEquals(100L, Money.roundToWholeBdt(50))
    }

    @Test
    fun `a double cannot hold 1094_31 or 47_025 exactly - why money is Long poisha`() {
        val d = 1094.31
        assertTrue(java.math.BigDecimal(d).compareTo(java.math.BigDecimal("1094.31")) != 0)
        val v = java.math.BigDecimal(47.025)
        println("BigDecimal(47.025 as Double) = $v  -> HALF_UP(2) = ${v.setScale(2, java.math.RoundingMode.HALF_UP)}")
        assertTrue(v.compareTo(java.math.BigDecimal("47.025")) != 0)
    }

    @Test
    fun `the engine follows the catalog - different rules different numbers`() {
        val alt = cat.copy(
            promotions = Promotions(
                bundles = listOf(BundlePromotion("B", "2 for 1", "BAKERY", buy = 2, free = 1)),
                timedDiscounts = listOf(TimedDiscount("H", "Brunch", "FOOD", 2000, "10:00:00", "11:00:00")),
                orderDiscounts = emptyList(),
            ),
            tax = TaxConfig("VAT", "VAT", 750),
        )
        val lines = listOf(CartLine(Selection("brownie"), 2), CartLine(Selection("veg-wrap"), 1))
        val b = priceOrder(lines, alt, null, at(2026, 11, 20, 10, 30))
        assertEquals(p("120.00"), b.promoAmount("B"))
        assertEquals(p("52.00"), b.promoAmount("H"))
        assertEquals(p("328.00"), b.subtotal)
        assertEquals(p("24.60"), b.vat)
        assertEquals(p("353.00"), b.payable)
    }

    @Test
    fun `catalog v2 changes the latte price only`() {
        val sel = Selection("latte", "regular")
        assertEquals(p("220.00"), unitPriceOf(sel, cat))
        assertEquals(p("240.00"), unitPriceOf(sel, Fx.catalogV2))
        assertEquals(2, Fx.catalogV2.version)
    }
}
