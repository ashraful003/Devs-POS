package com.devsstream.pos.data

import com.devsstream.pos.domain.time.KeyValueStore
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.PosJson
import com.devsstream.pos.engine.Selection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
data class CartState(val lines: List<CartLine> = emptyList(), val coupon: String = "")

class CartStore(private val kv: KeyValueStore) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<CartState> = _state.asStateFlow()

    fun add(selection: Selection, quantity: Int) = change { s ->
        val key = selection.key()
        val existing = s.lines.indexOfFirst { it.selection.key() == key }
        if (existing >= 0) {
            s.copy(lines = s.lines.mapIndexed { i, l -> if (i == existing) l.copy(quantity = l.quantity + quantity) else l })
        } else {
            s.copy(lines = s.lines + CartLine(selection, quantity))
        }
    }

    fun replace(oldKey: String, selection: Selection, quantity: Int) = change { s ->
        val without = s.lines.filterNot { it.selection.key() == oldKey }
        val key = selection.key()
        val existing = without.indexOfFirst { it.selection.key() == key }
        val lines = if (existing >= 0) {
            without.mapIndexed { i, l -> if (i == existing) l.copy(quantity = l.quantity + quantity) else l }
        } else {
            val at = s.lines.indexOfFirst { it.selection.key() == oldKey }.coerceAtLeast(0).coerceAtMost(without.size)
            without.toMutableList().apply { add(at, CartLine(selection, quantity)) }
        }
        s.copy(lines = lines)
    }

    fun setQuantity(key: String, quantity: Int) = change { s ->
        if (quantity <= 0) {
            s.copy(lines = s.lines.filterNot { it.selection.key() == key })
        } else {
            s.copy(lines = s.lines.map { if (it.selection.key() == key) it.copy(quantity = quantity) else it })
        }
    }

    fun setCoupon(code: String) = change { it.copy(coupon = code) }

    fun clear() = change { CartState() }

    fun restore(lines: List<CartLine>, coupon: String) = change { CartState(lines, coupon) }

    private fun change(f: (CartState) -> CartState) {
        _state.update(f)
        kv.putString(KEY, PosJson.encodeToString(CartState.serializer(), _state.value))
    }

    private fun load(): CartState =
        kv.getString(KEY)?.let { runCatching { PosJson.decodeFromString(CartState.serializer(), it) }.getOrNull() } ?: CartState()

    private companion object {
        const val KEY = "cart_state"
    }
}
