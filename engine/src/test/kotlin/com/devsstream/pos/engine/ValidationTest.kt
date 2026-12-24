package com.devsstream.pos.engine

import com.devsstream.pos.engine.Fx.check
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {
    @Test
    fun `TC-01 latte with no size is blocked - a size is required`() {
        val v = check(Selection("latte"))
        assertEquals(listOf(ViolationKind.SIZE_REQUIRED), v.map { it.kind })
        assertEquals("size", v.single().ruleId)
        assertTrue(v.single().message, v.single().message.contains("size is required", ignoreCase = true))
    }

    @Test
    fun `TC-02 americano regular with extra shot x3 is blocked - shots max 2`() {
        val v = check(Selection("americano", "regular", mapOf("extra-shot" to 3)))
        assertEquals(1, v.size)
        assertEquals(ViolationKind.GROUP_MAX, v.single().kind)
        assertEquals("shots", v.single().ruleId)
        assertTrue(v.single().message, v.single().message.contains("at most 2"))
    }

    @Test
    fun `TC-02b two shots are fine`() {
        assertTrue(check(Selection("americano", "regular", mapOf("extra-shot" to 2))).isEmpty())
    }

    @Test
    fun `TC-03 latte regular with hazelnut and no milk is blocked - R1 requires oat or almond`() {
        val v = check(Selection("latte", "regular", mapOf("hazelnut" to 1)))
        assertEquals(1, v.size)
        assertEquals(ViolationKind.RULE_REQUIRES, v.single().kind)
        assertEquals("R1", v.single().ruleId)
        assertTrue(v.single().message, v.single().message.contains("Hazelnut requires Oat or Almond"))
    }

    @Test
    fun `TC-04 almond plus caramel plus hazelnut plus vanilla reports BOTH violations`() {
        val v = check(
            Selection("latte", "large", mapOf("almond" to 1, "caramel" to 1, "hazelnut" to 1, "vanilla" to 1)),
        )
        assertEquals(2, v.size)
        val byRule = v.associateBy { it.ruleId }
        assertEquals(ViolationKind.GROUP_MAX_DISTINCT, byRule.getValue("syrup").kind)
        assertTrue(byRule.getValue("syrup").message.contains("at most 2 different"))
        assertEquals(ViolationKind.RULE_EXCLUDES, byRule.getValue("R2").kind)
        assertTrue(byRule.getValue("R2").message.contains("Almond excludes Caramel"))
    }

    @Test
    fun `valid selections X Y Z have no violations`() {
        assertTrue(check(Fx.X).isEmpty())
        assertTrue(check(Fx.Y).isEmpty())
        assertTrue(check(Fx.Z).isEmpty())
    }

    @Test
    fun `iced tea has no milk - a group only applies to products that list it`() {
        val v = check(Selection("iced-tea", "regular", mapOf("oat" to 1)))
        assertEquals(listOf(ViolationKind.OPTION_NOT_AVAILABLE), v.map { it.kind })
        assertEquals("oat", v.single().optionId)
    }

    @Test
    fun `milk max 1 counts total units - oat plus almond is blocked`() {
        val v = check(Selection("latte", "regular", mapOf("oat" to 1, "almond" to 1)))
        assertEquals(listOf("milk"), v.map { it.ruleId })
        assertEquals(ViolationKind.GROUP_MAX, v.single().kind)
    }

    @Test
    fun `syrup maxPerOption 1 blocks vanilla x2`() {
        val v = check(Selection("iced-tea", "regular", mapOf("vanilla" to 2)))
        assertEquals(1, v.size)
        assertEquals(ViolationKind.GROUP_MAX_PER_OPTION, v.single().kind)
        assertEquals("vanilla", v.single().optionId)
    }

    @Test
    fun `all violations are returned together`() {
        val v = check(Selection("latte", null, mapOf("extra-shot" to 3, "hazelnut" to 1)))
        assertEquals(
            setOf(ViolationKind.SIZE_REQUIRED, ViolationKind.GROUP_MAX, ViolationKind.RULE_REQUIRES),
            v.map { it.kind }.toSet(),
        )
    }

    @Test
    fun `a product without sizes rejects a size and an unknown size is reported`() {
        assertEquals(listOf(ViolationKind.SIZE_NOT_APPLICABLE), check(Selection("croissant", "large")).map { it.kind })
        assertEquals(listOf(ViolationKind.SIZE_UNKNOWN), check(Selection("latte", "huge")).map { it.kind })
    }

    @Test
    fun `zero quantity options are ignored and negative ones are invalid`() {
        assertTrue(check(Selection("latte", "regular", mapOf("oat" to 0, "extra-shot" to 0))).isEmpty())
        assertEquals(
            listOf(ViolationKind.INVALID_QUANTITY),
            check(Selection("latte", "regular", mapOf("extra-shot" to -1))).map { it.kind },
        )
    }

    @Test
    fun `validateLine rejects unknown product and quantity below 1`() {
        assertEquals(
            listOf(ViolationKind.UNKNOWN_PRODUCT),
            validateLine(CartLine(Selection("ghost"), 1), Fx.catalog).map { it.kind },
        )
        assertEquals(
            listOf(ViolationKind.INVALID_QUANTITY),
            validateLine(CartLine(Selection("croissant"), 0), Fx.catalog).map { it.kind },
        )
    }

    @Test
    fun `limits come from the catalog - changing the data changes the verdict`() {
        val tweaked = Fx.catalog.copy(
            modifierGroups = Fx.catalog.modifierGroups.map { if (it.id == "shots") it.copy(max = 3) else it },
        )
        val sel = Selection("americano", "regular", mapOf("extra-shot" to 3))
        assertTrue(check(sel, tweaked).isEmpty())
        assertEquals(1, check(sel, Fx.catalog).size)
    }
}
