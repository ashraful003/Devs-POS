package com.devsstream.pos.domain.server

import com.devsstream.pos.domain.order.OrderPayload
import com.devsstream.pos.engine.Catalog
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
data class CatalogResponse(
    val version: Int,
    val serverTime: Long,
    val catalog: Catalog,
)

@Serializable
data class PostOrderResponse(
    val serverOrderNo: String,
    val serverTime: Long,
    val duplicate: Boolean,
)

class ApiHttpException(val code: Int) : IOException("HTTP $code")

interface PosApi {
    suspend fun getCatalog(): CatalogResponse

    suspend fun postOrder(order: OrderPayload): PostOrderResponse
}
