package com.devsstream.pos.domain.payment

import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

sealed interface CardResult {
    data class Approved(val authCode: String?, val viaQuery: Boolean = false) : CardResult
    data class Declined(val reason: String, val viaQuery: Boolean = false) : CardResult

    data object Unknown : CardResult
}

fun CardResult.sourceLabel(): String = when (this) {
    is CardResult.Approved -> if (viaQuery) "status query" else "terminal callback"
    is CardResult.Declined -> if (viaQuery) "status query" else "terminal callback"
    CardResult.Unknown -> "status query"
}

fun interface CardResultSink {
    fun onResult(ref: String, result: CardResult)
}

interface CardGateway {
    suspend fun charge(amountPoisha: Long, ref: String, sink: CardResultSink): CardResult

    fun queryStatus(ref: String): CardResult

    fun attempts(ref: String): Int
}

class LegacyCardGateway(
    private val terminal: LegacyCardTerminal,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : CardGateway {
    override suspend fun charge(amountPoisha: Long, ref: String, sink: CardResultSink): CardResult {
        val first = CompletableDeferred<CardResult>()

        val callback = object : LegacyCardTerminal.Callback {
            override fun onApproved(authCode: String) = deliver(CardResult.Approved(authCode))
            override fun onDeclined(reason: String) = deliver(CardResult.Declined(reason))

            private fun deliver(result: CardResult) {
                try {
                    sink.onResult(ref, result)
                } finally {
                    first.complete(result)
                }
            }
        }

        terminal.charge(amountPoisha, ref, callback)

        val answered = withTimeoutOrNull(timeoutMs) { first.await() }
        if (answered != null) return answered

        val queried = queryStatus(ref)
        sink.onResult(ref, queried)
        return queried
    }

    override fun queryStatus(ref: String): CardResult = when (terminal.queryStatus(ref)) {
        "APPROVED" -> CardResult.Approved(null, viaQuery = true)
        "DECLINED" -> CardResult.Declined("DECLINED (confirmed by status query)", viaQuery = true)
        else -> CardResult.Unknown
    }

    override fun attempts(ref: String): Int = terminal.attempts(ref)

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
    }
}
