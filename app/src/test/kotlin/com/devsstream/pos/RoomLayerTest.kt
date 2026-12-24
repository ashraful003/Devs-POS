package com.devsstream.pos

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.devsstream.pos.data.CartStore
import com.devsstream.pos.data.db.PosDatabase
import com.devsstream.pos.data.db.RoomCatalogCache
import com.devsstream.pos.data.db.RoomPosStore
import com.devsstream.pos.data.server.RoomServerOrderStore
import com.devsstream.pos.data.server.ServerDatabase
import com.devsstream.pos.domain.checkout.CheckoutService
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.order.OrderPayload
import com.devsstream.pos.domain.payment.LegacyCardGateway
import com.devsstream.pos.domain.seed.SeedLoader
import com.devsstream.pos.domain.server.FailureMode
import com.devsstream.pos.domain.server.FakeServer
import com.devsstream.pos.domain.server.ResourceCatalogSource
import com.devsstream.pos.domain.summary.summarize
import com.devsstream.pos.domain.sync.SyncEngine
import com.devsstream.pos.domain.sync.SyncOutcome
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.InMemoryKeyValueStore
import com.devsstream.pos.domain.time.ServerClock
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.Selection
import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomLayerTest {
    private lateinit var db: PosDatabase
    private lateinit var serverDb: ServerDatabase
    private lateinit var store: RoomPosStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val catalog by lazy { ResourceCatalogSource().load(1) }
    private val saved = CopyOnWriteArrayList<OrderRecord>()

    private val serverNow: Instant = ZonedDateTime.of(2026, 11, 20, 15, 30, 0, 0, ZoneId.of("Asia/Dhaka")).toInstant()

    private val device = object : DeviceTime {
        override fun elapsedRealtimeMs() = System.nanoTime() / 1_000_000
        override fun wallClockMs() = System.currentTimeMillis()
        override fun bootId() = "test"
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(ctx, PosDatabase::class.java).allowMainThreadQueries().build()
        serverDb = Room.inMemoryDatabaseBuilder(ctx, ServerDatabase::class.java).allowMainThreadQueries().build()
        store = RoomPosStore(db)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        serverDb.close()
    }

    private val terminal = LegacyCardTerminal()

    private fun service() = CheckoutService(
        store = store,
        clock = ServerClock { serverNow },
        device = device,
        card = LegacyCardGateway(terminal),
        scope = scope,
        onOrderSaved = { saved += it },
    )

    private fun tc06() = listOf(
        CartLine(Selection("latte", "large", mapOf("oat" to 1, "extra-shot" to 1, "vanilla" to 1)), 2),
        CartLine(Selection("croissant"), 2),
        CartLine(Selection("brownie"), 2),
    )

    private suspend fun waitUntil(ms: Long = 20_000, cond: suspend () -> Boolean) {
        withTimeout(ms) { while (!cond()) delay(50) }
    }

    private suspend fun cashSale(svc: CheckoutService): OrderRecord {
        val view = svc.begin(tc06(), catalog, "DEVS10")
        return svc.payCash(view.checkout.id, view.checkout.payable, partial = false).order!!
    }

    @Test
    fun cash_sale_is_one_atomic_write_and_reads_back_identically() = runBlocking<Unit> {
        val svc = service()
        val view = svc.begin(tc06(), catalog, "DEVS10")
        assertEquals(109400L, view.checkout.payable)
        assertNotNull("checkout is visible as OPEN", store.observeOpenCheckout().first())

        val out = svc.payCash(view.checkout.id, 110000, partial = false)
        assertEquals(600L, out.change)
        val order = out.order!!
        assertEquals("T1-20261120-0001", order.receiptNo)
        assertEquals(OrderStatus.PENDING, order.status)

        val d = store.orderDetails(order.id)!!
        assertEquals(3, d.lines.size)
        assertEquals(1, d.payments.size)
        assertEquals(TenderMethod.CASH, d.payments[0].method)
        assertEquals(109400L, d.payments[0].amount)
        assertEquals(110000L, d.payments[0].tendered)
        assertEquals(600L, d.payments[0].change)
        assertEquals("the stored snapshot survives the JSON round trip", view.checkout.breakdown, d.order.breakdown)
        assertEquals(view.checkout.clientOrderId, d.order.clientOrderId)
        assertTrue(d.order.payloadJson.contains(view.checkout.clientOrderId))
        assertNull("no open checkout is left", store.observeOpenCheckout().first())
        assertEquals(1, saved.size)
    }

    @Test
    fun a_failed_transaction_leaves_nothing_behind() = runBlocking<Unit> {
        val svc = service()
        val view = svc.begin(tc06(), catalog, null)
        try {
            store.transaction {
                insertTender(
                    TenderRecord(checkoutId = view.checkout.id, seq = 1, method = TenderMethod.CASH, state = TenderState.RECEIVED, amount = 100),
                )
                error("boom")
            }
            fail("the exception must propagate")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertTrue("the tender written before the error was rolled back", store.transaction { tenders(view.checkout.id) }.isEmpty())
    }

    @Test
    fun receipt_numbers_and_client_ids_are_unique_in_the_database() = runBlocking<Unit> {
        val svc = service()
        val order = cashSale(svc)
        val d = store.orderDetails(order.id)!!

        expectFailure {
            store.transaction { insertOrder(d.copy(order = d.order.copy(id = 0, clientOrderId = "another", receiptNo = "T1-20261120-9999"))) }
        }
        expectFailure {
            store.transaction { insertOrder(d.copy(order = d.order.copy(id = 0, receiptSeq = 2, receiptNo = "T1-20261120-0002"))) }
        }
        assertEquals(1, store.observeOrders().first().size)
        assertEquals(1, store.transaction { maxReceiptSeq("2026-11-20") })
    }

    @Test
    fun split_payment_card_then_cash_saves_one_order_with_both_payments() = runBlocking<Unit> {
        val svc = service()
        val view = svc.begin(tc06(), catalog, "DEVS10")
        svc.startCardCharge(view.checkout.id, 50000)

        val charging = store.observeOpenCheckout().first()!!.tenders.single()
        assertEquals(TenderState.CHARGING, charging.state)
        val ref = requireNotNull(charging.cardRef)

        waitUntil { store.observeOpenCheckout().first()?.tenders?.single()?.state == TenderState.APPROVED }
        val rest = store.observeOpenCheckout().first()!!.remaining
        assertEquals(59400L, rest)

        val order = svc.payCash(view.checkout.id, rest, partial = false).order!!
        val d = store.orderDetails(order.id)!!
        assertEquals(listOf(TenderMethod.CARD, TenderMethod.CASH), d.payments.map { it.method })
        assertEquals(109400L, d.payments.sumOf { it.amount })
        assertEquals("the card was charged exactly once", 1, terminal.attempts(ref))
    }

    @Test
    fun appendix_b_seed_gives_the_expected_day_in_room() = runBlocking<Unit> {
        val loader = SeedLoader(store)
        val first = loader.load(loader.loadSpec(), catalog)
        assertEquals(6, first.inserted)
        assertTrue(first.problems.toString(), first.problems.isEmpty())

        val s = summarize("2026-11-20", store.observeDay("2026-11-20").first())
        assertEquals(6, s.orderCount)
        assertEquals(491400L, s.totalPayable)
        assertEquals(232500L, s.cashTotal)
        assertEquals(258900L, s.cardTotal)
        assertEquals("croissant", s.topItem?.productId)
        assertEquals(9, s.topItem?.units)
        assertEquals(0, s.unsyncedCount)
        assertEquals(listOf("2026-11-20"), store.observeBusinessDates().first())

        val second = loader.load(loader.loadSpec(), catalog)
        assertEquals("loading twice must not duplicate anything", 0, second.inserted)
        assertEquals(6, second.alreadyThere)
    }

    @Test
    fun sync_runs_in_creation_order_and_the_server_is_idempotent() = runBlocking<Unit> {
        val svc = service()
        val a = cashSale(svc)
        val b = cashSale(svc)
        val server = fakeServer(FailureMode.NONE)
        val sync = SyncEngine(store, server, ServerTimeKeeper(device, InMemoryKeyValueStore()))

        assertEquals(SyncOutcome.IDLE, sync.runPending())
        val ra = store.transaction { order(a.id) }!!
        val rb = store.transaction { order(b.id) }!!
        assertEquals(OrderStatus.SYNCED, ra.status)
        assertEquals(OrderStatus.SYNCED, rb.status)
        assertEquals("SRV-000001", ra.serverOrderNo)
        assertEquals("SRV-000002", rb.serverOrderNo)

        val again = server.postOrder(PosJson.decodeFromString(OrderPayload.serializer(), a.payloadJson))
        assertTrue(again.duplicate)
        assertEquals("SRV-000001", again.serverOrderNo)
        assertEquals(2, server.serverOrderCount())
    }

    @Test
    fun five_failed_attempts_make_it_failed_and_retry_brings_it_back() = runBlocking<Unit> {
        val svc = service()
        val a = cashSale(svc)
        val server = fakeServer(FailureMode.ALWAYS_IO)
        val sync = SyncEngine(store, server, ServerTimeKeeper(device, InMemoryKeyValueStore()))

        repeat(4) {
            assertEquals(SyncOutcome.RETRY_LATER, sync.runPending())
            assertEquals(OrderStatus.PENDING, store.transaction { order(a.id) }!!.status)
        }
        sync.runPending()
        val failed = store.transaction { order(a.id) }!!
        assertEquals(OrderStatus.FAILED, failed.status)
        assertEquals(5, failed.syncAttempts)
        assertNotNull(failed.lastError)
        assertEquals("nothing was deleted", 1, store.observeOrders().first().size)

        sync.retry(a.id)
        val retried = store.transaction { order(a.id) }!!
        assertEquals(OrderStatus.PENDING, retried.status)
        assertEquals(0, retried.syncAttempts)

        server.failureMode = FailureMode.NONE
        assertEquals(SyncOutcome.IDLE, sync.runPending())
        assertEquals(OrderStatus.SYNCED, store.transaction { order(a.id) }!!.status)
    }

    @Test
    fun an_upload_that_died_with_the_process_is_requeued() = runBlocking<Unit> {
        val a = cashSale(service())
        store.transaction { updateOrder(order(a.id)!!.copy(status = OrderStatus.SYNCING)) }
        val sync = SyncEngine(store, fakeServer(FailureMode.NONE), ServerTimeKeeper(device, InMemoryKeyValueStore()))
        assertEquals(1, sync.requeueInterrupted())
        assertEquals(OrderStatus.PENDING, store.transaction { order(a.id) }!!.status)
    }

    @Test
    fun catalog_cache_and_cart_survive_a_round_trip() = runBlocking<Unit> {
        val cache = RoomCatalogCache(db)
        assertNull(cache.load())
        cache.save(catalog)
        assertEquals(catalog, cache.load())

        val kv = InMemoryKeyValueStore()
        val cart = CartStore(kv)
        cart.add(Selection("croissant"), 2)
        cart.add(Selection("croissant"), 1)
        cart.setCoupon("DEVS10")
        val reloaded = CartStore(kv).state.value
        assertEquals(listOf(CartLine(Selection("croissant"), 3)), reloaded.lines)
        assertEquals("DEVS10", reloaded.coupon)
        cart.clear()
        assertTrue(CartStore(kv).state.value.lines.isEmpty())
    }

    @Test
    fun fake_server_orders_are_kept_in_their_own_database_and_are_unique_by_client_id() = runBlocking<Unit> {
        val server = fakeServer(FailureMode.NONE)
        val payload = PosJson.decodeFromString(OrderPayload.serializer(), cashSale(service()).payloadJson)
        val r1 = server.postOrder(payload)
        val r2 = server.postOrder(payload)
        assertFalse(r1.duplicate)
        assertTrue(r2.duplicate)
        assertEquals(r1.serverOrderNo, r2.serverOrderNo)
        assertEquals(1, server.serverOrderCount())
    }

    private fun fakeServer(mode: FailureMode): FakeServer {
        val settings = InMemoryKeyValueStore()
        val s = FakeServer(
            orders = RoomServerOrderStore(serverDb),
            settings = settings,
            device = device,
            catalogs = ResourceCatalogSource(),
            random = Random(7),
            sleep = {},
            latencyMs = 0L..0L,
        )
        s.failureMode = mode
        return s
    }

    private suspend fun expectFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            return
        }
        fail("expected the database to reject this")
    }
}
