package com.devsstream.pos.data.db

import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutStatus
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.PaymentRecord
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.PriceBreakdown
import com.devsstream.pos.engine.PricedLine
import com.devsstream.pos.engine.PricedOption
import kotlinx.serialization.builtins.ListSerializer

private val optionsSerializer = ListSerializer(PricedOption.serializer())

fun CheckoutEntity.toDomain() = CheckoutRecord(
    id = id,
    clientOrderId = clientOrderId,
    status = CheckoutStatus.valueOf(status),
    lockedAtEpochMs = lockedAtEpochMs,
    timezone = timezone,
    businessDate = businessDate,
    catalogVersion = catalogVersion,
    couponCode = couponCode,
    breakdown = PosJson.decodeFromString(PriceBreakdown.serializer(), breakdownJson),
    createdAtDeviceMs = createdAtDeviceMs,
    orderId = orderId,
)

fun CheckoutRecord.toEntity() = CheckoutEntity(
    id = id,
    clientOrderId = clientOrderId,
    status = status.name,
    lockedAtEpochMs = lockedAtEpochMs,
    timezone = timezone,
    businessDate = businessDate,
    catalogVersion = catalogVersion,
    couponCode = couponCode,
    payable = payable,
    breakdownJson = PosJson.encodeToString(PriceBreakdown.serializer(), breakdown),
    createdAtDeviceMs = createdAtDeviceMs,
    orderId = orderId,
)

fun TenderEntity.toDomain() = TenderRecord(
    id = id,
    checkoutId = checkoutId,
    seq = seq,
    method = TenderMethod.valueOf(method),
    state = TenderState.valueOf(state),
    amount = amount,
    tendered = tendered,
    change = change,
    cardRef = cardRef,
    authCode = authCode,
    note = note,
    createdAtDeviceMs = createdAtDeviceMs,
    updatedAtDeviceMs = updatedAtDeviceMs,
)

fun TenderRecord.toEntity() = TenderEntity(
    id = id,
    checkoutId = checkoutId,
    seq = seq,
    method = method.name,
    state = state.name,
    amount = amount,
    tendered = tendered,
    change = change,
    cardRef = cardRef,
    authCode = authCode,
    note = note,
    createdAtDeviceMs = createdAtDeviceMs,
    updatedAtDeviceMs = updatedAtDeviceMs,
)

fun CheckoutWithTenders.toView() = CheckoutView(checkout.toDomain(), tenders.sortedBy { it.seq }.map { it.toDomain() })

fun OrderEntity.toDomain() = OrderRecord(
    id = id,
    clientOrderId = clientOrderId,
    receiptNo = receiptNo,
    receiptSeq = receiptSeq,
    businessDate = businessDate,
    createdAtServerMs = createdAtServerMs,
    createdAtDeviceMs = createdAtDeviceMs,
    catalogVersion = catalogVersion,
    couponCode = couponCode,
    breakdown = PosJson.decodeFromString(PriceBreakdown.serializer(), breakdownJson),
    payloadJson = payloadJson,
    status = OrderStatus.valueOf(status),
    syncAttempts = syncAttempts,
    lastError = lastError,
    serverOrderNo = serverOrderNo,
    serverDuplicate = serverDuplicate,
    syncedAtServerMs = syncedAtServerMs,
    isSeed = isSeed,
)

fun OrderRecord.toEntity() = OrderEntity(
    id = id,
    clientOrderId = clientOrderId,
    receiptNo = receiptNo,
    receiptSeq = receiptSeq,
    businessDate = businessDate,
    createdAtServerMs = createdAtServerMs,
    createdAtDeviceMs = createdAtDeviceMs,
    catalogVersion = catalogVersion,
    couponCode = couponCode,
    grossTotal = breakdown.grossTotal,
    subtotal = breakdown.subtotal,
    orderDiscount = breakdown.orderDiscount,
    discountedSubtotal = breakdown.discountedSubtotal,
    vat = breakdown.vat,
    payable = breakdown.payable,
    breakdownJson = PosJson.encodeToString(PriceBreakdown.serializer(), breakdown),
    payloadJson = payloadJson,
    status = status.name,
    syncAttempts = syncAttempts,
    lastError = lastError,
    serverOrderNo = serverOrderNo,
    serverDuplicate = serverDuplicate,
    syncedAtServerMs = syncedAtServerMs,
    isSeed = isSeed,
)

fun OrderLineEntity.toDomain() = PricedLine(
    productId = productId,
    productName = productName,
    category = category,
    sizeId = sizeId,
    sizeName = sizeName,
    options = PosJson.decodeFromString(optionsSerializer, optionsJson),
    quantity = quantity,
    unitPrice = unitPrice,
    lineTotal = lineTotal,
    freeUnits = freeUnits,
    bundleDiscount = bundleDiscount,
    timedDiscount = timedDiscount,
)

fun PricedLine.toEntity(orderId: Long, position: Int) = OrderLineEntity(
    orderId = orderId,
    position = position,
    productId = productId,
    productName = productName,
    category = category,
    sizeId = sizeId,
    sizeName = sizeName,
    quantity = quantity,
    unitPrice = unitPrice,
    lineTotal = lineTotal,
    freeUnits = freeUnits,
    bundleDiscount = bundleDiscount,
    timedDiscount = timedDiscount,
    optionsJson = PosJson.encodeToString(optionsSerializer, options),
)

fun PaymentEntity.toDomain() = PaymentRecord(
    id = id,
    orderId = orderId,
    seq = seq,
    method = TenderMethod.valueOf(method),
    amount = amount,
    tendered = tendered,
    change = change,
    cardRef = cardRef,
    authCode = authCode,
)

fun PaymentRecord.toEntity(orderId: Long) = PaymentEntity(
    orderId = orderId,
    seq = seq,
    method = method.name,
    amount = amount,
    tendered = tendered,
    change = change,
    cardRef = cardRef,
    authCode = authCode,
)

fun OrderWithRelations.toDetails() = OrderDetails(
    order = order.toDomain(),
    lines = lines.sortedBy { it.position }.map { it.toDomain() },
    payments = payments.sortedBy { it.seq }.map { it.toDomain() },
)
