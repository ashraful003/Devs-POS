package com.devsstream.pos.domain

import com.devsstream.pos.domain.catalog.CatalogRepository
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.order.BreakdownText
import com.devsstream.pos.domain.order.OrderPayload
import com.devsstream.pos.domain.server.ApiHttpException
import com.devsstream.pos.domain.server.FailureMode
import com.devsstream.pos.domain.server.FakeServer
import com.devsstream.pos.domain.server.ResourceCatalogSource
import com.devsstream.pos.domain.store.CatalogCache
import com.devsstream.pos.domain.sync.SyncEngine
import com.devsstream.pos.domain.sync.SyncOutcome
import com.devsstream.pos.domain.time.InMemoryKeyValueStore
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.Selection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

class SyncTest {
    private class Killed : Error("process killed")

    @Test
    fun `TC-14 three sales with no network are saved at once as PENDING then sent in creation order - server has exactly 3`() = runBlocking {
        val h = Harness()
        h.server.failureMode = FailureMode.ALWAYS_IO
        val sold = (1..3).map { h.cashSale(priceBdt = 100L * it) }

        assertEquals(List(3) { OrderStatus.PENDING }, h.store.allOrders().map { it.status })
        assertEquals(0, h.server.serverOrderCount())

        assertEquals(SyncOutcome.RETRY_LATER, h.sync.runPending())
        assertEquals(listOf(1, 0, 0), h.store.allOrders().map { it.syncAttempts })
        assertEquals(0, h.server.serverOrderCount())

        h.server.failureMode = FailureMode.NONE
        assertEquals(SyncOutcome.IDLE, h.sync.runPending())

        val onServer = h.server.serverOrders()
        assertEquals(3, onServer.size)
        assertEquals("creation order", sold.map { it.clientOrderId }, onServer.map { it.clientOrderId })
        assertEquals(listOf("SRV-000001", "SRV-000002", "SRV-000003"), onServer.map { it.serverOrderNo })
        val local = h.store.allOrders()
        assertEquals(List(3) { OrderStatus.SYNCED }, local.map { it.status })
        assertEquals(onServer.map { it.serverOrderNo }, local.map { it.serverOrderNo })
        assertEquals(List(3) { false }, local.map { it.serverDuplicate })
        h.close()
    }

    @Test
    fun `TC-15 server saved the order but the app was killed before the response - after relaunch duplicate is true and the server still has 1 order`() = runBlocking {
        val h = Harness()
        val sold = h.cashSale(250)

        h.server.afterSave = { throw Killed() }
        try {
            h.sync.runPending()
            fail("the process should have been killed")
        } catch (_: Killed) {
        }
        assertEquals("server has it", 1, h.server.serverOrderCount())
        assertEquals("the app never learned: still SYNCING", OrderStatus.SYNCING, h.store.allOrders().single().status)
        assertEquals(0, h.store.allOrders().single().syncAttempts)

        h.server.afterSave = null
        val relaunched = SyncEngine(h.store, h.server, h.keeper)
        assertEquals("step 1: the interrupted upload goes back to PENDING", 1, relaunched.requeueInterrupted())
        assertEquals(OrderStatus.PENDING, h.store.allOrders().single().status)
        assertEquals("step 2+3: same payload, same clientOrderId is sent again", SyncOutcome.IDLE, relaunched.runPending())

        val o = h.store.allOrders().single()
        assertEquals(OrderStatus.SYNCED, o.status)
        assertEquals("the server recognised it", true, o.serverDuplicate)
        assertEquals("SRV-000001", o.serverOrderNo)
        assertEquals("still exactly one order on the server", 1, h.server.serverOrderCount())
        assertEquals(sold.clientOrderId, h.server.serverOrders().single().clientOrderId)
        h.close()
    }

    @Test
    fun `an HTTP 500 after the server saved counts as a failed attempt and the retry gets duplicate true`() = runBlocking {
        val h = Harness()
        h.cashSale(300)
        h.server.failureMode = FailureMode.ALWAYS_500_AFTER_SAVE
        assertEquals(SyncOutcome.RETRY_LATER, h.sync.runPending())
        assertEquals(1, h.server.serverOrderCount())
        assertEquals(1, h.store.allOrders().single().syncAttempts)
        assertTrue(h.store.allOrders().single().lastError!!.contains("500"))

        h.server.failureMode = FailureMode.NONE
        assertEquals(SyncOutcome.IDLE, h.sync.runPending())
        assertEquals(true, h.store.allOrders().single().serverDuplicate)
        assertEquals(1, h.server.serverOrderCount())
        h.close()
    }

    @Test
    fun `TC-16 upload fails 5 times - order is FAILED and visible - Retry works - no local data lost`() = runBlocking {
        val h = Harness()
        val sold = h.cashSale(400)
        h.server.failureMode = FailureMode.ALWAYS_IO

        repeat(4) { i ->
            assertEquals(SyncOutcome.RETRY_LATER, h.sync.runPending())
            assertEquals(i + 1, h.store.allOrders().single().syncAttempts)
            assertEquals(OrderStatus.PENDING, h.store.allOrders().single().status)
        }
        assertEquals("5th failure ends the run: nothing else to send", SyncOutcome.IDLE, h.sync.runPending())

        val failed = h.store.allOrders().single()
        assertEquals(OrderStatus.FAILED, failed.status)
        assertEquals(5, failed.syncAttempts)
        assertNotNull(failed.lastError)

        val details = h.store.orderDetails(sold.id)!!
        assertTrue(details.lines.isNotEmpty())
        assertEquals(1, details.payments.size)
        assertEquals(sold.payable, details.order.payable)

        assertEquals(SyncOutcome.IDLE, h.sync.runPending())
        assertEquals(5, h.store.allOrders().single().syncAttempts)

        h.server.failureMode = FailureMode.NONE
        h.sync.retry(sold.id)
        val re = h.store.allOrders().single()
        assertEquals(OrderStatus.PENDING, re.status)
        assertEquals(0, re.syncAttempts)
        assertEquals(SyncOutcome.IDLE, h.sync.runPending())
        assertEquals(OrderStatus.SYNCED, h.store.allOrders().single().status)
        assertEquals(1, h.server.serverOrderCount())
        h.close()
    }

    @Test
    fun `a FAILED order does not block the orders created after it`() = runBlocking {
        val h = Harness()
        val a = h.cashSale(100)
        h.server.failureMode = FailureMode.ALWAYS_IO
        repeat(5) { h.sync.runPending() }
        assertEquals(OrderStatus.FAILED, h.store.allOrders().single().status)

        val b = h.cashSale(200)
        val c = h.cashSale(300)
        h.server.failureMode = FailureMode.NONE
        assertEquals(SyncOutcome.IDLE, h.sync.runPending())
        val byId = h.store.allOrders().associateBy { it.id }
        assertEquals(OrderStatus.FAILED, byId.getValue(a.id).status)
        assertEquals(OrderStatus.SYNCED, byId.getValue(b.id).status)
        assertEquals(OrderStatus.SYNCED, byId.getValue(c.id).status)
        h.close()
    }

    @Test
    fun `an upload stopped by cancellation goes back to PENDING and is not counted as a failure`() = runBlocking {
        val h = Harness()
        h.cashSale(100)
        val gate = CompletableDeferred<Unit>()
        h.server.afterSave = { gate.await() }
        val job = CoroutineScope(Dispatchers.Default).launch { h.sync.runPending() }
        delay(300)
        assertEquals(OrderStatus.SYNCING, h.store.allOrders().single().status)
        job.cancel()
        job.join()
        assertEquals(OrderStatus.PENDING, h.store.allOrders().single().status)
        assertEquals(0, h.store.allOrders().single().syncAttempts)
        h.close()
    }

    @Test
    fun `D5 catalog changes while 3 orders are unsynced - the old prices are sent and printed`() = runBlocking {
        val h = Harness()
        h.server.failureMode = FailureMode.ALWAYS_IO
        val lattes = listOf(CartLine(Selection("latte", "regular"), 1))
        repeat(3) {
            val v = h.service.begin(lattes, h.catalog, null)
            h.service.payCash(v.checkout.id, v.checkout.payable)
        }
        assertEquals(3, h.store.allOrders().size)

        h.server.bumpCatalog()
        h.server.failureMode = FailureMode.NONE
        val repo = CatalogRepository(h.server, memoryCache(), h.keeper)
        val v2 = repo.refresh().getOrThrow()
        assertEquals(2, v2.version)
        assertEquals(24000, v2.product("latte")!!.basePrice)
        assertEquals(List(3) { OrderStatus.PENDING }, h.store.allOrders().map { it.status })

        h.sync.runPending()
        val uploaded = h.server.serverOrders().map { PosJson.decodeFromString(OrderPayload.serializer(), it.payloadJson) }
        assertEquals(3, uploaded.size)
        uploaded.forEach {
            assertEquals(1, it.catalogVersion)
            assertEquals(22000L, it.breakdown.lines.single().unitPrice)
        }
        h.store.allOrders().forEach {
            val receipt = BreakdownText.render(it.breakdown)
            assertTrue(receipt, receipt.contains("220.00") && !receipt.contains("240.00"))
            assertEquals(20800L, it.payable)
        }

        val v = h.service.begin(lattes, v2, null)
        assertEquals(24000L, v.checkout.breakdown.lines.single().unitPrice)
        h.close()
    }

    private suspend fun samplePayload(h: Harness, id: String): OrderPayload {
        val o = h.cashSale(123)
        return PosJson.decodeFromString(OrderPayload.serializer(), o.payloadJson).copy(clientOrderId = id)
    }

    @Test
    fun `the same client order id always returns the same serverOrderNo with duplicate true and never a second order`() = runBlocking {
        val h = Harness()
        val p = samplePayload(h, "client-1")
        val first = h.server.postOrder(p)
        val second = h.server.postOrder(p)
        val third = h.server.postOrder(p)
        assertEquals(false, first.duplicate)
        assertEquals(true, second.duplicate)
        assertEquals(true, third.duplicate)
        assertEquals(first.serverOrderNo, second.serverOrderNo)
        assertEquals(first.serverOrderNo, third.serverOrderNo)
        assertEquals(1, h.server.serverOrderCount())
        h.close()
    }

    @Test
    fun `random mode - about 20 percent IOException and a further 10 percent HTTP 500 after the order was saved`() = runBlocking {
        val h = Harness()
        val server = FakeServer(
            InMemoryServerOrderStore(), InMemoryKeyValueStore(), h.device, ResourceCatalogSource(),
            random = Random(2026), sleep = { },
        )
        server.failureMode = FailureMode.RANDOM
        val base = samplePayload(h, "x")
        var io = 0
        var http500 = 0
        var ok = 0
        val n = 6000
        repeat(n) { i ->
            try {
                server.postOrder(base.copy(clientOrderId = "c$i"))
                ok++
            } catch (e: ApiHttpException) {
                assertEquals(500, e.code)
                http500++
            } catch (e: IOException) {
                io++
            }
        }
        println("random mode over $n calls: IOException=$io (${100.0 * io / n}%), HTTP500=$http500 (${100.0 * http500 / n}%), ok=$ok")
        assertEquals(0.20, io / n.toDouble(), 0.02)
        assertEquals(0.10, http500 / n.toDouble(), 0.02)
        assertEquals(ok + http500, server.serverOrderCount())

        var catalogFailures = 0
        repeat(2000) { try { server.getCatalog() } catch (_: IOException) { catalogFailures++ } }
        assertEquals(0.20, catalogFailures / 2000.0, 0.03)
        h.close()
    }

    @Test
    fun `getCatalog serves Appendix A with a version and the server clock - and the bump hook moves to v2`() = runBlocking {
        val h = Harness()
        val r1 = h.server.getCatalog()
        assertEquals(1, r1.version)
        assertEquals(7, r1.catalog.products.size)
        assertEquals(h.server.serverNow().toEpochMilli(), r1.serverTime)
        assertEquals(22000L, r1.catalog.product("latte")!!.basePrice)

        assertEquals(2, h.server.bumpCatalog())
        val r2 = h.server.getCatalog()
        assertEquals(2, r2.version)
        assertEquals(24000L, r2.catalog.product("latte")!!.basePrice)
        h.close()
    }

    @Test
    fun `receipt numbers are per server day and never repeat`() = runBlocking {
        val h = Harness(serverNow = T.at(2026, 11, 20, 23, 59, 30))
        val a = h.cashSale(100)
        val b = h.cashSale(100)
        h.device.advance(60_000)
        val c = h.cashSale(100)
        val d = h.cashSale(100)
        assertEquals(listOf("T1-20261120-0001", "T1-20261120-0002", "T1-20261121-0001", "T1-20261121-0002"), listOf(a, b, c, d).map { it.receiptNo })
        assertEquals(4, listOf(a, b, c, d).map { it.receiptNo }.toSet().size)
        h.close()
    }

    private fun memoryCache() = object : CatalogCache {
        var saved: Catalog? = null
        override suspend fun load() = saved
        override suspend fun save(catalog: Catalog) {
            saved = catalog
        }
    }
}
