package com.devsstream.pos.domain.model

import com.devsstream.pos.engine.PriceBreakdown
import com.devsstream.pos.engine.PricedLine

enum class CheckoutStatus { OPEN, COMPLETED, CANCELLED }

enum class TenderMethod { CASH, CARD }

enum class TenderState {
    RECEIVED,

    CHARGING,

    APPROVED,

    DECLINED,

    UNKNOWN,

    VOIDED,
}

enum class OrderStatus {
    PENDING,

    SYNCING,

    SYNCED,

    FAILED,
}

data class CheckoutRecord(
    val id: Long = 0,
    val clientOrderId: String,
    val status: CheckoutStatus,
    val lockedAtEpochMs: Long,
    val timezone: String,
    val businessDate: String,
    val catalogVersion: Int,
    val couponCode: String?,
    val breakdown: PriceBreakdown,
    val createdAtDeviceMs: Long,
    val orderId: Long? = null,
) {
    val payable: Long get() = breakdown.payable
}

data class TenderRecord(
    val id: Long = 0,
    val checkoutId: Long,
    val seq: Int,
    val method: TenderMethod,
    val state: TenderState,
    val amount: Long,
    val tendered: Long? = null,
    val change: Long? = null,
    val cardRef: String? = null,
    val authCode: String? = null,
    val note: String? = null,
    val createdAtDeviceMs: Long = 0,
    val updatedAtDeviceMs: Long = 0,
)

data class CheckoutView(val checkout: CheckoutRecord, val tenders: List<TenderRecord>) {
    val confirmed: Long
        get() = tenders.filter { it.state == TenderState.RECEIVED || it.state == TenderState.APPROVED }.sumOf { it.amount }

    val remaining: Long get() = (checkout.payable - confirmed).coerceAtLeast(0)
    val isCovered: Boolean get() = confirmed >= checkout.payable

    val inFlightCard: TenderRecord?
        get() = tenders.firstOrNull { it.method == TenderMethod.CARD && (it.state == TenderState.CHARGING || it.state == TenderState.UNKNOWN) }
}

data class OrderRecord(
    val id: Long = 0,
    val clientOrderId: String,
    val receiptNo: String,
    val receiptSeq: Int,
    val businessDate: String,
    val createdAtServerMs: Long,
    val createdAtDeviceMs: Long,
    val catalogVersion: Int,
    val couponCode: String?,
    val breakdown: PriceBreakdown,
    val payloadJson: String,
    val status: OrderStatus,
    val syncAttempts: Int = 0,
    val lastError: String? = null,
    val serverOrderNo: String? = null,
    val serverDuplicate: Boolean? = null,
    val syncedAtServerMs: Long? = null,
    val isSeed: Boolean = false,
) {
    val payable: Long get() = breakdown.payable
}

data class PaymentRecord(
    val id: Long = 0,
    val orderId: Long = 0,
    val seq: Int,
    val method: TenderMethod,
    val amount: Long,
    val tendered: Long? = null,
    val change: Long? = null,
    val cardRef: String? = null,
    val authCode: String? = null,
)

data class OrderDetails(
    val order: OrderRecord,
    val lines: List<PricedLine>,
    val payments: List<PaymentRecord>,
)
