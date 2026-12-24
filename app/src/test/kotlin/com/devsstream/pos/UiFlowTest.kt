package com.devsstream.pos

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.server.FailureMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class UiFlowTest {
    @get:Rule
    val rule: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity> = createAndroidComposeRule<MainActivity>()

    private fun waitForText(text: String, substring: Boolean = false, ms: Long = 40_000) {
        try {
            rule.waitUntil(ms) { rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val dump = runCatching { rule.onRoot().printToString(maxDepth = 14) }.getOrElse { "(no single root: ${it.message})" }
            throw AssertionError("Timed out waiting for text '$text'. Screen:\n$dump", e)
        }
    }

    @Test
    fun customise_checkout_rotate_pay_cash_and_see_the_order() {
        val container = ApplicationProvider.getApplicationContext<PosApp>().container
        container.server.failureMode = FailureMode.NONE

        waitForText("Latte")
        rule.onNodeWithText("Latte").performClick()

        waitForText("Add to order")
        rule.onNodeWithText("Add to order").assertIsNotEnabled()
        waitForText("A size is required", substring = true)
        rule.onNodeWithText("Large").performClick()
        rule.onNodeWithText("Add to order").assertIsEnabled()
        rule.onNodeWithText("Add to order").performClick()
        waitForText("Latte added to the order")

        rule.onNodeWithText("Order").performClick()
        waitForText("Checkout", substring = true)
        rule.onNodeWithText("Checkout", substring = true).assertIsEnabled()
        rule.onNodeWithText("Checkout", substring = true).performClick()
        waitForText("Amount to pay")

        rule.activityRule.scenario.recreate()
        waitForText("Amount to pay")

        rule.onNodeWithText("Cash received (BDT)").performTextInput("2000")
        rule.onNodeWithText("Take cash").performClick()
        waitForText("Sale saved")
        rule.onNodeWithText("Done").performClick()

        rule.onNodeWithText("Orders").performClick()
        waitForText("T1-", substring = true)
        val orders = container.orders.value
        assertEquals(1, orders.size)
        assertTrue(orders.single().status != OrderStatus.FAILED)
        assertTrue(orders.single().receiptNo.startsWith("T1-"))
    }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        try {
            rule.waitUntil(ms, cond)
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val dump = runCatching { rule.onRoot().printToString(maxDepth = 14) }.getOrElse { "(no single root: ${it.message})" }
            throw AssertionError("Timed out waiting for: $what. Screen:\n$dump", e)
        }
    }

    @Test
    fun split_payment_part_cash_then_card_through_the_screens() {
        val container = ApplicationProvider.getApplicationContext<PosApp>().container
        container.server.failureMode = FailureMode.NONE

        waitForText("Bakery")
        rule.onNodeWithText("Bakery").performClick()
        waitForText("Croissant")
        rule.onNodeWithText("Croissant").performClick()
        waitForText("Add to order")
        rule.onNodeWithText("Add to order").assertIsEnabled()
        rule.onNodeWithText("Add to order").performClick()

        rule.onNodeWithText("Order").performClick()
        waitForText("Checkout", substring = true)
        rule.onNodeWithText("Checkout", substring = true).performClick()
        waitForText("Amount to pay")

        rule.onNodeWithText("Cash received (BDT)").performTextInput("50")
        rule.onNodeWithText("Cash part").performClick()
        waitFor("the cash tender to be stored") { container.openCheckout.value?.tenders?.size == 1 }
        assertTrue("nothing is saved until the whole amount is covered", container.orders.value.isEmpty())

        waitForText("Charge card")
        rule.onNodeWithText("Charge card").performClick()
        waitFor("the card tender to be stored") { container.openCheckout.value?.tenders?.any { it.cardRef != null } == true }
        val ref = container.openCheckout.value!!.tenders.first { it.cardRef != null }.cardRef!!

        waitForText("Sale saved")
        val order = container.orders.value.single()
        val details = runBlocking { container.store.orderDetails(order.id) }!!
        assertEquals(listOf("CASH", "CARD"), details.payments.map { it.method.name })
        assertEquals(order.payable, details.payments.sumOf { it.amount })
        assertEquals("the card was charged exactly once", 1, container.terminal.attempts(ref))
        rule.onNodeWithText("Done").performClick()
    }
}
