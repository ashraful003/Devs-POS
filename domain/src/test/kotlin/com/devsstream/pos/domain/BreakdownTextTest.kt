package com.devsstream.pos.domain

import com.devsstream.pos.domain.order.BreakdownText
import com.devsstream.pos.engine.priceOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BreakdownTextTest {
    private val catalog = T.catalogV1

    private fun receipt(code: String?, at: java.time.Instant) =
        BreakdownText.render(priceOrder(T.tc06Lines(), catalog, code, at))

    @Test
    fun `an expired coupon is explained in words`() {
        val text = receipt("DEVS10", T.at(2026, 12, 1, 15, 30))
        assertTrue(text, text.contains("coupon DEVS10: expired"))
        assertFalse(text, text.contains("EXPIRED"))
    }

    @Test
    fun `an unknown coupon is explained in words`() {
        val text = receipt("NOPE", T.at(2026, 11, 20, 15, 30))
        assertTrue(text, text.contains("coupon NOPE: not a known code"))
        assertFalse(text, text.contains("UNKNOWN_CODE"))
    }

    @Test
    fun `an applied coupon and no coupon print no coupon note`() {
        assertFalse(receipt("DEVS10", T.at(2026, 11, 20, 15, 30)).contains("coupon DEVS10:"))
        assertFalse(receipt(null, T.at(2026, 11, 20, 15, 30)).contains("coupon"))
    }

    @Test
    fun `the VAT label is built with integers and its amount lines up with the other amounts`() {
        val lines = receipt("DEVS10", T.at(2026, 11, 20, 15, 30)).lines()
        val vat = lines.single { it.startsWith("VAT ") }
        assertTrue(vat, vat.startsWith("VAT 5%"))
        assertEquals("52.11", vat.substring(28).trim())
        assertEquals(lines.single { it.startsWith("Subtotal") }.indexOfFirst { it.isDigit() }, vat.indexOf("52.11"))
    }
}
