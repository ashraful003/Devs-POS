package com.devsstream.pos.domain

import com.devsstream.pos.domain.checkout.CheckoutException
import com.devsstream.pos.domain.model.CheckoutStatus
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.payment.CardGateway
import com.devsstream.pos.domain.payment.CardResult
import com.devsstream.pos.domain.payment.CardResultSink
import com.devsstream.pos.domain.payment.LegacyCardGateway
import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CheckoutFlowTest {
    @Test
    fun `cash must cover the amount and the change is shown`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        try {
            h.service.payCash(v.checkout.id, T.p("1000.00"))
            fail("cash below the amount due must be refused")
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.INSUFFICIENT_TENDER, e.code)
        }
        assertTrue(h.store.allOrders().isEmpty())

        val r = h.service.payCash(v.checkout.id, T.p("1100.00"))
        assertEquals(T.p("1094.00"), r.applied)
        assertEquals(T.p("6.00"), r.change)
        val order = r.order!!
        assertEquals(OrderStatus.PENDING, order.status)
        h.close()
    }

    @Test
    fun `TC-10 payable 1094 - card 600 approved then cash tendered 500 gives change 6 and ONE order with two payments`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        assertEquals(T.p("1094.00"), v.checkout.payable)

        val card = h.service.startCardCharge(v.checkout.id, T.p("600.00"))
        assertEquals(TenderState.CHARGING, card.state)
        h.awaitTender(card.id, TenderState.APPROVED)
        assertTrue("not complete yet: 494 still due", h.store.allOrders().isEmpty())

        val cash = h.service.payCash(v.checkout.id, T.p("500.00"))
        assertEquals(T.p("494.00"), cash.applied)
        assertEquals(T.p("6.00"), cash.change)

        val orders = h.store.allOrders()
        assertEquals(1, orders.size)
        val pays = h.store.payments(orders.single().id)
        assertEquals(listOf(TenderMethod.CARD, TenderMethod.CASH), pays.map { it.method })
        assertEquals(listOf(T.p("600.00"), T.p("494.00")), pays.map { it.amount })
        assertEquals(T.p("500.00"), pays[1].tendered)
        assertEquals(T.p("6.00"), pays[1].change)
        assertEquals(T.p("1094.00"), pays.sumOf { it.amount })
        h.close()
    }

    @Test
    fun `TC-11 card amount 1013 is declined - order not paid - another tender can be used`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val card = h.service.startCardCharge(v.checkout.id, T.p("1013.00"))
        val declined = h.awaitTender(card.id, TenderState.DECLINED)
        assertEquals("INSUFFICIENT_FUNDS", declined.note)
        assertTrue(h.store.allOrders().isEmpty())
        assertEquals(CheckoutStatus.OPEN, h.store.allCheckouts().single().status)

        val r = h.service.payCash(v.checkout.id, T.p("1094.00"))
        val order = r.order!!
        assertEquals(listOf(TenderMethod.CASH), h.store.payments(order.id).map { it.method })
        h.close()
    }

    @Test
    fun `a declined card can be retried with a NEW card ref`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val first = h.service.startCardCharge(v.checkout.id, T.p("1013.00"))
        h.awaitTender(first.id, TenderState.DECLINED)
        val second = h.service.startCardCharge(v.checkout.id, T.p("1094.00"))
        assertNotEquals(first.cardRef, second.cardRef)
        h.awaitTender(second.id, TenderState.APPROVED)
        assertEquals(1, h.terminal.attempts(first.cardRef!!))
        assertEquals(1, h.terminal.attempts(second.cardRef!!))
        assertEquals(1, h.store.allOrders().size)
        h.close()
    }

    @Test
    fun `TC-12 card amount 1077 gets no callback - after 15 s status is APPROVED - order paid - attempts is 1`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val started = System.nanoTime()
        val card = h.service.startCardCharge(v.checkout.id, T.p("1077.00"))

        delay(5_000)
        assertEquals("no callback and no peeking before the timeout", TenderState.CHARGING, h.tender(card.id).state)

        val approved = h.awaitTender(card.id, TenderState.APPROVED, timeoutMs = 25_000)
        val seconds = (System.nanoTime() - started) / 1_000_000_000.0
        println("TC-12: tender approved after %.1f s".format(seconds))
        assertTrue("must wait the full 15 s, was $seconds", seconds >= 14.9)
        assertNull("approval found via queryStatus carries no auth code", approved.authCode)

        assertEquals("APPROVED", h.terminal.queryStatus(card.cardRef!!))
        assertEquals("exactly one real charge", 1, h.terminal.attempts(card.cardRef))

        val r = h.service.payCash(v.checkout.id, T.p("20.00"))
        assertEquals(T.p("3.00"), r.change)
        assertNotNull(r.order)
        assertEquals("still one charge after the order was saved", 1, h.terminal.attempts(card.cardRef))
        h.close()
    }

    @Test
    fun `no callback and the status query cannot tell - the tender becomes UNKNOWN and is never recharged`() = runBlocking {
        val silent = object : CardGateway {
            var charges = 0
            override suspend fun charge(amountPoisha: Long, ref: String, sink: CardResultSink): CardResult {
                charges++
                kotlinx.coroutines.delay(50)
                return CardResult.Unknown.also { sink.onResult(ref, it) }
            }
            override fun queryStatus(ref: String) = CardResult.Unknown
            override fun attempts(ref: String) = charges
        }
        val h = Harness(gatewayOverride = silent)
        val v = h.begin()
        val t = h.service.startCardCharge(v.checkout.id, T.p("500.00"))
        h.awaitTender(t.id, TenderState.UNKNOWN)
        assertTrue(h.store.allOrders().isEmpty())
        try {
            h.service.payCash(v.checkout.id, T.p("1094.00"))
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.CARD_IN_FLIGHT, e.code)
        }
        assertEquals(1, silent.charges)
        h.close()
    }

    @Test
    fun `TC-13 card amount 1055 calls back TWICE - exactly one payment and one order`() = runBlocking {
        val h = Harness()
        val cat = T.miniCatalog(1055)
        val v = h.service.begin(T.mini(), cat, null)
        assertEquals(T.p("1055.00"), v.checkout.payable)

        val card = h.service.startCardCharge(v.checkout.id, T.p("1055.00"))
        h.awaitTender(card.id, TenderState.APPROVED)
        delay(2_500)

        assertEquals(1, h.store.allOrders().size)
        assertEquals(1, h.savedOrders.size)
        val order = h.store.allOrders().single()
        assertEquals(1, h.store.payments(order.id).size)
        assertEquals(1, h.store.allTenders().count { it.state == TenderState.APPROVED })
        assertEquals(1, h.terminal.attempts(card.cardRef!!))
        h.close()
    }

    @Test
    fun `the same approval delivered 50 times concurrently gives one order and one payment`() = runBlocking {
        val h = Harness(gatewayOverride = DyingGateway())
        val v = h.service.begin(T.mini(), T.miniCatalog(300), null)
        val card = h.service.startCardCharge(v.checkout.id, T.p("300.00"))
        val ref = card.cardRef!!
        val applied = List(50) { async(kotlinx.coroutines.Dispatchers.Default) { h.service.applyCardResult(ref, CardResult.Approved("X"), "test") } }
            .awaitAll()
        assertEquals("exactly one delivery completed the order", 1, applied.count { it })
        assertEquals(1, h.store.allOrders().size)
        assertEquals(1, h.savedOrders.size)
        assertEquals(1, h.store.payments(h.store.allOrders().single().id).size)
        h.close()
    }

    @Test
    fun `C2a callback once - wrapper returns it`() = runBlocking {
        val t = LegacyCardTerminal()
        val seen = AtomicInteger()
        val r = LegacyCardGateway(t, 10_000).charge(T.p("600.00"), "ref-a") { _, _ -> seen.incrementAndGet() }
        assertTrue(r is CardResult.Approved)
        assertEquals(1, seen.get())
        assertEquals(1, t.attempts("ref-a"))
    }

    @Test
    fun `C2b callback twice - wrapper returns the first, the second changes nothing`() = runBlocking {
        val t = LegacyCardTerminal()
        val seen = AtomicInteger()
        val r = LegacyCardGateway(t, 10_000).charge(T.p("1055.00"), "ref-b") { _, _ -> seen.incrementAndGet() }
        assertTrue(r is CardResult.Approved)
        delay(1_800)
        assertEquals("sink saw both, persistence is idempotent", 2, seen.get())
        assertEquals(1, t.attempts("ref-b"))
    }

    @Test
    fun `C2c callback never - after the timeout the wrapper asks queryStatus and does not charge again`() = runBlocking {
        val t = LegacyCardTerminal()
        val r = LegacyCardGateway(t, timeoutMs = 400).charge(T.p("1077.00"), "ref-c") { _, _ -> }
        assertEquals(CardResult.Approved(null, viaQuery = true), r)
        assertEquals(1, t.attempts("ref-c"))
    }

    @Test
    fun `C2c2 a decline is also found by the status query`() = runBlocking {
        val t = LegacyCardTerminal()
        val r = LegacyCardGateway(t, timeoutMs = 300).charge(T.p("1013.00"), "ref-c2") { _, _ -> }
        assertTrue(r is CardResult.Declined)
        assertEquals(1, t.attempts("ref-c2"))
    }

    @Test
    fun `C2d callback after the coroutine was cancelled - the sink still gets it`() = runBlocking {
        val t = LegacyCardTerminal()
        val got = java.util.concurrent.CompletableFuture<CardResult>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            LegacyCardGateway(t, 10_000).charge(T.p("600.00"), "ref-d") { _, r -> got.complete(r) }
        }
        delay(300)
        job.cancel()
        job.join()
        val late = got.get(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue("late approval was not lost: $late", late is CardResult.Approved)
        assertEquals("cancelling did not trigger a second charge", 1, t.attempts("ref-d"))
    }

    @Test
    fun `TC-17 the screen and its scope disappear while waiting - the approval is still recorded and nothing is charged twice`() = runBlocking {
        val appScope = CoroutineScope(Job())
        val h = Harness(scope = appScope)
        val v = h.service.begin(T.mini(), T.miniCatalog(600), null)
        val card = h.service.startCardCharge(v.checkout.id, T.p("600.00"))
        delay(300)
        appScope.cancel()

        val t = h.awaitTender(card.id, TenderState.APPROVED)
        assertTrue(t.note!!.contains("status query"))
        assertEquals(1, h.store.allOrders().size)
        assertEquals(1, h.terminal.attempts(card.cardRef!!))
        delay(2_200)
        assertEquals(1, h.store.allOrders().size)
        assertEquals(1, h.terminal.attempts(card.cardRef))
    }

    @Test
    fun `TC-17 process death while waiting - the order and tender survive and recovery asks the terminal and never charges`() = runBlocking {
        val store = com.devsstream.pos.domain.store.InMemoryPosStore()
        val device = ManualDeviceTime()
        val terminal = LegacyCardTerminal()

        val h1 = Harness(store = store, device = device, terminal = terminal, gatewayOverride = DyingGateway(terminal))
        val v = h1.service.begin(T.mini(), T.miniCatalog(600), null)
        val card = h1.service.startCardCharge(v.checkout.id, T.p("600.00"))
        delay(300)
        assertEquals(TenderState.CHARGING, h1.tender(card.id).state)

        val h2 = Harness(store = store, device = device, terminal = terminal)
        val view = store.observeOpenCheckout().first()
        assertNotNull("the open order survived", view)
        assertEquals(1, view!!.tenders.size)
        h2.service.recoverAfterRestart()
        val t = h2.awaitTender(card.id, TenderState.APPROVED)
        assertEquals(1, h2.store.allOrders().size)
        assertEquals("recovery never charges", 1, terminal.attempts(t.cardRef!!))
        assertEquals(v.checkout.clientOrderId, h2.store.allOrders().single().clientOrderId)
        h1.close()
        h2.close()
    }

    @Test
    fun `TC-17 process death with a terminal that lost its memory - UNKNOWN until the cashier decides - still no second charge`() = runBlocking {
        val store = com.devsstream.pos.domain.store.InMemoryPosStore()
        val device = ManualDeviceTime()
        val oldTerminal = LegacyCardTerminal()

        val h1 = Harness(store = store, device = device, terminal = oldTerminal, gatewayOverride = DyingGateway(oldTerminal))
        val v = h1.service.begin(T.mini(), T.miniCatalog(600), null)
        val card = h1.service.startCardCharge(v.checkout.id, T.p("600.00"))
        delay(300)
        assertEquals(TenderState.CHARGING, h1.tender(card.id).state)

        val newTerminal = LegacyCardTerminal()
        val h2 = Harness(store = store, device = device, terminal = newTerminal)
        h2.service.recoverAfterRestart()
        val t = h2.awaitTender(card.id, TenderState.UNKNOWN)
        assertEquals("recovery did not charge", 0, newTerminal.attempts(t.cardRef!!))
        assertTrue(h2.store.allOrders().isEmpty())

        h2.service.checkTerminal(t.id)
        assertEquals(TenderState.UNKNOWN, h2.tender(t.id).state)
        assertEquals(0, newTerminal.attempts(t.cardRef))

        h2.service.cashierConfirmsCharged(t.id)
        assertEquals(1, h2.store.allOrders().size)
        assertEquals(0, newTerminal.attempts(t.cardRef))
        h1.close()
        h2.close()
    }

    @Test
    fun `D3 the card ref is already in the database as CHARGING at the moment charge is called`() = runBlocking {
        lateinit var probeStore: com.devsstream.pos.domain.store.InMemoryPosStore
        var stateAtChargeCall: TenderState? = null
        var orderIdAtChargeCall: String? = null
        val probe = object : CardGateway {
            override suspend fun charge(amountPoisha: Long, ref: String, sink: CardResultSink): CardResult {
                val t = probeStore.allTenders().first { it.cardRef == ref }
                stateAtChargeCall = t.state
                orderIdAtChargeCall = probeStore.allCheckouts().first { it.id == t.checkoutId }.clientOrderId
                return CardResult.Approved("A").also { sink.onResult(ref, it) }
            }
            override fun queryStatus(ref: String) = CardResult.Unknown
            override fun attempts(ref: String) = 1
        }
        val h = Harness(gatewayOverride = probe)
        probeStore = h.store
        val v = h.service.begin(T.mini(), T.miniCatalog(250), null)
        assertTrue("client order id exists before any card is touched", v.checkout.clientOrderId.isNotBlank())
        val card = h.service.startCardCharge(v.checkout.id, T.p("250.00"))
        h.awaitTender(card.id, TenderState.APPROVED)
        assertEquals(TenderState.CHARGING, stateAtChargeCall)
        assertEquals(v.checkout.clientOrderId, orderIdAtChargeCall)
        assertEquals(v.checkout.clientOrderId, h.store.allOrders().single().clientOrderId)
        h.close()
    }

    @Test
    fun `D4 cash taken first then the card is declined - the cash stays on the order and nothing is lost`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val c = h.service.payCash(v.checkout.id, T.p("81.00"), partial = true)
        assertNull(c.order)
        val card = h.service.startCardCharge(v.checkout.id, T.p("1013.00"))
        h.awaitTender(card.id, TenderState.DECLINED)

        val view = com.devsstream.pos.domain.model.CheckoutView(h.store.allCheckouts().single(), h.store.allTenders())
        assertEquals(T.p("81.00"), view.confirmed)
        assertEquals(T.p("1013.00"), view.remaining)
        assertTrue(h.store.allOrders().isEmpty())

        try {
            h.service.cancel(v.checkout.id)
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.CANNOT_CANCEL, e.code)
        }
        h.service.voidCash(h.store.allTenders().first { it.method == TenderMethod.CASH }.id)
        h.service.cancel(v.checkout.id)
        assertEquals(CheckoutStatus.CANCELLED, h.store.allCheckouts().single().status)
        assertTrue(h.store.allOrders().isEmpty())
        h.close()
    }

    @Test
    fun `an approved card payment can never be cancelled away`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val card = h.service.startCardCharge(v.checkout.id, T.p("600.00"))
        h.awaitTender(card.id, TenderState.APPROVED)
        try {
            h.service.cancel(v.checkout.id)
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.CANNOT_CANCEL, e.code)
        }
        h.close()
    }

    @Test
    fun `only one card payment at a time and the amount may not exceed what is due`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        val first = h.service.startCardCharge(v.checkout.id, T.p("600.00"))
        try {
            h.service.startCardCharge(v.checkout.id, T.p("100.00"))
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.CARD_IN_FLIGHT, e.code)
        }
        h.awaitTender(first.id, TenderState.APPROVED)
        try {
            h.service.startCardCharge(v.checkout.id, T.p("495.00"))
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.INVALID_AMOUNT, e.code)
        }
        h.close()
    }

    @Test
    fun `one open checkout at a time`() = runBlocking {
        val h = Harness()
        h.begin()
        try {
            h.begin()
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.ALREADY_OPEN, e.code)
        }
        h.close()
    }

    @Test
    fun `the price is locked at checkout - later catalog and time changes do not touch it`() = runBlocking {
        val h = Harness()
        val v = h.begin()
        h.device.advance(3 * 3_600_000)
        val r = h.service.payCash(v.checkout.id, T.p("1094.00"))
        val order = r.order!!
        assertEquals(T.p("1094.00"), order.payable)
        assertEquals(1, order.catalogVersion)
        assertFalse(order.payloadJson.isBlank())
        h.close()
    }

    @Test
    fun `a failing transaction leaves nothing behind`() = runBlocking {
        val store = com.devsstream.pos.domain.store.InMemoryPosStore()
        try {
            store.transaction {
                val c = insertCheckout(
                    com.devsstream.pos.domain.model.CheckoutRecord(
                        clientOrderId = "x", status = CheckoutStatus.OPEN, lockedAtEpochMs = 0, timezone = "Asia/Dhaka",
                        businessDate = "2026-11-20", catalogVersion = 1, couponCode = null,
                        breakdown = com.devsstream.pos.engine.priceOrder(T.mini(), T.miniCatalog(10), null, T.at(2026, 11, 20, 9, 0)),
                        createdAtDeviceMs = 0,
                    ),
                )
                check(c.id > 0)
                error("boom in the middle of the transaction")
            }
            fail()
        } catch (_: IllegalStateException) {
        }
        assertTrue("rolled back", store.allCheckouts().isEmpty())
    }
}
