package com.devsstream.pos.data.db

import androidx.room.withTransaction
import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.store.CatalogCache
import com.devsstream.pos.domain.store.PosStore
import com.devsstream.pos.domain.store.Tx
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.PosJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class RoomPosStore(private val db: PosDatabase) : PosStore {
    override suspend fun <T> transaction(block: suspend Tx.() -> T): T =
        db.withTransaction { RoomTx(db).block() }

    override fun observeOpenCheckout(): Flow<CheckoutView?> =
        db.checkoutDao().observeOpen().map { it?.toView() }.flowOn(Dispatchers.Default)

    override fun observeOrders(): Flow<List<OrderRecord>> =
        db.orderDao().observeAll().map { list -> list.map { it.toDomain() } }.flowOn(Dispatchers.Default)

    override fun observeDay(businessDate: String): Flow<List<OrderDetails>> =
        db.orderDao().observeDay(businessDate).map { list -> list.map { it.toDetails() } }.flowOn(Dispatchers.Default)

    override fun observeBusinessDates(): Flow<List<String>> = db.orderDao().observeBusinessDates()

    override suspend fun orderDetails(orderId: Long): OrderDetails? = db.orderDao().details(orderId)?.toDetails()
}

private class RoomTx(db: PosDatabase) : Tx {
    private val checkouts = db.checkoutDao()
    private val orders = db.orderDao()

    override suspend fun openCheckout(): CheckoutRecord? = checkouts.open()?.toDomain()
    override suspend fun checkout(id: Long): CheckoutRecord? = checkouts.byId(id)?.toDomain()

    override suspend fun insertCheckout(c: CheckoutRecord): CheckoutRecord =
        c.copy(id = checkouts.insert(c.toEntity().copy(id = 0)))

    override suspend fun updateCheckout(c: CheckoutRecord) = checkouts.update(c.toEntity())

    override suspend fun tenders(checkoutId: Long): List<TenderRecord> = checkouts.tenders(checkoutId).map { it.toDomain() }
    override suspend fun tender(id: Long): TenderRecord? = checkouts.tender(id)?.toDomain()
    override suspend fun tenderByRef(cardRef: String): TenderRecord? = checkouts.tenderByRef(cardRef)?.toDomain()

    override suspend fun insertTender(t: TenderRecord): TenderRecord =
        t.copy(id = checkouts.insertTender(t.toEntity().copy(id = 0)))

    override suspend fun updateTender(t: TenderRecord) = checkouts.updateTender(t.toEntity())

    override suspend fun maxReceiptSeq(businessDate: String): Int = orders.maxReceiptSeq(businessDate)

    override suspend fun insertOrder(d: OrderDetails): OrderRecord {
        val id = orders.insert(d.order.toEntity().copy(id = 0))
        orders.insertLines(d.lines.mapIndexed { i, l -> l.toEntity(id, i) })
        orders.insertPayments(d.payments.map { it.toEntity(id) })
        return d.order.copy(id = id)
    }

    override suspend fun order(id: Long): OrderRecord? = orders.byId(id)?.toDomain()
    override suspend fun orderByClientId(clientOrderId: String): OrderRecord? = orders.byClientId(clientOrderId)?.toDomain()
    override suspend fun updateOrder(o: OrderRecord) = orders.update(o.toEntity())
    override suspend fun oldestOrder(status: OrderStatus): OrderRecord? = orders.oldest(status.name)?.toDomain()
    override suspend fun orders(status: OrderStatus): List<OrderRecord> = orders.withStatus(status.name).map { it.toDomain() }
}

class RoomCatalogCache(private val db: PosDatabase) : CatalogCache {
    override suspend fun load(): Catalog? =
        db.catalogDao().get()?.let { runCatching { PosJson.decodeFromString(Catalog.serializer(), it.json) }.getOrNull() }

    override suspend fun save(catalog: Catalog) {
        db.catalogDao().put(CatalogCacheEntity(1, catalog.version, PosJson.encodeToString(Catalog.serializer(), catalog)))
    }
}
