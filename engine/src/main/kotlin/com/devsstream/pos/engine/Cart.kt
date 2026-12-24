package com.devsstream.pos.engine

import kotlinx.serialization.Serializable

@Serializable
data class Selection(
    val productId: String,
    val sizeId: String? = null,
    val options: Map<String, Int> = emptyMap(),
) {
    fun key(): String =
        productId + "|" + (sizeId ?: "-") + "|" +
            options.filterValues { it > 0 }.toSortedMap().entries.joinToString(",") { "${it.key}x${it.value}" }
}

@Serializable
data class CartLine(val selection: Selection, val quantity: Int = 1)
