package com.devsstream.pos.domain.store

import com.devsstream.pos.domain.model.CheckoutRecord
import com.devsstream.pos.domain.model.CheckoutStatus
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.PaymentRecord
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.engine.PricedLine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class InMemoryPosStore : PosStore {
    private val mutex = Mutex()
    private val version = MutableStateFlow(0L)

    private class State(
        val checkouts: LinkedHashMap<Long, CheckoutRecord> = LinkedHashMap(),
        val tenders: LinkedHashMap<Long, TenderRecord> = LinkedHashMap(),
        val orders: LinkedHashMap<Long, OrderRecord> = LinkedHashMap(),
        val lines: LinkedHashMap<Long, List<PricedLine>> = LinkedHashMap(),
        val payments: LinkedHashMap<Long, List<PaymentRecord>> = LinkedHashMap(),
        var nextId: Long = 1,
    ) {
        fun copy() = State(
            LinkedHashMap(checkouts), LinkedHashMap(tenders), LinkedHashMap(orders),
            LinkedHashMap(lines), LinkedHashMap(payments), nextId,
        )
    }

    private var state = State()

    override suspend fun <T> transaction(block: suspend Tx.() -> T): T = mutex.withLock {
        val before = state.copy()
        try {
            val result = TxImpl(state).block()
            version.value = version.value + 1
            result
        } catch (t: Throwable) {
            state = before
            throw t
        }
    }

    private inner class TxImpl(private val s: State) : Tx {
        override suspend fun openCheckout() = s.checkouts.values.firstOrNull { it.status == CheckoutStatus.OPEN }
        override suspend fun checkout(id: Long) = s.checkouts[id]

        override suspend fun insertCheckout(c: CheckoutRecord): CheckoutRecord {
            check(s.checkouts.values.none { it.clientOrderId == c.clientOrderId }) { "UNIQUE constraint failed: checkouts.clientOrderId" }
            val saved = c.copy(id = s.nextId++)
            s.checkouts[saved.id] = saved
            return saved
        }

        override suspend fun updateCheckout(c: CheckoutRecord) {
            check(s.checkouts.containsKey(c.id)) { "no checkout ${c.id}" }
            s.checkouts[c.id] = c
        }

        override suspend fun tenders(checkoutId: Long) =
            s.tenders.values.filter { it.checkoutId == checkoutId }.sortedBy { it.seq }

        override suspend fun tender(id: Long) = s.tenders[id]
        override suspend fun tenderByRef(cardRef: String) = s.tenders.values.firstOrNull { it.cardRef == cardRef }

        override suspend fun insertTender(t: TenderRecord): TenderRecord {
            check(t.cardRef == null || s.tenders.values.none { it.cardRef == t.cardRef }) { "UNIQUE constraint failed: tenders.cardRef" }
            val saved = t.copy(id = s.nextId++)
            s.tenders[saved.id] = saved
            return saved
        }

        override suspend fun updateTender(t: TenderRecord) {
            check(s.tenders.containsKey(t.id)) { "no tender ${t.id}" }
            s.tenders[t.id] = t
        }

        override suspend fun maxReceiptSeq(businessDate: String) =
            s.orders.values.filter { it.businessDate == businessDate }.maxOfOrNull { it.receiptSeq } ?: 0

        override suspend fun insertOrder(d: OrderDetails): OrderRecord {
            val o = d.order
            check(s.orders.values.none { it.clientOrderId == o.clientOrderId }) { "UNIQUE constraint failed: orders.clientOrderId" }
            check(s.orders.values.none { it.businessDate == o.businessDate && it.receiptSeq == o.receiptSeq }) {
                "UNIQUE constraint failed: orders.businessDate, orders.receiptSeq"
            }
            val saved = o.copy(id = s.nextId++)
            s.orders[saved.id] = saved
            s.lines[saved.id] = d.lines
            s.payments[saved.id] = d.payments.map { it.copy(orderId = saved.id) }
            return saved
        }

        override suspend fun order(id: Long) = s.orders[id]
        override suspend fun orderByClientId(clientOrderId: String) = s.orders.values.firstOrNull { it.clientOrderId == clientOrderId }

        override suspend fun updateOrder(o: OrderRecord) {
            check(s.orders.containsKey(o.id)) { "no order ${o.id}" }
            s.orders[o.id] = o
        }

        override suspend fun oldestOrder(status: OrderStatus) = s.orders.values.filter { it.status == status }.minByOrNull { it.id }
        override suspend fun orders(status: OrderStatus) = s.orders.values.filter { it.status == status }.sortedBy { it.id }
    }

    private suspend fun <T> read(block: (State) -> T): T = mutex.withLock { block(state) }

    override fun observeOpenCheckout(): Flow<CheckoutView?> = version.map {
        read { s ->
            s.checkouts.values.firstOrNull { it.status == CheckoutStatus.OPEN }?.let { c ->
                CheckoutView(c, s.tenders.values.filter { it.checkoutId == c.id }.sortedBy { it.seq })
            }
        }
    }.distinctUntilChanged()

    override fun observeOrders(): Flow<List<OrderRecord>> = version.map {
        read { s -> s.orders.values.sortedByDescending { it.id } }
    }.distinctUntilChanged()

    override fun observeDay(businessDate: String): Flow<List<OrderDetails>> = version.map {
        read { s ->
            s.orders.values.filter { it.businessDate == businessDate }.sortedBy { it.id }
                .map { OrderDetails(it, s.lines[it.id].orEmpty(), s.payments[it.id].orEmpty()) }
        }
    }.distinctUntilChanged()

    override fun observeBusinessDates(): Flow<List<String>> = version.map {
        read { s -> s.orders.values.map { it.businessDate }.distinct().sortedDescending() }
    }.distinctUntilChanged()

    override suspend fun orderDetails(orderId: Long): OrderDetails? = read { s ->
        s.orders[orderId]?.let { OrderDetails(it, s.lines[it.id].orEmpty(), s.payments[it.id].orEmpty()) }
    }

    suspend fun allOrders(): List<OrderRecord> = read { s -> s.orders.values.sortedBy { it.id } }
    suspend fun allTenders(): List<TenderRecord> = read { s -> s.tenders.values.sortedBy { it.id } }
    suspend fun allCheckouts(): List<CheckoutRecord> = read { s -> s.checkouts.values.sortedBy { it.id } }
    suspend fun payments(orderId: Long): List<PaymentRecord> = read { s -> s.payments[orderId].orEmpty() }
}
