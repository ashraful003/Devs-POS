package com.devsstream.pos.domain.order

import com.devsstream.pos.engine.CouponStatus
import com.devsstream.pos.engine.Money
import com.devsstream.pos.engine.PriceBreakdown
import com.devsstream.pos.engine.PricedLine

object BreakdownText {
    fun lineTitle(l: PricedLine): String = buildString {
        append(l.productName)
        l.sizeName?.let { append(" $it") }
        l.options.forEach { o -> append(" +${o.name}"); if (o.quantity > 1) append(" x${o.quantity}") }
    }

    fun render(b: PriceBreakdown): String = buildString {
        for (l in b.lines) {
            appendLine("${lineTitle(l)}  x${l.quantity} @ ${Money.format(l.unitPrice)} = ${Money.format(l.lineTotal)}")
        }
        appendLine("Gross total                 ${Money.format(b.grossTotal)}")
        for (p in b.promos) {
            appendLine("${p.id} ${p.name}  -${Money.format(p.amount)}" + (p.note?.let { "  ($it)" } ?: ""))
        }
        appendLine("Subtotal                    ${Money.format(b.subtotal)}")
        for (c in b.candidates) {
            val mark = if (c.id == b.appliedDiscountId) "APPLIED" else "not used"
            appendLine("  ${c.id} ${c.name}: ${Money.format(c.amount)} [$mark]" + (c.note?.let { " - $it" } ?: ""))
        }
        if (b.couponCode != null) {
            couponNote(b.couponStatus)?.let { appendLine("  coupon ${b.couponCode}: $it") }
        }
        appendLine("Order discount              -${Money.format(b.orderDiscount)}")
        appendLine("Discounted subtotal         ${Money.format(b.discountedSubtotal)}")
        appendLine("${b.vatName} ${percentText(b.vatRateBps)}%".padEnd(LABEL_WIDTH) + Money.format(b.vat))
        appendLine("Total before rounding       ${Money.format(b.totalExact)}")
        append("PAYABLE                     ${Money.formatWhole(b.payable)}")
    }

    private const val LABEL_WIDTH = 28

    private fun couponNote(status: CouponStatus): String? = when (status) {
        CouponStatus.EXPIRED -> "expired"
        CouponStatus.NOT_YET_VALID -> "not valid yet"
        CouponStatus.UNKNOWN_CODE -> "not a known code"
        CouponStatus.NOT_BEST -> "valid, but a better discount was used"
        CouponStatus.APPLIED, CouponStatus.NONE -> null
    }

    private fun percentText(bps: Long): String {
        val whole = bps / 100
        val fraction = bps % 100
        return if (fraction == 0L) "$whole" else "$whole.${fraction.toString().padStart(2, '0').trimEnd('0')}"
    }
}
