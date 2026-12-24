package com.devsstream.pos.domain.server

import com.devsstream.pos.domain.order.OrderPayload
import com.devsstream.pos.domain.time.AnchoredClock
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.KeyValueStore
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.PosJson
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.IOException
import java.time.Instant
import kotlin.random.Random

data class ServerOrderRecord(
    val serverOrderNo: String,
    val clientOrderId: String,
    val payloadJson: String,
    val receivedAtServerMs: Long,
)

data class SaveResult(val record: ServerOrderRecord, val created: Boolean)

interface ServerOrderStore {
    suspend fun saveIfAbsent(clientOrderId: String, payloadJson: String, receivedAtServerMs: Long): SaveResult
    suspend fun all(): List<ServerOrderRecord>
    suspend fun count(): Int
}

interface CatalogSource {
    fun versions(): List<Int>
    fun load(version: Int): Catalog
}

class ResourceCatalogSource(private val folder: String = "/fakeserver") : CatalogSource {
    override fun versions(): List<Int> =
        (1..99).takeWhile { javaClass.getResource("$folder/catalog_v$it.json") != null }

    override fun load(version: Int): Catalog {
        val stream = javaClass.getResourceAsStream("$folder/catalog_v$version.json")
            ?: error("catalog_v$version.json not found")
        val text = stream.bufferedReader().use { it.readText() }
        return PosJson.decodeFromString(Catalog.serializer(), text)
    }
}

enum class FailureMode {
    RANDOM,

    NONE,

    ALWAYS_IO,

    ALWAYS_500_AFTER_SAVE,
}

sealed interface ServerEvent {
    data class OrderReceived(val clientOrderId: String, val serverOrderNo: String, val duplicate: Boolean) : ServerEvent
}

class FakeServer(
    private val orders: ServerOrderStore,
    private val settings: KeyValueStore,
    device: DeviceTime,
    private val catalogs: CatalogSource,
    private val random: Random = Random.Default,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val latencyMs: LongRange = 300L..2000L,
) : PosApi {
    private val clock = AnchoredClock(device, settings, "fake_server_clock")

    init {
        if (!clock.isInitialised) clock.set(device.wallClockMs() + SERVER_AHEAD_MS)
    }

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64)

    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    @Volatile
    var afterSave: (suspend (ServerOrderRecord) -> Unit)? = null

    var failureMode: FailureMode
        get() = settings.getString(KEY_MODE)?.let { runCatching { FailureMode.valueOf(it) }.getOrNull() } ?: FailureMode.RANDOM
        set(value) = settings.putString(KEY_MODE, value.name)

    val catalogVersion: Int
        get() = settings.getString(KEY_CATALOG)?.toIntOrNull()?.takeIf { it in catalogs.versions() } ?: catalogs.versions().first()

    fun bumpCatalog(): Int {
        val all = catalogs.versions()
        val next = all.firstOrNull { it > catalogVersion } ?: all.last()
        settings.putString(KEY_CATALOG, next.toString())
        return next
    }

    fun resetCatalog() = settings.putString(KEY_CATALOG, catalogs.versions().first().toString())

    fun serverNow(): Instant = Instant.ofEpochMilli(clock.nowMs()!!)

    fun setServerTime(instant: Instant) = clock.set(instant.toEpochMilli())

    suspend fun serverOrders(): List<ServerOrderRecord> = orders.all()
    suspend fun serverOrderCount(): Int = orders.count()

    override suspend fun getCatalog(): CatalogResponse {
        val latency = random.nextLong(latencyMs.first, latencyMs.last + 1)
        sleep(latency / 2)
        if (failureMode == FailureMode.ALWAYS_IO || (failureMode == FailureMode.RANDOM && random.nextDouble() < IO_FAILURE_RATE)) {
            throw IOException("Simulated network failure (getCatalog)")
        }
        val version = catalogVersion
        val response = CatalogResponse(version, clock.nowMs()!!, catalogs.load(version))
        sleep(latency - latency / 2)
        return response
    }

    override suspend fun postOrder(order: OrderPayload): PostOrderResponse {
        val latency = random.nextLong(latencyMs.first, latencyMs.last + 1)
        sleep(latency / 2)

        var http500AfterSave = false
        when (failureMode) {
            FailureMode.NONE -> Unit
            FailureMode.ALWAYS_IO -> throw IOException("Simulated network failure (postOrder)")
            FailureMode.ALWAYS_500_AFTER_SAVE -> http500AfterSave = true
            FailureMode.RANDOM -> {
                val r = random.nextDouble()
                if (r < IO_FAILURE_RATE) throw IOException("Simulated network failure (postOrder)")
                http500AfterSave = r < IO_FAILURE_RATE + HTTP_500_RATE
            }
        }

        val now = clock.nowMs()!!
        val result = orders.saveIfAbsent(order.clientOrderId, PosJson.encodeToString(OrderPayload.serializer(), order), now)
        _events.tryEmit(ServerEvent.OrderReceived(order.clientOrderId, result.record.serverOrderNo, !result.created))
        afterSave?.invoke(result.record)

        sleep(latency - latency / 2)
        if (http500AfterSave) throw ApiHttpException(500)
        return PostOrderResponse(result.record.serverOrderNo, now, duplicate = !result.created)
    }

    companion object {
        const val SERVER_AHEAD_MS = 150_000L
        const val IO_FAILURE_RATE = 0.20
        const val HTTP_500_RATE = 0.10
        private const val KEY_MODE = "fake_server_failure_mode"
        private const val KEY_CATALOG = "fake_server_catalog_version"
    }
}
