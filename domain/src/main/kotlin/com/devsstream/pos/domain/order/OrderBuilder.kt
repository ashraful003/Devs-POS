package com.devsstream.pos.domain.order

import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.PaymentRecord
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.PriceBreakdown
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class PaymentPayload(
    val method: TenderMethod,
    val amount: Long,
    val tendered: Long? = null,
    val change: Long? = null,
    val cardRef: String? = null,
    val authCode: String? = null,
)

@Serializable
data class OrderPayload(
    val schemaVersion: Int = 1,
    val clientOrderId: String,
    val receiptNo: String,
    val terminalId: String,
    val businessDate: String,
    val createdAtServerMs: Long,
    val createdAt: String,
    val catalogVersion: Int,
    val couponCode: String?,
    val breakdown: PriceBreakdown,
    val payments: List<PaymentPayload>,
)

object ReceiptNumber {
    fun format(terminalId: String, businessDate: String, seq: Int): String =
        "$terminalId-${businessDate.replace("-", "")}-${seq.toString().padStart(4, '0')}"
}

object OrderBuilder {
    private val iso = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun build(
        checkout: CheckoutRecord,
        tenders: List<TenderRecord>,
        receiptSeq: Int,
        terminalId: String,
        status: OrderStatus = OrderStatus.PENDING,
        isSeed: Boolean = false,
        nowDeviceMs: Long = 0,
    ): OrderDetails {
        val paid = tenders
            .filter { it.state == TenderState.RECEIVED || it.state == TenderState.APPROVED }
            .sortedBy { it.seq }
        val covered = paid.sumOf { it.amount }
        check(covered == checkout.payable) { "order is not fully covered: paid $covered of ${checkout.payable}" }

        val payments = paid.mapIndexed { i, t ->
            PaymentRecord(
                seq = i + 1,
                method = t.method,
                amount = t.amount,
                tendered = t.tendered,
                change = t.change,
                cardRef = t.cardRef,
                authCode = t.authCode,
            )
        }

        val receiptNo = ReceiptNumber.format(terminalId, checkout.businessDate, receiptSeq)
        val createdAt = Instant.ofEpochMilli(checkout.lockedAtEpochMs).atZone(ZoneId.of(checkout.timezone)).format(iso)

        val payload = OrderPayload(
            clientOrderId = checkout.clientOrderId,
            receiptNo = receiptNo,
            terminalId = terminalId,
            businessDate = checkout.businessDate,
            createdAtServerMs = checkout.lockedAtEpochMs,
            createdAt = createdAt,
            catalogVersion = checkout.catalogVersion,
            couponCode = checkout.couponCode,
            breakdown = checkout.breakdown,
            payments = payments.map {
                PaymentPayload(it.method, it.amount, it.tendered, it.change, it.cardRef, it.authCode)
            },
        )

        val order = OrderRecord(
            clientOrderId = checkout.clientOrderId,
            receiptNo = receiptNo,
            receiptSeq = receiptSeq,
            businessDate = checkout.businessDate,
            createdAtServerMs = checkout.lockedAtEpochMs,
            createdAtDeviceMs = if (nowDeviceMs != 0L) nowDeviceMs else checkout.createdAtDeviceMs,
            catalogVersion = checkout.catalogVersion,
            couponCode = checkout.couponCode,
            breakdown = checkout.breakdown,
            payloadJson = PosJson.encodeToString(OrderPayload.serializer(), payload),
            status = status,
            isSeed = isSeed,
        )
        return OrderDetails(order, checkout.breakdown.lines, payments)
    }
}
