package com.devsstream.pos.engine

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

@Serializable
data class PricedOption(val optionId: String, val name: String, val quantity: Int, val unitPrice: Long)

@Serializable
data class PricedLine(
    val productId: String,
    val productName: String,
    val category: String,
    val sizeId: String?,
    val sizeName: String?,
    val options: List<PricedOption>,
    val quantity: Int,
    val unitPrice: Long,
    val lineTotal: Long,
    val freeUnits: Int = 0,
    val bundleDiscount: Long = 0,
    val timedDiscount: Long = 0,
)

enum class PromoStep { BUNDLE, TIMED }

@Serializable
data class PromoApplied(
    val id: String,
    val name: String,
    val step: PromoStep,
    val amount: Long,
    val note: String? = null,
)

@Serializable
data class DiscountCandidate(
    val id: String,
    val name: String,
    val amount: Long,
    val eligible: Boolean,
    val note: String? = null,
)

enum class CouponStatus { NONE, APPLIED, NOT_BEST, EXPIRED, NOT_YET_VALID, UNKNOWN_CODE }

@Serializable
data class PriceBreakdown(
    val catalogVersion: Int,
    val pricedAtEpochMs: Long,
    val lines: List<PricedLine>,
    val grossTotal: Long,
    val promos: List<PromoApplied>,
    val bundleTotal: Long,
    val timedTotal: Long,
    val subtotal: Long,
    val candidates: List<DiscountCandidate>,
    val appliedDiscountId: String?,
    val appliedDiscountName: String?,
    val orderDiscount: Long,
    val couponCode: String?,
    val couponStatus: CouponStatus,
    val discountedSubtotal: Long,
    val vatName: String,
    val vatRateBps: Long,
    val vat: Long,
    val totalExact: Long,
    val payable: Long,
    val roundingAdjustment: Long,
) {
    fun promoAmount(id: String): Long = promos.filter { it.id == id }.sumOf { it.amount }
    fun candidateAmount(id: String): Long = candidates.firstOrNull { it.id == id }?.amount ?: 0L
}

class PricingException(message: String) : IllegalArgumentException(message)

fun unitPriceOf(selection: Selection, catalog: Catalog): Long = priceLine(CartLine(selection, 1), catalog).unitPrice

fun priceOrder(
    lines: List<CartLine>,
    catalog: Catalog,
    coupon: String?,
    serverTime: Instant,
): PriceBreakdown {
    val zone = ZoneId.of(catalog.timezone)

    val base = lines.map { priceLine(it, catalog) }
    val gross = base.sumOf { it.lineTotal }

    val freeUnits = IntArray(base.size)
    val bundlePerLine = LongArray(base.size)
    val timedPerLine = LongArray(base.size)
    val promos = mutableListOf<PromoApplied>()

    for (promo in catalog.promotions.bundles) {
        if (promo.buy <= 0 || promo.free <= 0) continue
        val idx = base.indices.filter { base[it].category == promo.category }
        val units = idx.sumOf { base[it].quantity }
        var remaining = (units / promo.buy) * promo.free
        val freeCount = remaining
        var amount = 0L
        for (i in idx.sortedBy { base[it].unitPrice }) {
            if (remaining == 0) break
            val take = minOf(remaining, base[i].quantity)
            freeUnits[i] += take
            bundlePerLine[i] += take * base[i].unitPrice
            amount += take * base[i].unitPrice
            remaining -= take
        }
        if (amount > 0) {
            promos += PromoApplied(promo.id, promo.name, PromoStep.BUNDLE, amount, "$freeCount of $units ${promo.category} units free")
        }
    }

    val localTime = serverTime.atZone(zone).toLocalTime()
    for (promo in catalog.promotions.timedDiscounts) {
        if (!isInWindow(localTime, promo.startTime, promo.endTime)) continue
        var amount = 0L
        for (i in base.indices) {
            if (base[i].category != promo.category) continue
            val d = Money.percentOf(base[i].lineTotal, promo.percentBps)
            timedPerLine[i] += d
            amount += d
        }
        if (amount > 0) {
            promos += PromoApplied(promo.id, promo.name, PromoStep.TIMED, amount, "${promo.startTime}-${promo.endTime}")
        }
    }

    val bundleTotal = bundlePerLine.sum()
    val timedTotal = timedPerLine.sum()

    val subtotal = gross - bundleTotal - timedTotal

    val code = coupon?.trim()?.takeIf { it.isNotEmpty() }
    val candidates = mutableListOf<DiscountCandidate>()
    val defs = catalog.promotions.orderDiscounts
    var couponDefSeen = false
    var couponInvalid: CouponStatus? = null
    for (d in defs) {
        when (d.kind) {
            OrderDiscountKind.THRESHOLD_FIXED -> {
                val min = d.minSubtotal ?: Long.MAX_VALUE
                val eligible = subtotal >= min
                val amount = if (eligible) minOf(d.amountOff ?: 0L, subtotal) else 0L
                candidates += DiscountCandidate(
                    d.id, d.name, amount, eligible,
                    if (eligible) null else "needs subtotal of at least ${Money.format(min)}",
                )
            }
            OrderDiscountKind.COUPON_PERCENT -> {
                if (code == null || d.code == null || !d.code.equals(code, ignoreCase = true)) continue
                couponDefSeen = true
                val from = d.validFrom?.let { parseInstant(it, zone) }
                val until = d.validUntil?.let { parseInstant(it, zone) }
                when {
                    from != null && serverTime < from -> {
                        couponInvalid = CouponStatus.NOT_YET_VALID
                        candidates += DiscountCandidate(d.id, d.name, 0, false, "coupon not valid yet")
                    }
                    until != null && !(serverTime < until) -> {
                        couponInvalid = CouponStatus.EXPIRED
                        candidates += DiscountCandidate(d.id, d.name, 0, false, "coupon expired")
                    }
                    else -> {
                        val raw = Money.percentOf(subtotal, d.percentBps ?: 0L)
                        val amount = d.cap?.let { minOf(raw, it) } ?: raw
                        candidates += DiscountCandidate(
                            d.id, d.name, amount, true,
                            if (d.cap != null && raw > d.cap) "capped at ${Money.format(d.cap)}" else null,
                        )
                    }
                }
            }
        }
    }

    val rank = defs.withIndex().associate { (i, d) -> d.id to (d.tieBreakRank to i) }
    val winner = candidates
        .filter { it.eligible && it.amount > 0 }
        .sortedWith(
            compareByDescending<DiscountCandidate> { it.amount }
                .thenBy { rank[it.id]?.first ?: Int.MAX_VALUE }
                .thenBy { rank[it.id]?.second ?: Int.MAX_VALUE },
        )
        .firstOrNull()

    val orderDiscount = winner?.amount ?: 0L
    val couponStatus = when {
        code == null -> CouponStatus.NONE
        !couponDefSeen -> CouponStatus.UNKNOWN_CODE
        couponInvalid != null -> couponInvalid
        winner != null && defs.firstOrNull { it.id == winner.id }?.kind == OrderDiscountKind.COUPON_PERCENT -> CouponStatus.APPLIED
        else -> CouponStatus.NOT_BEST
    }

    val discounted = subtotal - orderDiscount

    val vat = Money.percentOf(discounted, catalog.tax.rateBps)
    val totalExact = discounted + vat
    val payable = Money.roundToWholeBdt(totalExact)

    val pricedLines = base.mapIndexed { i, l ->
        l.copy(freeUnits = freeUnits[i], bundleDiscount = bundlePerLine[i], timedDiscount = timedPerLine[i])
    }

    return PriceBreakdown(
        catalogVersion = catalog.version,
        pricedAtEpochMs = serverTime.toEpochMilli(),
        lines = pricedLines,
        grossTotal = gross,
        promos = promos,
        bundleTotal = bundleTotal,
        timedTotal = timedTotal,
        subtotal = subtotal,
        candidates = candidates,
        appliedDiscountId = winner?.id,
        appliedDiscountName = winner?.name,
        orderDiscount = orderDiscount,
        couponCode = code,
        couponStatus = couponStatus,
        discountedSubtotal = discounted,
        vatName = catalog.tax.name,
        vatRateBps = catalog.tax.rateBps,
        vat = vat,
        totalExact = totalExact,
        payable = payable,
        roundingAdjustment = payable - totalExact,
    )
}

private fun priceLine(line: CartLine, catalog: Catalog): PricedLine {
    val sel = line.selection
    val product = catalog.product(sel.productId) ?: throw PricingException("Unknown product '${sel.productId}'")
    if (line.quantity < 1) throw PricingException("Quantity must be >= 1 for '${product.name}'")

    val size = when {
        product.sizes.isEmpty() -> null
        else -> product.sizes.firstOrNull { it.id == sel.sizeId }
            ?: throw PricingException("Missing or unknown size '${sel.sizeId}' for '${product.name}'")
    }

    val order = catalog.modifierGroups.flatMap { g -> g.options.map { it.id } }
    val options = sel.options
        .filterValues { it > 0 }
        .entries
        .sortedBy { order.indexOf(it.key).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        .map { (id, qty) ->
            val o = catalog.option(id) ?: throw PricingException("Unknown option '$id'")
            PricedOption(o.id, o.name, qty, o.price)
        }

    val unit = product.basePrice + (size?.price ?: 0L) + options.sumOf { it.unitPrice * it.quantity }
    return PricedLine(
        productId = product.id,
        productName = product.name,
        category = product.category,
        sizeId = size?.id,
        sizeName = size?.name,
        options = options,
        quantity = line.quantity,
        unitPrice = unit,
        lineTotal = unit * line.quantity,
    )
}

private fun isInWindow(t: LocalTime, start: String, end: String): Boolean {
    val s = LocalTime.parse(start)
    val e = LocalTime.parse(end)
    return if (s <= e) (t >= s && t < e) else (t >= s || t < e)
}

private fun parseInstant(text: String, zone: ZoneId): Instant {
    try {
        return OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
    }
    try {
        return LocalDateTime.parse(text).atZone(zone).toInstant()
    } catch (_: DateTimeParseException) {
    }
    return LocalDate.parse(text).atStartOfDay(zone).toInstant()
}
