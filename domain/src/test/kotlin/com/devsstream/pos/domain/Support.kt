package com.devsstream.pos.domain

import com.devsstream.pos.domain.checkout.CheckoutService
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.payment.CardGateway
import com.devsstream.pos.domain.payment.LegacyCardGateway
import com.devsstream.pos.domain.server.FailureMode
import com.devsstream.pos.domain.server.FakeServer
import com.devsstream.pos.domain.server.SaveResult
import com.devsstream.pos.domain.server.ServerOrderRecord
import com.devsstream.pos.domain.server.ServerOrderStore
import com.devsstream.pos.domain.server.ResourceCatalogSource
import com.devsstream.pos.domain.store.InMemoryPosStore
import com.devsstream.pos.domain.sync.SyncEngine
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.InMemoryKeyValueStore
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.Money
import com.devsstream.pos.engine.Product
import com.devsstream.pos.engine.Selection
import com.devsstream.pos.engine.TaxConfig
import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class InMemoryServerOrderStore : ServerOrderStore {
    private val mutex = Mutex()
    private val orders = LinkedHashMap<String, ServerOrderRecord>()

    override suspend fun saveIfAbsent(clientOrderId: String, payloadJson: String, receivedAtServerMs: Long): SaveResult =
        mutex.withLock {
            orders[clientOrderId]?.let { return@withLock SaveResult(it, created = false) }
            val rec = ServerOrderRecord(
                serverOrderNo = "SRV-" + (orders.size + 1).toString().padStart(6, '0'),
                clientOrderId = clientOrderId,
                payloadJson = payloadJson,
                receivedAtServerMs = receivedAtServerMs,
            )
            orders[clientOrderId] = rec
            SaveResult(rec, created = true)
        }

    override suspend fun all(): List<ServerOrderRecord> = mutex.withLock { orders.values.toList() }
    override suspend fun count(): Int = mutex.withLock { orders.size }
}

object T {
    val dhaka: ZoneId = ZoneId.of("Asia/Dhaka")

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Instant =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, dhaka).toInstant()

    fun p(text: String): Long = Money.parse(text)!!

    val catalogV1: Catalog by lazy { ResourceCatalogSource().load(1) }

    val X = Selection("latte", "large", mapOf("oat" to 1, "extra-shot" to 1, "vanilla" to 1))

    fun tc06Lines() = listOf(CartLine(X, 2), CartLine(Selection("croissant"), 2), CartLine(Selection("brownie"), 2))

    fun miniCatalog(priceBdt: Long): Catalog = Catalog(
        version = 9,
        products = listOf(Product("item", "Item", "FOOD", priceBdt * 100)),
        tax = TaxConfig("VAT", "VAT", 0),
    )

    fun mini(): List<CartLine> = listOf(CartLine(Selection("item"), 1))
}

class ManualDeviceTime(
    var elapsed: Long = 5_000_000,
    var wall: Long = T.at(2026, 11, 20, 15, 27, 30).toEpochMilli(),
    var boot: String = "boot-1",
) : DeviceTime {
    override fun elapsedRealtimeMs() = elapsed
    override fun wallClockMs() = wall
    override fun bootId() = boot

    fun advance(ms: Long) {
        elapsed += ms
        wall += ms
    }
}

class DyingGateway(private val terminal: LegacyCardTerminal = LegacyCardTerminal()) : CardGateway {
    override suspend fun charge(amountPoisha: Long, ref: String, sink: com.devsstream.pos.domain.payment.CardResultSink): com.devsstream.pos.domain.payment.CardResult {
        terminal.charge(
            amountPoisha, ref,
            object : LegacyCardTerminal.Callback {
                override fun onApproved(authCode: String) {}
                override fun onDeclined(reason: String) {}
            },
        )
        kotlinx.coroutines.awaitCancellation()
    }

    override fun queryStatus(ref: String) = com.devsstream.pos.domain.payment.CardResult.Unknown
    override fun attempts(ref: String) = terminal.attempts(ref)
}

class Harness(
    cardTimeoutMs: Long = LegacyCardGateway.DEFAULT_TIMEOUT_MS,
    val terminal: LegacyCardTerminal = LegacyCardTerminal(),
    val store: InMemoryPosStore = InMemoryPosStore(),
    val device: ManualDeviceTime = ManualDeviceTime(),
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    serverNow: Instant = T.at(2026, 11, 20, 15, 30),
    gatewayOverride: CardGateway? = null,
) {
    val kv = InMemoryKeyValueStore()
    val keeper = ServerTimeKeeper(device, kv).also {
        it.onServerTime(serverNow.toEpochMilli(), device.elapsed, device.elapsed)
    }
    val gateway: CardGateway = gatewayOverride ?: LegacyCardGateway(terminal, cardTimeoutMs)
    val savedOrders = CopyOnWriteArrayList<OrderRecord>()
    val service = CheckoutService(store, keeper, device, gateway, scope, onOrderSaved = { savedOrders += it })
    val catalog: Catalog = T.catalogV1

    val serverStore = InMemoryServerOrderStore()
    val server = FakeServer(
        orders = serverStore,
        settings = InMemoryKeyValueStore(),
        device = device,
        catalogs = ResourceCatalogSource(),
        random = Random(42),
        sleep = { },
    ).also { it.failureMode = FailureMode.NONE }
    val sync = SyncEngine(store, server, keeper)

    suspend fun begin(lines: List<CartLine> = T.tc06Lines(), coupon: String? = "DEVS10", cat: Catalog = catalog): CheckoutView =
        service.begin(lines, cat, coupon)

    suspend fun tender(id: Long): TenderRecord = store.allTenders().first { it.id == id }

    suspend fun awaitTender(id: Long, state: TenderState, timeoutMs: Long = 10_000): TenderRecord =
        withTimeout(timeoutMs) {
            while (true) {
                val t = tender(id)
                if (t.state == state) return@withTimeout t
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    suspend fun cashSale(priceBdt: Long = 100): OrderRecord {
        val cat = T.miniCatalog(priceBdt)
        val v = service.begin(T.mini(), cat, null)
        return service.payCash(v.checkout.id, v.checkout.payable).order!!
    }

    fun close() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}
