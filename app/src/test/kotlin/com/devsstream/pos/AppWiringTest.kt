package com.devsstream.pos

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.server.FailureMode
import com.devsstream.pos.engine.Selection
import com.devsstream.pos.worker.SyncWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppWiringTest {
    @Test
    fun app_starts_sells_and_the_worker_uploads() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<PosApp>()
        val c = app.container
        c.server.failureMode = FailureMode.NONE

        withTimeout(30_000) { while (c.catalogRepo.catalog.value == null || c.keeper.now() == null) delay(100) }
        val catalog = c.catalogRepo.catalog.value!!
        assertEquals(1, catalog.version)

        c.cart.add(Selection("croissant"), 1)
        c.checkout.begin(c.cart.state.value.lines, catalog, null)
        c.cart.clear()
        val view = c.openCheckout.first { it != null }!!
        val outcome = c.checkout.payCash(view.checkout.id, view.checkout.payable, partial = false)
        assertNotNull(outcome.order)
        assertNotNull("the receipt dialog is driven by this", c.justCompleted.value)
        assertTrue("the cart was emptied by the sale", c.cart.state.value.lines.isEmpty())

        val worker = TestListenableWorkerBuilder<SyncWorker>(app).build()
        val result = worker.doWork()
        assertTrue("worker result was $result", result is ListenableWorker.Result.Success)

        val order = c.orders.first { list -> list.any { it.status == OrderStatus.SYNCED } }.first()
        assertEquals(OrderStatus.SYNCED, order.status)
        assertEquals(1, c.server.serverOrderCount())
        assertEquals(c.server.serverOrders().single().serverOrderNo, order.serverOrderNo)
    }
}
