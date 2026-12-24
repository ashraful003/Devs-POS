package com.devsstream.pos.domain.sync

import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.order.OrderPayload
import com.devsstream.pos.domain.server.PosApi
import com.devsstream.pos.domain.store.PosStore
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.PosJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class SyncOutcome {
    IDLE,

    RETRY_LATER,
}

class SyncEngine(
    private val store: PosStore,
    private val api: PosApi,
    private val keeper: ServerTimeKeeper,
    private val maxAttempts: Int = 5,
) {
    private val gate = Mutex()

    private enum class Step { CONTINUE, IDLE, RETRY }

    suspend fun runPending(): SyncOutcome = gate.withLock {
        var step = uploadNext()
        while (step == Step.CONTINUE) step = uploadNext()
        if (step == Step.RETRY) SyncOutcome.RETRY_LATER else SyncOutcome.IDLE
    }

    private suspend fun uploadNext(): Step {
        val claimed = store.transaction {
            val next = oldestOrder(OrderStatus.PENDING) ?: return@transaction null
            val syncing = next.copy(status = OrderStatus.SYNCING)
            updateOrder(syncing)
            syncing
        } ?: return Step.IDLE

        try {
            val payload = PosJson.decodeFromString(OrderPayload.serializer(), claimed.payloadJson)
            val sent = keeper.elapsed()
            val response = api.postOrder(payload)
            val received = keeper.elapsed()
            keeper.onServerTime(response.serverTime, sent, received)
            store.transaction {
                val cur = order(claimed.id) ?: return@transaction
                updateOrder(
                    cur.copy(
                        status = OrderStatus.SYNCED,
                        serverOrderNo = response.serverOrderNo,
                        serverDuplicate = response.duplicate,
                        syncedAtServerMs = response.serverTime,
                        lastError = null,
                    ),
                )
            }
            return Step.CONTINUE
        } catch (e: CancellationException) {
            withContext(NonCancellable) { revertToPending(claimed.id) }
            throw e
        } catch (e: Exception) {
            val becameFailed = store.transaction {
                val cur = order(claimed.id) ?: return@transaction false
                val attempts = cur.syncAttempts + 1
                val failed = attempts >= maxAttempts
                updateOrder(
                    cur.copy(
                        syncAttempts = attempts,
                        lastError = e.message ?: e.javaClass.simpleName,
                        status = if (failed) OrderStatus.FAILED else OrderStatus.PENDING,
                    ),
                )
                failed
            }
            return if (becameFailed) Step.CONTINUE else Step.RETRY
        }
    }

    suspend fun retry(orderId: Long) {
        store.transaction {
            val o = order(orderId) ?: return@transaction
            if (o.status == OrderStatus.FAILED) {
                updateOrder(o.copy(status = OrderStatus.PENDING, syncAttempts = 0, lastError = null))
            }
        }
    }

    suspend fun requeueInterrupted(): Int = store.transaction {
        val stuck = orders(OrderStatus.SYNCING)
        stuck.forEach { updateOrder(it.copy(status = OrderStatus.PENDING)) }
        stuck.size
    }

    private suspend fun revertToPending(orderId: Long) {
        store.transaction {
            val cur = order(orderId) ?: return@transaction
            if (cur.status == OrderStatus.SYNCING) updateOrder(cur.copy(status = OrderStatus.PENDING))
        }
    }
}
