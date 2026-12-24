package com.devsstream.pos.domain.checkout

import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutStatus
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.order.OrderBuilder
import com.devsstream.pos.domain.payment.CardGateway
import com.devsstream.pos.domain.payment.CardResult
import com.devsstream.pos.domain.payment.CardResultSink
import com.devsstream.pos.domain.payment.sourceLabel
import com.devsstream.pos.domain.store.PosStore
import com.devsstream.pos.domain.store.Tx
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.ServerClock
import com.devsstream.pos.domain.time.ServerTimeUnavailableException
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.priceOrder
import com.devsstream.pos.engine.validateLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class PosConfig(
    val terminalId: String = "T1",
    val maxSyncAttempts: Int = 5,
)

fun interface IdGenerator {
    fun newId(): String
}

object UuidGenerator : IdGenerator {
    override fun newId(): String = UUID.randomUUID().toString()
}

class CheckoutException(val code: Code, message: String) : Exception(message) {
    enum class Code {
        EMPTY_CART, INVALID_CART, NOTHING_TO_PAY, ALREADY_OPEN, NOT_FOUND, NOT_OPEN,
        CARD_IN_FLIGHT, INVALID_AMOUNT, INSUFFICIENT_TENDER, WRONG_STATE, CANNOT_CANCEL,
    }
}

data class CashOutcome(val applied: Long, val change: Long, val order: OrderRecord?)

class CheckoutService(
    private val store: PosStore,
    private val clock: ServerClock,
    private val device: DeviceTime,
    private val card: CardGateway,
    private val scope: CoroutineScope,
    private val config: PosConfig = PosConfig(),
    private val ids: IdGenerator = UuidGenerator,
    private val onOrderSaved: (OrderRecord) -> Unit = {},
) {
    fun observeOpen(): Flow<CheckoutView?> = store.observeOpenCheckout()

    suspend fun begin(lines: List<CartLine>, catalog: Catalog, coupon: String?): CheckoutView {
        if (lines.isEmpty()) throw CheckoutException(CheckoutException.Code.EMPTY_CART, "The order is empty")
        val problems = lines.flatMap { line -> validateLine(line, catalog).map { it.message } }
        if (problems.isNotEmpty()) {
            throw CheckoutException(CheckoutException.Code.INVALID_CART, problems.joinToString("; "))
        }
        val serverNow: Instant = clock.now() ?: throw ServerTimeUnavailableException()
        val breakdown = priceOrder(lines, catalog, coupon, serverNow)
        if (breakdown.payable <= 0) {
            throw CheckoutException(CheckoutException.Code.NOTHING_TO_PAY, "Nothing to pay")
        }
        val businessDate = serverNow.atZone(ZoneId.of(catalog.timezone)).toLocalDate().toString()

        return store.transaction {
            if (openCheckout() != null) {
                throw CheckoutException(CheckoutException.Code.ALREADY_OPEN, "Finish or cancel the open checkout first")
            }
            val saved = insertCheckout(
                CheckoutRecord(
                    clientOrderId = ids.newId(),
                    status = CheckoutStatus.OPEN,
                    lockedAtEpochMs = serverNow.toEpochMilli(),
                    timezone = catalog.timezone,
                    businessDate = businessDate,
                    catalogVersion = catalog.version,
                    couponCode = breakdown.couponCode,
                    breakdown = breakdown,
                    createdAtDeviceMs = device.wallClockMs(),
                ),
            )
            CheckoutView(saved, emptyList())
        }
    }

    suspend fun payCash(checkoutId: Long, tendered: Long, partial: Boolean = false): CashOutcome {
        val outcome = store.transaction {
            val view = openView(checkoutId)
            if (view.inFlightCard != null) {
                throw CheckoutException(CheckoutException.Code.CARD_IN_FLIGHT, "Wait for the card result first")
            }
            if (tendered <= 0) throw CheckoutException(CheckoutException.Code.INVALID_AMOUNT, "Enter the cash received")
            val remaining = view.remaining
            if (!partial && tendered < remaining) {
                throw CheckoutException(
                    CheckoutException.Code.INSUFFICIENT_TENDER,
                    "Cash received is less than the amount due",
                )
            }
            val applied = minOf(tendered, remaining)
            val change = tendered - applied
            val now = device.wallClockMs()
            insertTender(
                TenderRecord(
                    checkoutId = checkoutId,
                    seq = view.tenders.size + 1,
                    method = TenderMethod.CASH,
                    state = TenderState.RECEIVED,
                    amount = applied,
                    tendered = tendered,
                    change = change,
                    createdAtDeviceMs = now,
                    updatedAtDeviceMs = now,
                ),
            )
            CashOutcome(applied, change, finalizeIfCovered(checkoutId))
        }
        outcome.order?.let(onOrderSaved)
        return outcome
    }

    suspend fun voidCash(tenderId: Long) {
        store.transaction {
            val t = tender(tenderId) ?: throw notFound()
            openView(t.checkoutId)
            if (t.method != TenderMethod.CASH || t.state != TenderState.RECEIVED) {
                throw CheckoutException(CheckoutException.Code.WRONG_STATE, "Only received cash can be handed back")
            }
            updateTender(t.copy(state = TenderState.VOIDED, note = "cash handed back", updatedAtDeviceMs = device.wallClockMs()))
        }
    }

    suspend fun startCardCharge(checkoutId: Long, amount: Long): TenderRecord {
        val tender = store.transaction {
            val view = openView(checkoutId)
            if (view.inFlightCard != null) {
                throw CheckoutException(CheckoutException.Code.CARD_IN_FLIGHT, "A card payment is already in progress")
            }
            if (amount <= 0 || amount > view.remaining) {
                throw CheckoutException(CheckoutException.Code.INVALID_AMOUNT, "Card amount must be between 0 and the amount due")
            }
            val now = device.wallClockMs()
            insertTender(
                TenderRecord(
                    checkoutId = checkoutId,
                    seq = view.tenders.size + 1,
                    method = TenderMethod.CARD,
                    state = TenderState.CHARGING,
                    amount = amount,
                    cardRef = ids.newId(),
                    createdAtDeviceMs = now,
                    updatedAtDeviceMs = now,
                ),
            )
        }
        scope.launch { runCharge(tender) }
        return tender
    }

    private suspend fun runCharge(t: TenderRecord) {
        val ref = requireNotNull(t.cardRef)
        val sink = CardResultSink { r, result -> scope.launch { applyCardResult(r, result, result.sourceLabel()) } }
        try {
            card.charge(t.amount, ref, sink)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { reconcile(ref, "cancelled while waiting") }
            throw e
        } catch (e: Exception) {
            reconcile(ref, "terminal error: ${e.message}")
        }
    }

    private suspend fun reconcile(ref: String, why: String) {
        applyCardResult(ref, card.queryStatus(ref), "status query ($why)")
    }

    suspend fun applyCardResult(ref: String, result: CardResult, source: String): Boolean {
        val saved: OrderRecord? = store.transaction {
            val t = tenderByRef(ref) ?: return@transaction null
            if (t.method != TenderMethod.CARD) return@transaction null
            val open = t.state == TenderState.CHARGING || t.state == TenderState.UNKNOWN
            val now = device.wallClockMs()
            when (result) {
                is CardResult.Approved -> {
                    if (open) {
                        updateTender(
                            t.copy(
                                state = TenderState.APPROVED,
                                authCode = result.authCode ?: t.authCode,
                                note = "approved via $source",
                                updatedAtDeviceMs = now,
                            ),
                        )
                        finalizeIfCovered(t.checkoutId)
                    } else {
                        if (t.state != TenderState.APPROVED) {
                            updateTender(t.copy(note = "CONFLICT: late APPROVED ($source) while ${t.state}", updatedAtDeviceMs = now))
                        }
                        null
                    }
                }
                is CardResult.Declined -> {
                    if (open) {
                        updateTender(t.copy(state = TenderState.DECLINED, note = result.reason, updatedAtDeviceMs = now))
                    }
                    null
                }
                CardResult.Unknown -> {
                    if (t.state == TenderState.CHARGING) {
                        updateTender(t.copy(state = TenderState.UNKNOWN, note = "no answer ($source)", updatedAtDeviceMs = now))
                    }
                    null
                }
            }
        }
        saved?.let(onOrderSaved)
        return saved != null
    }

    suspend fun checkTerminal(tenderId: Long) {
        val t = store.transaction { tender(tenderId) } ?: throw notFound()
        if (t.method == TenderMethod.CARD && t.state == TenderState.UNKNOWN) {
            reconcile(requireNotNull(t.cardRef), "manual re-check")
        }
    }

    suspend fun cashierConfirmsCharged(tenderId: Long) = resolveUnknown(tenderId, charged = true)

    suspend fun cashierConfirmsNotCharged(tenderId: Long) = resolveUnknown(tenderId, charged = false)

    private suspend fun resolveUnknown(tenderId: Long, charged: Boolean) {
        val saved = store.transaction {
            val t = tender(tenderId) ?: throw notFound()
            openView(t.checkoutId)
            if (t.method != TenderMethod.CARD || t.state != TenderState.UNKNOWN) {
                throw CheckoutException(CheckoutException.Code.WRONG_STATE, "Only an UNKNOWN card payment can be resolved by hand")
            }
            val now = device.wallClockMs()
            if (charged) {
                updateTender(t.copy(state = TenderState.APPROVED, note = "confirmed charged by cashier", updatedAtDeviceMs = now))
                finalizeIfCovered(t.checkoutId)
            } else {
                updateTender(t.copy(state = TenderState.VOIDED, note = "confirmed NOT charged by cashier", updatedAtDeviceMs = now))
                null
            }
        }
        saved?.let(onOrderSaved)
    }

    suspend fun cancel(checkoutId: Long) {
        store.transaction {
            val view = openView(checkoutId)
            val holding = view.tenders.any {
                it.state == TenderState.RECEIVED || it.state == TenderState.APPROVED ||
                    it.state == TenderState.CHARGING || it.state == TenderState.UNKNOWN
            }
            if (holding) {
                throw CheckoutException(
                    CheckoutException.Code.CANNOT_CANCEL,
                    "Money is already held on this order: hand cash back / resolve the card first",
                )
            }
            updateCheckout(view.checkout.copy(status = CheckoutStatus.CANCELLED))
        }
    }

    suspend fun recoverAfterRestart() {
        val pending = store.transaction {
            val c = openCheckout() ?: return@transaction emptyList()
            tenders(c.id).filter {
                it.method == TenderMethod.CARD && (it.state == TenderState.CHARGING || it.state == TenderState.UNKNOWN)
            }
        }
        for (t in pending) reconcile(requireNotNull(t.cardRef), "recovery after restart")
    }

    private suspend fun Tx.openView(checkoutId: Long): CheckoutView {
        val c = checkout(checkoutId) ?: throw notFound()
        if (c.status != CheckoutStatus.OPEN) {
            throw CheckoutException(CheckoutException.Code.NOT_OPEN, "This checkout is already ${c.status.name.lowercase()}")
        }
        return CheckoutView(c, tenders(checkoutId))
    }

    private suspend fun Tx.finalizeIfCovered(checkoutId: Long): OrderRecord? {
        val c = checkout(checkoutId) ?: return null
        if (c.status != CheckoutStatus.OPEN) return null
        val view = CheckoutView(c, tenders(checkoutId))
        if (view.inFlightCard != null || !view.isCovered) return null

        orderByClientId(c.clientOrderId)?.let {
            updateCheckout(c.copy(status = CheckoutStatus.COMPLETED, orderId = it.id))
            return it
        }
        val seq = maxReceiptSeq(c.businessDate) + 1
        val details = OrderBuilder.build(c, view.tenders, seq, config.terminalId, nowDeviceMs = device.wallClockMs())
        val saved = insertOrder(details)
        updateCheckout(c.copy(status = CheckoutStatus.COMPLETED, orderId = saved.id))
        return saved
    }

    private fun notFound() = CheckoutException(CheckoutException.Code.NOT_FOUND, "Checkout or payment not found")
}
