package com.devsstream.pos.domain

import com.devsstream.pos.domain.checkout.CheckoutException
import com.devsstream.pos.domain.server.FakeServer
import com.devsstream.pos.domain.time.InMemoryKeyValueStore
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.domain.time.ServerTimeUnavailableException
import com.devsstream.pos.domain.time.TimeConfidence
import com.devsstream.pos.engine.Selection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

class ServerTimeTest {
    private fun keeperAt(device: ManualDeviceTime, server: Instant, kv: InMemoryKeyValueStore = InMemoryKeyValueStore()) =
        ServerTimeKeeper(device, kv).also { it.onServerTime(server.toEpochMilli(), device.elapsed, device.elapsed) }

    @Test
    fun `server time is unknown until the first server response`() {
        val k = ServerTimeKeeper(ManualDeviceTime(), InMemoryKeyValueStore())
        assertNull(k.now())
    }

    @Test
    fun `a sale cannot start while the server time is unknown`() = runBlocking {
        val h = Harness()
        val blank = ServerTimeKeeper(ManualDeviceTime(), InMemoryKeyValueStore())
        val service = com.devsstream.pos.domain.checkout.CheckoutService(h.store, blank, h.device, h.gateway, h.scope)
        try {
            service.begin(T.tc06Lines(), h.catalog, "DEVS10")
            fail("expected ServerTimeUnavailableException")
        } catch (_: ServerTimeUnavailableException) {
        }
        Unit
    }

    @Test
    fun `server time follows the monotonic counter and ignores the phone clock`() {
        val d = ManualDeviceTime()
        val k = keeperAt(d, T.at(2026, 11, 20, 15, 30))
        d.advance(10_000)
        assertEquals(T.at(2026, 11, 20, 15, 30, 10), k.now())

        d.wall = T.at(2026, 11, 19, 9, 0).toEpochMilli()
        assertEquals(T.at(2026, 11, 20, 15, 30, 10), k.now())
        d.elapsed += 5_000
        d.wall += 5_000
        assertEquals(T.at(2026, 11, 20, 15, 30, 15), k.now())
        assertEquals(TimeConfidence.SYNCED, k.confidence())
    }

    @Test
    fun `server time survives a process restart because the anchor is persisted`() {
        val d = ManualDeviceTime()
        val kv = InMemoryKeyValueStore()
        keeperAt(d, T.at(2026, 11, 20, 15, 30), kv)
        d.advance(60_000)
        val reborn = ServerTimeKeeper(d, kv)
        assertEquals(T.at(2026, 11, 20, 15, 31), reborn.now())
    }

    @Test
    fun `after a reboot the clock is bridged once with the wall clock and never goes backwards`() {
        val d = ManualDeviceTime()
        val kv = InMemoryKeyValueStore()
        keeperAt(d, T.at(2026, 11, 20, 15, 30), kv)

        d.boot = "boot-2"
        d.wall += 3_600_000
        d.elapsed = 12_000
        val k = ServerTimeKeeper(d, kv)
        assertEquals(T.at(2026, 11, 20, 16, 30), k.now())
        assertEquals(TimeConfidence.ESTIMATED, k.confidence())

        d.wall = T.at(2026, 1, 1, 0, 0).toEpochMilli()
        d.elapsed += 30_000
        assertEquals(T.at(2026, 11, 20, 16, 30, 30), k.now())
    }

    @Test
    fun `a clock set backwards before a reboot cannot move server time backwards`() {
        val d = ManualDeviceTime()
        val kv = InMemoryKeyValueStore()
        keeperAt(d, T.at(2026, 11, 20, 15, 30), kv)
        d.boot = "boot-2"
        d.wall = T.at(2026, 11, 19, 9, 0).toEpochMilli()
        d.elapsed = 1_000
        val now = ServerTimeKeeper(d, kv).now()!!
        assertFalse(now.isBefore(T.at(2026, 11, 20, 15, 30)))
        assertEquals(java.time.LocalDate.of(2026, 11, 20), now.atZone(T.dhaka).toLocalDate())
    }

    @Test
    fun `the next server response corrects an estimate`() {
        val d = ManualDeviceTime()
        val kv = InMemoryKeyValueStore()
        keeperAt(d, T.at(2026, 11, 20, 15, 30), kv)
        d.boot = "boot-2"
        d.elapsed = 1_000
        val k = ServerTimeKeeper(d, kv)
        k.now()
        assertEquals(TimeConfidence.ESTIMATED, k.confidence())
        k.onServerTime(T.at(2026, 11, 20, 18, 0).toEpochMilli(), 1_000, 1_000)
        assertEquals(TimeConfidence.SYNCED, k.confidence())
        assertEquals(T.at(2026, 11, 20, 18, 0), k.now())
    }

    @Test
    fun `the anchor sits at the midpoint of the request so latency is split in half`() {
        val d = ManualDeviceTime()
        val k = ServerTimeKeeper(d, InMemoryKeyValueStore())
        k.onServerTime(10_000, 1_000, 3_000)
        d.elapsed = 3_000
        assertEquals(11_000, k.now()!!.toEpochMilli())
    }

    @Test
    fun `TC-09 phone clock says 19 Nov 09-00 and the app is offline - the sale is priced and filed on 20 Nov`() = runBlocking {
        val h = Harness(serverNow = T.at(2026, 11, 20, 15, 30))
        h.device.wall = T.at(2026, 11, 19, 9, 0).toEpochMilli()
        h.server.failureMode = com.devsstream.pos.domain.server.FailureMode.ALWAYS_IO

        val v = h.begin()
        assertEquals(T.p("1094.00"), v.checkout.payable)
        assertEquals("2026-11-20", v.checkout.businessDate)

        val order = h.service.payCash(v.checkout.id, T.p("1094.00")).order!!
        assertEquals("2026-11-20", order.businessDate)
        assertEquals("T1-20261120-0001", order.receiptNo)
        h.close()
    }

    @Test
    fun `the fake server clock is 150 seconds ahead and does not follow the phone clock`() {
        val d = ManualDeviceTime()
        val server = FakeServer(
            InMemoryServerOrderStore(), InMemoryKeyValueStore(), d,
            com.devsstream.pos.domain.server.ResourceCatalogSource(), sleep = { },
        )
        assertEquals(d.wall + 150_000, server.serverNow().toEpochMilli())

        d.wall = T.at(2026, 1, 1, 0, 0).toEpochMilli()
        assertEquals(T.at(2026, 11, 20, 15, 30).toEpochMilli(), server.serverNow().toEpochMilli())

        d.advance(5_000)
        assertEquals(T.at(2026, 11, 20, 15, 30, 5).toEpochMilli(), server.serverNow().toEpochMilli())

        server.setServerTime(T.at(2026, 12, 1, 15, 30))
        assertEquals(T.at(2026, 12, 1, 15, 30), server.serverNow())
    }

    @Test
    fun `checkout refuses an empty or invalid cart`() = runBlocking {
        val h = Harness()
        try {
            h.service.begin(emptyList(), h.catalog, null)
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.EMPTY_CART, e.code)
        }
        try {
            h.service.begin(listOf(com.devsstream.pos.engine.CartLine(Selection("latte"), 1)), h.catalog, null)
            fail()
        } catch (e: CheckoutException) {
            assertEquals(CheckoutException.Code.INVALID_CART, e.code)
            assertTrue(e.message!!.contains("size", ignoreCase = true))
        }
        h.close()
    }
}
