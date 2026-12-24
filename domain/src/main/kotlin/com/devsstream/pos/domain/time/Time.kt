package com.devsstream.pos.domain.time

import com.devsstream.pos.engine.PosJson
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

interface DeviceTime {
    fun elapsedRealtimeMs(): Long

    fun wallClockMs(): Long

    fun bootId(): String
}

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class InMemoryKeyValueStore : KeyValueStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}

@Serializable
data class TimeAnchor(
    val serverMs: Long,
    val elapsedMs: Long,
    val bootId: String,
    val wallMs: Long,
)

enum class TimeConfidence {
    SYNCED,

    ESTIMATED,
}

class AnchoredClock(
    private val device: DeviceTime,
    private val store: KeyValueStore,
    private val key: String,
    private val checkpointEveryMs: Long = 60_000,
) {
    private val lock = Any()
    private var anchor: TimeAnchor? = store.getString(key)?.let {
        runCatching { PosJson.decodeFromString(TimeAnchor.serializer(), it) }.getOrNull()
    }
    private var estimated = false

    val isInitialised: Boolean get() = synchronized(lock) { anchor != null }

    fun confidence(): TimeConfidence = synchronized(lock) { if (estimated) TimeConfidence.ESTIMATED else TimeConfidence.SYNCED }

    fun nowMs(): Long? = synchronized(lock) {
        val a = anchor ?: return null
        val elapsedNow = device.elapsedRealtimeMs()
        if (a.bootId == device.bootId() && elapsedNow >= a.elapsedMs) {
            val now = a.serverMs + (elapsedNow - a.elapsedMs)
            if (elapsedNow - a.elapsedMs >= checkpointEveryMs) setAnchor(now, elapsedNow)
            now
        } else {
            val bridged = a.serverMs + maxOf(0L, device.wallClockMs() - a.wallMs)
            setAnchor(bridged, elapsedNow)
            estimated = true
            bridged
        }
    }

    fun set(serverMs: Long, atElapsedMs: Long = device.elapsedRealtimeMs()) = synchronized(lock) {
        setAnchor(serverMs, atElapsedMs)
        estimated = false
    }

    private fun setAnchor(serverMs: Long, elapsedMs: Long) {
        val a = TimeAnchor(serverMs, elapsedMs, device.bootId(), device.wallClockMs())
        anchor = a
        store.putString(key, PosJson.encodeToString(TimeAnchor.serializer(), a))
    }
}

fun interface ServerClock {
    fun now(): Instant?
}

class ServerTimeUnavailableException :
    IllegalStateException("Server time is not known yet - connect once to synchronise the clock")

class ServerTimeKeeper(private val device: DeviceTime, store: KeyValueStore) : ServerClock {
    private val clock = AnchoredClock(device, store, "server_time_anchor")

    override fun now(): Instant? = clock.nowMs()?.let { Instant.ofEpochMilli(it) }

    fun confidence(): TimeConfidence = clock.confidence()

    fun elapsed(): Long = device.elapsedRealtimeMs()

    fun onServerTime(serverMs: Long, sentElapsedMs: Long, receivedElapsedMs: Long) {
        val mid = sentElapsedMs + (receivedElapsedMs - sentElapsedMs) / 2
        clock.set(serverMs, mid)
    }
}
