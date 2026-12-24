package com.devsstream.pos.domain.store

import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.engine.Catalog
import kotlinx.coroutines.flow.Flow

interface Tx {
    suspend fun openCheckout(): CheckoutRecord?
    suspend fun checkout(id: Long): CheckoutRecord?
    suspend fun insertCheckout(c: CheckoutRecord): CheckoutRecord
    suspend fun updateCheckout(c: CheckoutRecord)
    suspend fun tenders(checkoutId: Long): List<TenderRecord>
    suspend fun tender(id: Long): TenderRecord?
    suspend fun tenderByRef(cardRef: String): TenderRecord?
    suspend fun insertTender(t: TenderRecord): TenderRecord
    suspend fun updateTender(t: TenderRecord)

    suspend fun maxReceiptSeq(businessDate: String): Int
    suspend fun insertOrder(d: OrderDetails): OrderRecord
    suspend fun order(id: Long): OrderRecord?
    suspend fun orderByClientId(clientOrderId: String): OrderRecord?
    suspend fun updateOrder(o: OrderRecord)

    suspend fun oldestOrder(status: OrderStatus): OrderRecord?
    suspend fun orders(status: OrderStatus): List<OrderRecord>
}

interface PosStore {
    suspend fun <T> transaction(block: suspend Tx.() -> T): T

    fun observeOpenCheckout(): Flow<CheckoutView?>

    fun observeOrders(): Flow<List<OrderRecord>>

    fun observeDay(businessDate: String): Flow<List<OrderDetails>>

    fun observeBusinessDates(): Flow<List<String>>

    suspend fun orderDetails(orderId: Long): OrderDetails?
}

interface CatalogCache {
    suspend fun load(): Catalog?
    suspend fun save(catalog: Catalog)
}
