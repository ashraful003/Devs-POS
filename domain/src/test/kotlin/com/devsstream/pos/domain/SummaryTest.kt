package com.devsstream.pos.domain

import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.seed.SeedLoader
import com.devsstream.pos.domain.store.InMemoryPosStore
import com.devsstream.pos.domain.summary.SalesSummary
import com.devsstream.pos.domain.summary.summarize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SummaryTest {
    private val day = "2026-11-20"

    private suspend fun seeded(store: InMemoryPosStore = InMemoryPosStore()): InMemoryPosStore {
        val loader = SeedLoader(store)
        val r = loader.load(loader.loadSpec(), T.catalogV1)
        assertEquals(6, r.inserted)
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        return store
    }

    @Test
    fun `Q1 payable of each Appendix B order and the day total`() = runBlocking {
        val store = seeded()
        val orders = store.observeDay(day).first()
        val payables = orders.associate { it.order.clientOrderId.substringAfterLast("-") to it.order.payable }
        assertEquals(T.p("347.00"), payables["O1"])
        assertEquals(T.p("876.00"), payables["O2"])
        assertEquals(T.p("988.00"), payables["O3"])
        assertEquals(T.p("1213.00"), payables["O4"])
        assertEquals(T.p("520.00"), payables["O5"])
        assertEquals(T.p("970.00"), payables["O6"])
        assertEquals(T.p("4914.00"), orders.sumOf { it.order.payable })
    }

    @Test
    fun `TC-18 summary for 20 Nov matches Q1 to Q3`() = runBlocking {
        val store = seeded()
        val s = summarize(day, store.observeDay(day).first())
        assertEquals(6, s.orderCount)
        assertEquals(T.p("4914.00"), s.totalPayable)
        assertEquals(T.p("2325.00"), s.cashTotal)
        assertEquals(T.p("2589.00"), s.cardTotal)
        assertEquals(s.totalPayable, s.cashTotal + s.cardTotal)
        assertEquals("Croissant", s.topItem!!.name)
        assertEquals(9, s.topItem!!.units)
        assertEquals(0, s.unsyncedCount)
    }

    @Test
    fun `O3 is a split payment - card 500 and the rest in cash`() = runBlocking {
        val store = seeded()
        val o3 = store.observeDay(day).first().first { it.order.clientOrderId.endsWith("O3") }
        assertEquals(listOf(TenderMethod.CARD, TenderMethod.CASH), o3.payments.map { it.method })
        assertEquals(listOf(T.p("500.00"), T.p("488.00")), o3.payments.map { it.amount })
        assertEquals(T.p("988.00"), o3.payments.sumOf { it.amount })
    }

    @Test
    fun `free bakery units count as sold`() = runBlocking {
        val store = seeded()
        val s = summarize(day, store.observeDay(day).first())
        val o6 = store.observeDay(day).first().first { it.order.clientOrderId.endsWith("O6") }
        assertEquals(2, o6.lines.first { it.productId == "croissant" }.freeUnits)
        assertEquals(6, o6.lines.first { it.productId == "croissant" }.quantity)
        assertEquals(9, s.items.first { it.productId == "croissant" }.units)
        assertEquals(4, s.items.first { it.productId == "brownie" }.units)
    }

    @Test
    fun `loading the seed twice adds nothing`() = runBlocking {
        val store = seeded()
        val again = SeedLoader(store).let { it.load(it.loadSpec(), T.catalogV1) }
        assertEquals(0, again.inserted)
        assertEquals(6, again.alreadyThere)
        assertEquals(6, store.allOrders().size)
    }

    @Test
    fun `seed receipts are T1-20261120-0001 to 0006`() = runBlocking {
        val store = seeded()
        assertEquals((1..6).map { "T1-20261120-%04d".format(it) }, store.allOrders().map { it.receiptNo })
    }

    @Test
    fun `the summary re-emits the moment a sale is saved`() = runBlocking {
        val store = seeded()
        val h = Harness(store = store, serverNow = T.at(2026, 11, 20, 18, 0))
        val seen = CopyOnWriteArrayList<SalesSummary>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            store.observeDay(day).map { summarize(day, it) }.collect { seen += it }
        }
        delay(300)
        assertEquals(6, seen.last().orderCount)

        val sold = h.cashSale(250)
        delay(300)
        val last = seen.last()
        assertEquals(7, last.orderCount)
        assertEquals(T.p("4914.00") + T.p("250.00"), last.totalPayable)
        job.cancel()
        assertEquals("T1-20261120-0007", sold.receiptNo)
        assertEquals(1, last.unsyncedCount)
        h.close()
    }

    @Test
    fun `other days are not mixed in`() = runBlocking {
        val store = seeded()
        val h = Harness(store = store, serverNow = T.at(2026, 11, 21, 10, 0))
        h.cashSale(100)
        assertEquals(6, summarize(day, store.observeDay(day).first()).orderCount)
        assertEquals(1, summarize("2026-11-21", store.observeDay("2026-11-21").first()).orderCount)
        assertEquals(listOf("2026-11-21", "2026-11-20"), store.observeBusinessDates().first())
        h.close()
    }

    @Test
    fun `a day with no sales is all zeros`() = runBlocking {
        val s = summarize("2026-01-01", InMemoryPosStore().observeDay("2026-01-01").first())
        assertEquals(0, s.orderCount)
        assertEquals(0L, s.totalPayable)
        assertEquals(null, s.topItem)
    }

    @Test
    fun `unsynced count covers PENDING SYNCING and FAILED`() = runBlocking {
        val store = InMemoryPosStore()
        val h = Harness(store = store)
        val a = h.cashSale(100)
        val b = h.cashSale(100)
        val c = h.cashSale(100)
        store.transaction {
            updateOrder(order(b.id)!!.copy(status = OrderStatus.FAILED))
            updateOrder(order(c.id)!!.copy(status = OrderStatus.SYNCED))
        }
        assertEquals(2, summarize(day, store.observeDay(day).first()).unsyncedCount)
        assertEquals(a.businessDate, day)
        h.close()
    }
}
