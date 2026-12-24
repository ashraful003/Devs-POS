package com.devsstream.pos.domain.summary

import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod

data class ItemUnits(val productId: String, val name: String, val units: Int)

data class SalesSummary(
    val businessDate: String,
    val orderCount: Int,
    val totalPayable: Long,
    val cashTotal: Long,
    val cardTotal: Long,
    val items: List<ItemUnits>,
    val unsyncedCount: Int,
) {
    val topItem: ItemUnits? get() = items.firstOrNull()
}

fun summarize(businessDate: String, orders: List<OrderDetails>): SalesSummary {
    val units = LinkedHashMap<String, ItemUnits>()
    var cash = 0L
    var card = 0L
    for (d in orders) {
        for (l in d.lines) {
            val cur = units[l.productId]
            units[l.productId] = ItemUnits(l.productId, l.productName, (cur?.units ?: 0) + l.quantity)
        }
        for (p in d.payments) {
            when (p.method) {
                TenderMethod.CASH -> cash += p.amount
                TenderMethod.CARD -> card += p.amount
            }
        }
    }
    return SalesSummary(
        businessDate = businessDate,
        orderCount = orders.size,
        totalPayable = orders.sumOf { it.order.payable },
        cashTotal = cash,
        cardTotal = card,
        items = units.values.sortedWith(compareByDescending<ItemUnits> { it.units }.thenBy { it.name }),
        unsyncedCount = orders.count { it.order.status != OrderStatus.SYNCED },
    )
}
