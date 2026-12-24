package com.devsstream.pos.engine

import kotlinx.serialization.Serializable

enum class ViolationKind {
    UNKNOWN_PRODUCT,
    SIZE_REQUIRED,
    SIZE_UNKNOWN,
    SIZE_NOT_APPLICABLE,
    OPTION_NOT_AVAILABLE,
    INVALID_QUANTITY,
    GROUP_MAX,
    GROUP_MAX_DISTINCT,
    GROUP_MAX_PER_OPTION,
    RULE_REQUIRES,
    RULE_EXCLUDES,
}

@Serializable
data class Violation(
    val kind: ViolationKind,
    val ruleId: String,
    val message: String,
    val groupId: String? = null,
    val optionId: String? = null,
)

fun validate(selection: Selection, product: Product, catalog: Catalog): List<Violation> {
    val out = mutableListOf<Violation>()

    if (selection.productId != product.id) {
        out += Violation(
            ViolationKind.UNKNOWN_PRODUCT, "product",
            "Selection is for '${selection.productId}', not '${product.id}'",
        )
        return out
    }

    if (product.sizes.isNotEmpty()) {
        val sizeId = selection.sizeId
        if (sizeId == null) {
            out += Violation(ViolationKind.SIZE_REQUIRED, "size", "A size is required for ${product.name}")
        } else if (product.sizes.none { it.id == sizeId }) {
            out += Violation(ViolationKind.SIZE_UNKNOWN, "size", "Size '$sizeId' does not exist for ${product.name}")
        }
    } else if (selection.sizeId != null) {
        out += Violation(ViolationKind.SIZE_NOT_APPLICABLE, "size", "${product.name} has no sizes")
    }

    val chosen: Map<String, Int> = selection.options.filterValues { it != 0 }

    chosen.filterValues { it < 0 }.forEach { (optionId, _) ->
        out += Violation(
            ViolationKind.INVALID_QUANTITY, "quantity",
            "Invalid quantity for ${optionName(catalog, optionId)}", optionId = optionId,
        )
    }
    val positive: Map<String, Int> = chosen.filterValues { it > 0 }

    val groups = product.modifierGroupIds.mapNotNull { catalog.group(it) }
    val offered = groups.flatMap { g -> g.options.map { it.id } }.toSet()

    positive.keys.filterNot { it in offered }.forEach { optionId ->
        out += Violation(
            ViolationKind.OPTION_NOT_AVAILABLE, "options",
            "${optionName(catalog, optionId)} is not available for ${product.name}", optionId = optionId,
        )
    }

    for (group in groups) {
        val picked = group.options.mapNotNull { o -> positive[o.id]?.let { o to it } }
        val total = picked.sumOf { it.second }
        val distinct = picked.size

        group.max?.let { limit ->
            if (total > limit) {
                out += Violation(
                    ViolationKind.GROUP_MAX, group.id,
                    "${group.name}: at most $limit in total (you have $total)", groupId = group.id,
                )
            }
        }
        group.maxDistinct?.let { limit ->
            if (distinct > limit) {
                out += Violation(
                    ViolationKind.GROUP_MAX_DISTINCT, group.id,
                    "${group.name}: at most $limit different options (you have $distinct)", groupId = group.id,
                )
            }
        }
        group.maxPerOption?.let { limit ->
            picked.filter { it.second > limit }.forEach { (option, qty) ->
                out += Violation(
                    ViolationKind.GROUP_MAX_PER_OPTION, group.id,
                    "${group.name}: ${option.name} at most $limit per item (you have $qty)",
                    groupId = group.id, optionId = option.id,
                )
            }
        }
    }

    for (rule in catalog.rules) {
        if ((positive[rule.optionId] ?: 0) <= 0) continue
        val x = optionName(catalog, rule.optionId)
        when (rule.type) {
            RuleType.REQUIRES -> {
                if (rule.optionIds.none { (positive[it] ?: 0) > 0 }) {
                    val needed = rule.optionIds.joinToString(" or ") { optionName(catalog, it) }
                    out += Violation(
                        ViolationKind.RULE_REQUIRES, rule.id,
                        rule.message ?: "$x requires $needed (${rule.id})", optionId = rule.optionId,
                    )
                }
            }
            RuleType.EXCLUDES -> {
                val clashes = rule.optionIds.filter { (positive[it] ?: 0) > 0 }
                if (clashes.isNotEmpty()) {
                    val names = clashes.joinToString(" and ") { optionName(catalog, it) }
                    out += Violation(
                        ViolationKind.RULE_EXCLUDES, rule.id,
                        rule.message ?: "$x excludes $names (${rule.id})", optionId = rule.optionId,
                    )
                }
            }
        }
    }
    return out
}

fun validateLine(line: CartLine, catalog: Catalog): List<Violation> {
    val product = catalog.product(line.selection.productId)
        ?: return listOf(
            Violation(ViolationKind.UNKNOWN_PRODUCT, "product", "Product '${line.selection.productId}' is not in the catalog"),
        )
    val out = mutableListOf<Violation>()
    if (line.quantity < 1) {
        out += Violation(ViolationKind.INVALID_QUANTITY, "quantity", "Quantity must be at least 1")
    }
    out += validate(line.selection, product, catalog)
    return out
}

private fun optionName(catalog: Catalog, optionId: String): String = catalog.option(optionId)?.name ?: optionId
