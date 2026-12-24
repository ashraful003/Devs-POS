package com.devsstream.pos.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val PosJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = false
}

@Serializable
data class Catalog(
    val version: Int,
    val timezone: String = "Asia/Dhaka",
    val currency: String = "BDT",
    val products: List<Product>,
    val modifierGroups: List<ModifierGroup> = emptyList(),
    val rules: List<OptionRule> = emptyList(),
    val promotions: Promotions = Promotions(),
    val tax: TaxConfig = TaxConfig(),
) {
    fun product(id: String): Product? = products.firstOrNull { it.id == id }
    fun group(id: String): ModifierGroup? = modifierGroups.firstOrNull { it.id == id }
    fun option(id: String): ModOption? = modifierGroups.firstNotNullOfOrNull { g -> g.options.firstOrNull { it.id == id } }
    fun categories(): List<String> = products.map { it.category }.distinct()
}

@Serializable
data class Product(
    val id: String,
    val name: String,
    val category: String,
    val basePrice: Long,
    val sizes: List<Size> = emptyList(),
    val modifierGroupIds: List<String> = emptyList(),
)

@Serializable
data class Size(val id: String, val name: String, val price: Long = 0)

@Serializable
data class ModifierGroup(
    val id: String,
    val name: String,
    val max: Int? = null,
    val maxDistinct: Int? = null,
    val maxPerOption: Int? = null,
    val options: List<ModOption>,
)

@Serializable
data class ModOption(val id: String, val name: String, val price: Long)

enum class RuleType {
    REQUIRES,

    EXCLUDES,
}

@Serializable
data class OptionRule(
    val id: String,
    val type: RuleType,
    val optionId: String,
    val optionIds: List<String>,
    val message: String? = null,
)

@Serializable
data class TaxConfig(
    val id: String = "VAT",
    val name: String = "VAT",
    val rateBps: Long = 0,
)

@Serializable
data class BundlePromotion(
    val id: String,
    val name: String,
    val category: String,
    val buy: Int,
    val free: Int,
)

@Serializable
data class TimedDiscount(
    val id: String,
    val name: String,
    val category: String,
    val percentBps: Long,
    val startTime: String,
    val endTime: String,
)

enum class OrderDiscountKind {
    THRESHOLD_FIXED,

    COUPON_PERCENT,
}

@Serializable
data class OrderDiscount(
    val id: String,
    val name: String,
    val kind: OrderDiscountKind,
    val tieBreakRank: Int = 100,
    val minSubtotal: Long? = null,
    val amountOff: Long? = null,
    val code: String? = null,
    val percentBps: Long? = null,
    val cap: Long? = null,
    val validFrom: String? = null,
    val validUntil: String? = null,
)

@Serializable
data class Promotions(
    val bundles: List<BundlePromotion> = emptyList(),
    val timedDiscounts: List<TimedDiscount> = emptyList(),
    val orderDiscounts: List<OrderDiscount> = emptyList(),
)
