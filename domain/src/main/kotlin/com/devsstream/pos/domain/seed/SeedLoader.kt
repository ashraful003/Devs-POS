package com.devsstream.pos.domain.seed

import com.devsstream.pos.domain.checkout.PosConfig
import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutStatus
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.order.OrderBuilder
import com.devsstream.pos.domain.store.PosStore
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.Selection
import com.devsstream.pos.engine.priceOrder
import com.devsstream.pos.engine.validateLine
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@Serializable
data class SeedLine(
    val productId: String,
    val sizeId: String? = null,
    val options: Map<String, Int> = emptyMap(),
    val quantity: Int = 1,
)

@Serializable
data class SeedPayment(val method: TenderMethod, val amount: Long? = null)

@Serializable
data class SeedOrder(
    val id: String,
    val time: String,
    val lines: List<SeedLine>,
    val coupon: String? = null,
    val payments: List<SeedPayment>,
)

@Serializable
data class SeedSpec(val businessDate: String, val orders: List<SeedOrder>)

data class SeedResult(val inserted: Int, val alreadyThere: Int, val problems: List<String>)

class SeedLoader(
    private val store: PosStore,
    private val config: PosConfig = PosConfig(),
) {
    fun loadSpec(resource: String = "/seed/appendix_b_orders.json"): SeedSpec {
        val text = SeedLoader::class.java.getResourceAsStream(resource)?.bufferedReader()?.use { it.readText() }
            ?: error("seed resource $resource not found")
        return PosJson.decodeFromString(SeedSpec.serializer(), text)
    }

    suspend fun load(spec: SeedSpec, catalog: Catalog): SeedResult {
        val zone = ZoneId.of(catalog.timezone)
        val date = LocalDate.parse(spec.businessDate)
        var inserted = 0
        var already = 0
        val problems = mutableListOf<String>()

        for (o in spec.orders) {
            val lines = o.lines.map { CartLine(Selection(it.productId, it.sizeId, it.options), it.quantity) }
            val bad = lines.flatMap { validateLine(it, catalog) }
            if (bad.isNotEmpty()) {
                problems += "${o.id}: ${bad.joinToString { it.message }}"
                continue
            }
            val at = date.atTime(LocalTime.parse(o.time)).atZone(zone).toInstant()
            val breakdown = priceOrder(lines, catalog, o.coupon, at)
            val clientOrderId = "seed-${spec.businessDate}-${o.id}"

            val outcome = store.transaction {
                if (orderByClientId(clientOrderId) != null) return@transaction false

                var remaining = breakdown.payable
                val tenders = o.payments.mapIndexed { i, p ->
                    val amount = p.amount ?: remaining
                    remaining -= amount
                    TenderRecord(
                        checkoutId = 0,
                        seq = i + 1,
                        method = p.method,
                        state = if (p.method == TenderMethod.CASH) TenderState.RECEIVED else TenderState.APPROVED,
                        amount = amount,
                        tendered = if (p.method == TenderMethod.CASH) amount else null,
                        change = if (p.method == TenderMethod.CASH) 0L else null,
                        cardRef = if (p.method == TenderMethod.CARD) "seed-${o.id}-card-${i + 1}" else null,
                        authCode = if (p.method == TenderMethod.CARD) "SEED" else null,
                    )
                }
                check(remaining == 0L) { "${o.id}: payments do not add up to ${breakdown.payable} (off by $remaining)" }

                val checkout = CheckoutRecord(
                    clientOrderId = clientOrderId,
                    status = CheckoutStatus.COMPLETED,
                    lockedAtEpochMs = at.toEpochMilli(),
                    timezone = catalog.timezone,
                    businessDate = spec.businessDate,
                    catalogVersion = catalog.version,
                    couponCode = breakdown.couponCode,
                    breakdown = breakdown,
                    createdAtDeviceMs = at.toEpochMilli(),
                )
                val seq = maxReceiptSeq(spec.businessDate) + 1
                insertOrder(
                    OrderBuilder.build(
                        checkout, tenders, seq, config.terminalId,
                        status = OrderStatus.SYNCED, isSeed = true, nowDeviceMs = at.toEpochMilli(),
                    ),
                )
                true
            }
            if (outcome) inserted++ else already++
        }
        return SeedResult(inserted, already, problems)
    }
}
