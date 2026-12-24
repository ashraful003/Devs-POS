package com.devsstream.pos.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.devsstream.pos.AppContainer
import com.devsstream.pos.domain.checkout.CheckoutException
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.sync.SyncOutcome
import com.devsstream.pos.domain.time.ServerTimeUnavailableException
import com.devsstream.pos.engine.CartLine
import com.devsstream.pos.engine.Money
import com.devsstream.pos.engine.Selection
import com.devsstream.pos.engine.validate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class Tab(val title: String) { MENU("Menu"), CART("Order"), ORDERS("Orders"), SUMMARY("Summary"), DEV("Dev") }

data class UiMessage(val text: String, val long: Boolean = false)

data class Draft(
    val productId: String,
    val sizeId: String? = null,
    val options: Map<String, Int> = emptyMap(),
    val quantity: Int = 1,
    val editingKey: String? = null,
) {
    fun selection() = Selection(productId, sizeId, options.filterValues { it > 0 })
}

class PosViewModel(val c: AppContainer) : ViewModel() {
    val tab = MutableStateFlow(Tab.MENU)
    val draft = MutableStateFlow<Draft?>(null)
    val summaryDate = MutableStateFlow<String?>(null)
    val messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 16)

    fun say(text: String, long: Boolean = false) {
        messages.tryEmit(UiMessage(text, long))
    }

    fun goTo(t: Tab) {
        tab.value = t
    }

    private fun act(block: suspend () -> Unit): Job = c.scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: CheckoutException) {
            say(e.message ?: e.code.name, long = true)
        } catch (e: ServerTimeUnavailableException) {
            say(e.message ?: "Server time is not known yet", long = true)
        } catch (e: Exception) {
            say("Error: ${e.message ?: e.javaClass.simpleName}", long = true)
        }
    }

    fun startDraft(productId: String) {
        draft.value = Draft(productId)
    }

    fun editLine(line: CartLine) {
        draft.value = Draft(
            line.selection.productId, line.selection.sizeId, line.selection.options,
            line.quantity, editingKey = line.selection.key(),
        )
    }

    fun cancelDraft() {
        draft.value = null
    }

    fun setSize(sizeId: String) = draft.update { it.copy(sizeId = sizeId) }

    fun bumpOption(optionId: String, delta: Int) = draft.update { d ->
        val next = ((d.options[optionId] ?: 0) + delta).coerceAtLeast(0)
        d.copy(options = if (next == 0) d.options - optionId else d.options + (optionId to next))
    }

    fun bumpDraftQuantity(delta: Int) = draft.update { it.copy(quantity = (it.quantity + delta).coerceIn(1, 99)) }

    fun commitDraft() {
        val d = draft.value ?: return
        val catalog = c.catalogRepo.catalog.value ?: return
        val product = catalog.products.firstOrNull { it.id == d.productId } ?: return
        if (validate(d.selection(), product, catalog).isNotEmpty()) return
        if (d.editingKey != null) c.cart.replace(d.editingKey, d.selection(), d.quantity) else c.cart.add(d.selection(), d.quantity)
        draft.value = null
        say("${product.name} added to the order")
    }

    private inline fun MutableStateFlow<Draft?>.update(f: (Draft) -> Draft) {
        val cur = value ?: return
        value = f(cur)
    }

    fun beginCheckout() = act {
        val catalog = c.catalogRepo.catalog.value ?: throw IllegalStateException("The catalog is not loaded yet")
        val cart = c.cart.state.value
        c.checkout.begin(cart.lines, catalog, cart.coupon.trim().ifEmpty { null })
        c.cart.clear()
    }

    fun payCash(view: CheckoutView, tendered: Long, partial: Boolean) = act {
        val outcome = c.checkout.payCash(view.checkout.id, tendered, partial)
        if (outcome.order == null) say("Cash ${Money.format(outcome.applied)} taken. ${Money.format(view.remaining - outcome.applied)} still due")
    }

    fun voidCash(tenderId: Long) = act { c.checkout.voidCash(tenderId) }

    fun chargeCard(view: CheckoutView, amount: Long) = act { c.checkout.startCardCharge(view.checkout.id, amount) }

    fun checkTerminal(tenderId: Long) = act { c.checkout.checkTerminal(tenderId) }

    fun cardWasCharged(tenderId: Long) = act { c.checkout.cashierConfirmsCharged(tenderId) }

    fun cardWasNotCharged(tenderId: Long) = act { c.checkout.cashierConfirmsNotCharged(tenderId) }

    fun cancelCheckout(view: CheckoutView) = act {
        c.checkout.cancel(view.checkout.id)
        val lines = view.checkout.breakdown.lines.map { l ->
            CartLine(Selection(l.productId, l.sizeId, l.options.associate { it.optionId to it.quantity }), l.quantity)
        }
        c.cart.restore(lines, view.checkout.couponCode.orEmpty())
        tab.value = Tab.CART
    }

    fun syncNow() = act {
        when (c.sync.runPending()) {
            SyncOutcome.IDLE -> say("Nothing left to upload")
            SyncOutcome.RETRY_LATER -> say("An upload attempt failed. WorkManager will try again with back-off")
        }
        c.kickSync()
    }

    fun retry(orderId: Long) = act {
        c.sync.retry(orderId)
        c.kickSync()
    }

    fun loadSeed() = act {
        val spec = c.seed.loadSpec()
        val source = com.devsstream.pos.domain.server.ResourceCatalogSource()
        val catalog = source.load(source.versions().first())
        val r = c.seed.load(spec, catalog)
        summaryDate.value = spec.businessDate
        say("Seed orders: ${r.inserted} added, ${r.alreadyThere} already there" + if (r.problems.isEmpty()) "" else ", problems: ${r.problems}")
    }
}

class PosViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = PosViewModel(container) as T
}
