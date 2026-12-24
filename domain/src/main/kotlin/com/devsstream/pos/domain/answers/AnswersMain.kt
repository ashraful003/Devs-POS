package com.devsstream.pos.domain.answers

import com.devsstream.pos.domain.checkout.CheckoutService
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.order.BreakdownText
import com.devsstream.pos.domain.payment.LegacyCardGateway
import com.devsstream.pos.domain.seed.SeedLoader
import com.devsstream.pos.domain.server.ResourceCatalogSource
import com.devsstream.pos.domain.store.InMemoryPosStore
import com.devsstream.pos.domain.summary.summarize
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.InMemoryKeyValueStore
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.Money
import com.devsstream.pos.engine.Product
import com.devsstream.pos.engine.Selection
import com.devsstream.pos.engine.TaxConfig
import com.devsstream.pos.engine.priceOrder
import com.devsstream.terminal.LegacyCardTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.time.ZoneId
import java.time.ZonedDateTime

fun main() = runBlocking {
    val dhaka = ZoneId.of("Asia/Dhaka")
    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, s, 0, dhaka).toInstant()
    fun bdt(p: Long) = Money.format(p)

    val catalog = ResourceCatalogSource().load(1)
    val store = InMemoryPosStore()
    val loader = SeedLoader(store)
    val seeded = loader.load(loader.loadSpec(), catalog)
    check(seeded.problems.isEmpty()) { seeded.problems.toString() }
    val day = "2026-11-20"
    val orders = store.observeDay(day).first()

    println("=== Q1  payable of each Appendix B order and the day's total ===")
    for (d in orders) {
        val id = d.order.clientOrderId.substringAfterLast("-")
        val time = java.time.Instant.ofEpochMilli(d.order.createdAtServerMs).atZone(dhaka).toLocalTime()
        val b = d.order.breakdown
        println("$id  $time  ${d.order.receiptNo}  total-before-rounding ${bdt(b.totalExact)}  PAYABLE ${Money.formatWhole(d.order.payable)}")
        val promos = b.promos.joinToString(" ") { "${it.id} -${bdt(it.amount)}" }.ifEmpty { "no promo" }
        val discount = if (b.appliedDiscountId == null) "no order discount" else "${b.appliedDiscountId} -${bdt(b.orderDiscount)}"
        println("      gross ${bdt(b.grossTotal)} | $promos | subtotal ${bdt(b.subtotal)} | $discount | after ${bdt(b.discountedSubtotal)} | VAT ${bdt(b.vat)}")
    }
    val summary = summarize(day, orders)
    println("DAY TOTAL payable = ${Money.formatWhole(summary.totalPayable)} over ${summary.orderCount} orders")

    println()
    println("=== Q2  cash total and card total ===")
    println("cash = ${Money.formatWhole(summary.cashTotal)}   card = ${Money.formatWhole(summary.cardTotal)}   (sum ${Money.formatWhole(summary.cashTotal + summary.cardTotal)})")
    for (d in orders) {
        println("  ${d.order.clientOrderId.substringAfterLast("-")}: " + d.payments.joinToString(" + ") { "${it.method} ${Money.formatWhole(it.amount)}" })
    }

    println()
    println("=== Q3  top item by units (free bakery units count as sold) ===")
    summary.items.forEach { println("  ${it.name}: ${it.units}") }
    println("TOP = ${summary.topItem!!.name} x ${summary.topItem!!.units}")

    println()
    println("=== Q4  working for O3 (Iced Tea Large x3 + Chicken Sandwich x2, DEVS10, 16:59) ===")
    val o3 = orders.first { it.order.clientOrderId.endsWith("O3") }.order.breakdown
    println(BreakdownText.render(o3))
    val vatExactPoisha = o3.discountedSubtotal * o3.vatRateBps
    println("VAT exact = ${o3.discountedSubtotal} poisha x ${o3.vatRateBps} bps / 10000 = ${vatExactPoisha / 10_000.0} poisha -> half-up -> ${o3.vat} poisha = ${bdt(o3.vat)}")
    println("payable   = ${bdt(o3.discountedSubtotal)} + ${bdt(o3.vat)} = ${bdt(o3.totalExact)} -> half-up to whole BDT -> ${Money.formatWhole(o3.payable)}")

    println()
    println("=== D6  the exact JSON that is stored with the order and POSTed (Appendix B order O3: card + cash, coupon) ===")
    run {
        val payload = orders.first { it.order.clientOrderId.endsWith("O3") }.order.payloadJson
        val pretty = kotlinx.serialization.json.Json { prettyPrint = true; prettyPrintIndent = "  " }
        println(pretty.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), pretty.parseToJsonElement(payload)))
    }

    println()
    println("=== Q6  TC-06 order + one more Brownie (20 Nov 15:30, DEVS10) ===")
    val x = Selection("latte", "large", mapOf("oat" to 1, "extra-shot" to 1, "vanilla" to 1))
    fun tc06(extra: Int) = listOf(CartLine(x, 2), CartLine(Selection("croissant"), 2), CartLine(Selection("brownie"), 2 + extra))
    val base = priceOrder(tc06(0), catalog, "DEVS10", at(2026, 11, 20, 15, 30))
    val plus = priceOrder(tc06(1), catalog, "DEVS10", at(2026, 11, 20, 15, 30))
    println("--- before (TC-06) ---")
    println(BreakdownText.render(base))
    println("--- with one more Brownie ---")
    println(BreakdownText.render(plus))
    println("P1 before = ${bdt(base.promoAmount("P1"))}   P1 after = ${bdt(plus.promoAmount("P1"))}   (bakery units 4 -> 5, floor(4/3)=1, floor(5/3)=1)")

    println()
    println("=== Q5  card payment of 1,077 BDT, second by second (real LegacyCardTerminal, real 15 s timeout) ===")
    q5Timeline()
}

private suspend fun q5Timeline() {
    val mini = Catalog(
        version = 1,
        products = listOf(Product("item", "Item", "FOOD", 107_700)),
        tax = TaxConfig("VAT", "VAT", 0),
    )
    val terminal = LegacyCardTerminal()
    val device = object : DeviceTime {
        override fun elapsedRealtimeMs() = System.nanoTime() / 1_000_000
        override fun wallClockMs() = System.currentTimeMillis()
        override fun bootId() = "demo"
    }
    val keeper = ServerTimeKeeper(device, InMemoryKeyValueStore())
    keeper.onServerTime(ZonedDateTime.of(2026, 11, 20, 15, 30, 0, 0, ZoneId.of("Asia/Dhaka")).toInstant().toEpochMilli(), device.elapsedRealtimeMs(), device.elapsedRealtimeMs())
    val store = InMemoryPosStore()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val service = CheckoutService(store, keeper, device, LegacyCardGateway(terminal), scope)

    val view = service.begin(listOf(CartLine(Selection("item"), 1)), mini, null)
    val t0 = System.nanoTime()
    fun sec() = "%5.2f s".format((System.nanoTime() - t0) / 1e9)

    println("${sec()}  cashier presses Pay by card: checkout locked, clientOrderId=${view.checkout.clientOrderId}")
    val tender = service.startCardCharge(view.checkout.id, view.checkout.payable)
    val ref = tender.cardRef!!
    println("${sec()}  tender written to the database FIRST: state=${tender.state}, cardRef=$ref   -> then charge() is called once")

    var last: TenderState? = null
    var nextTick = 1
    while (true) {
        val t = store.allTenders().first { it.id == tender.id }
        if (t.state != last) {
            println("${sec()}  database: tender state = ${t.state}  ${t.note ?: ""}")
            last = t.state
        }
        if (t.state == TenderState.APPROVED) {
            val order = store.allOrders().firstOrNull()
            println("${sec()}  order saved in the same transaction: ${order?.receiptNo} status=${order?.status} payable=${Money.formatWhole(order?.payable ?: 0)}")
            break
        }
        val s = ((System.nanoTime() - t0) / 1e9).toInt()
        if (s >= nextTick && nextTick <= 14) {
            println("${sec()}  waiting: no callback (terminal already holds the money; the app has asked nothing yet)")
            nextTick = s + 1
        }
        delay(100)
    }
    println("${sec()}  terminal.queryStatus(ref) = ${terminal.queryStatus(ref)}")
    println("${sec()}  terminal.attempts(ref)    = ${terminal.attempts(ref)}   <- number of charges that exist at the terminal")
    scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
}
