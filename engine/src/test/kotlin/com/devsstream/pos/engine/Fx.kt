package com.devsstream.pos.engine

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

object Fx {
    val dhaka: ZoneId = ZoneId.of("Asia/Dhaka")

    val catalog: Catalog by lazy { load("/fakeserver/catalog_v1.json") }
    val catalogV2: Catalog by lazy { load("/fakeserver/catalog_v2.json") }

    private fun load(path: String): Catalog {
        val text = Fx::class.java.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }
        return PosJson.decodeFromString(Catalog.serializer(), text)
    }

    fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0, nano: Int = 0): Instant =
        ZonedDateTime.of(year, month, day, hour, minute, second, nano, dhaka).toInstant()

    fun p(text: String): Long = Money.parse(text) ?: error("bad amount $text")

    val X = Selection("latte", "large", mapOf("oat" to 1, "extra-shot" to 1, "vanilla" to 1))
    val Y = Selection("americano", "regular", mapOf("extra-shot" to 2, "caramel" to 1))
    val Z = Selection("iced-tea", "large", mapOf("vanilla" to 1))

    fun tc06Lines(extraBrownies: Int = 0) = listOf(
        CartLine(X, 2),
        CartLine(Selection("croissant"), 2),
        CartLine(Selection("brownie"), 2 + extraBrownies),
    )

    fun check(sel: Selection, cat: Catalog = catalog): List<Violation> =
        validate(sel, cat.product(sel.productId)!!, cat)
}
