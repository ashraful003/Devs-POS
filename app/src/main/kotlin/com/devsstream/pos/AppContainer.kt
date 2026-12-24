package com.devsstream.pos

import android.app.Application
import android.content.Context
import android.os.Process
import androidx.room.Room
import com.devsstream.pos.data.CartStore
import com.devsstream.pos.data.db.PosDatabase
import com.devsstream.pos.data.db.RoomCatalogCache
import com.devsstream.pos.data.db.RoomPosStore
import com.devsstream.pos.data.server.RoomServerOrderStore
import com.devsstream.pos.data.server.ServerDatabase
import com.devsstream.pos.domain.catalog.CatalogRepository
import com.devsstream.pos.domain.checkout.CheckoutService
import com.devsstream.pos.domain.checkout.PosConfig
import com.devsstream.pos.domain.checkout.UuidGenerator
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.payment.LegacyCardGateway
import com.devsstream.pos.domain.seed.SeedLoader
import com.devsstream.pos.domain.server.FakeServer
import com.devsstream.pos.domain.server.ResourceCatalogSource
import com.devsstream.pos.domain.server.ServerEvent
import com.devsstream.pos.domain.sync.SyncEngine
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.platform.AndroidDeviceTime
import com.devsstream.pos.platform.PrefsKeyValueStore
import com.devsstream.pos.worker.SyncScheduler
import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val device = AndroidDeviceTime(app)
    private val prefs = app.getSharedPreferences("pos_prefs", Context.MODE_PRIVATE)
    val kv = PrefsKeyValueStore(prefs)

    private val db: PosDatabase = Room.databaseBuilder(app, PosDatabase::class.java, "pos.db").build()
    private val serverDb: ServerDatabase = Room.databaseBuilder(app, ServerDatabase::class.java, "fake_server.db").build()
    val store = RoomPosStore(db)
    val cart = CartStore(kv)

    val keeper = ServerTimeKeeper(device, kv)
    val server = FakeServer(
        orders = RoomServerOrderStore(serverDb),
        settings = PrefsKeyValueStore(app.getSharedPreferences("fake_server_prefs", Context.MODE_PRIVATE)),
        device = device,
        catalogs = ResourceCatalogSource(),
    )
    val catalogRepo = CatalogRepository(server, RoomCatalogCache(db), keeper)

    val terminal = LegacyCardTerminal()
    private val cardGateway = LegacyCardGateway(terminal)

    private val _justCompleted = MutableStateFlow<OrderRecord?>(null)

    val justCompleted: StateFlow<OrderRecord?> = _justCompleted.asStateFlow()

    val checkout = CheckoutService(
        store = store,
        clock = keeper,
        device = device,
        card = cardGateway,
        scope = scope,
        config = PosConfig(),
        ids = UuidGenerator,
        onOrderSaved = { order ->
            cart.clear()
            _justCompleted.value = order
            SyncScheduler.kick(app)
        },
    )
    val sync = SyncEngine(store, server, keeper, maxAttempts = PosConfig().maxSyncAttempts)
    val seed = SeedLoader(store)

    val openCheckout: StateFlow<CheckoutView?> =
        store.observeOpenCheckout().stateIn(scope, SharingStarted.Eagerly, null)

    val orders: StateFlow<List<OrderRecord>> =
        store.observeOrders().stateIn(scope, SharingStarted.Eagerly, emptyList())

    data class BoardEntry(val atServerMs: Long, val serverOrderNo: String, val clientOrderId: String, val duplicate: Boolean)

    private val _board = MutableStateFlow<List<BoardEntry>>(emptyList())
    val board: StateFlow<List<BoardEntry>> = _board.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            server.events.collect { event ->
                when (event) {
                    is ServerEvent.OrderReceived -> _board.update {
                        (listOf(BoardEntry(server.serverNow().toEpochMilli(), event.serverOrderNo, event.clientOrderId, event.duplicate)) + it)
                            .take(60)
                    }
                }
            }
        }
    }

    fun kickSync() = SyncScheduler.kick(app)

    fun dismissReceipt() {
        _justCompleted.value = null
    }

    fun start() {
        SyncScheduler.schedulePeriodic(app)
        scope.launch {
            catalogRepo.loadCached()
            sync.requeueInterrupted()
            runCatching { checkout.recoverAfterRestart() }
            SyncScheduler.kick(app)
            catalogRepo.refreshWithRetry()
            while (true) {
                delay(if (catalogRepo.catalog.value == null) RETRY_WITHOUT_CATALOG_MS else REFRESH_EVERY_MS)
                catalogRepo.refresh()
            }
        }
    }

    fun armKillAfterNextServerSave() {
        server.afterSave = {
            server.afterSave = null
            Process.killProcess(Process.myPid())
        }
    }

    private companion object {
        const val REFRESH_EVERY_MS = 60_000L
        const val RETRY_WITHOUT_CATALOG_MS = 3_000L
    }
}
