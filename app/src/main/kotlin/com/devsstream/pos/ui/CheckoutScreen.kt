package com.devsstream.pos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.devsstream.pos.domain.model.CheckoutView
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.model.TenderRecord
import com.devsstream.pos.domain.model.TenderState
import com.devsstream.pos.domain.order.BreakdownText
import com.devsstream.pos.engine.Money

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckoutScreen(vm: PosViewModel, view: CheckoutView) {
    val cp = view.checkout
    val inFlight = view.inFlightCard
    val remaining = view.remaining

    var cashText by rememberSaveable(cp.id, view.tenders.size) { mutableStateOf("") }
    var cardText by rememberSaveable(cp.id, view.tenders.size) { mutableStateOf(Money.format(remaining).removeSuffix(".00")) }
    var showBreakdown by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val imeVisible = WindowInsets.isImeVisible
    val viewportHeight by remember { derivedStateOf { listState.layoutInfo.viewportSize.height } }
    var focusedItem by remember { mutableStateOf<Int?>(null) }
    val cashItem = if (view.tenders.isNotEmpty()) 2 else 1
    val cardItem = cashItem + 1
    LaunchedEffect(imeVisible, focusedItem, viewportHeight) {
        val target = focusedItem
        if (imeVisible && target != null) listState.animateScrollToItem(target)
    }
    val amountKeyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done)
    val closeKeyboard = doneKeyboardActions()

    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Amount to pay", style = MaterialTheme.typography.labelLarge)
                    Text("${Fmt.whole(cp.payable)} BDT", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                    KeyValue("Paid so far", Fmt.money(view.confirmed))
                    KeyValue("Still due", Fmt.money(remaining), bold = true)
                    Text(
                        "Price locked ${Fmt.dateTime(cp.lockedAtEpochMs, cp.timezone)}  -  catalog v${cp.catalogVersion}  -  order ${cp.clientOrderId.take(8)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { showBreakdown = !showBreakdown }) { Text(if (showBreakdown) "Hide breakdown" else "Show breakdown") }
                    if (showBreakdown) Mono(BreakdownText.render(cp.breakdown))
                }
            }
        }

        if (view.tenders.isNotEmpty()) {
            item {
                Section("Payments on this order") {
                    view.tenders.forEach { TenderRow(vm, it) }
                }
            }
        }

        if (inFlight != null) {
            item { InFlightCard(vm, inFlight) }
        } else if (remaining > 0) {
            item {
                Section("Cash") {
                    OutlinedTextField(
                        value = cashText,
                        onValueChange = { cashText = it },
                        label = { Text("Cash received (BDT)") },
                        singleLine = true,
                        keyboardOptions = amountKeyboard,
                        keyboardActions = closeKeyboard,
                        modifier = Modifier.fillMaxWidth().onFocusChanged {
                            if (it.isFocused) focusedItem = cashItem else if (focusedItem == cashItem) focusedItem = null
                        },
                    )
                    val tendered = Money.parse(cashText)
                    val change = if (tendered != null && tendered >= remaining) tendered - remaining else null
                    if (change != null) Text("Change to give: ${Fmt.money(change)}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = { cashText = Money.format(remaining).removeSuffix(".00") }) { Text("Exact") }
                        Button(
                            onClick = { vm.payCash(view, tendered!!, partial = false) },
                            enabled = tendered != null && tendered >= remaining,
                        ) { Text("Take cash") }
                        OutlinedButton(
                            onClick = { vm.payCash(view, tendered!!, partial = true) },
                            enabled = tendered != null && tendered in 1 until remaining,
                        ) { Text("Cash part") }
                    }
                }
            }
            item {
                Section("Card") {
                    OutlinedTextField(
                        value = cardText,
                        onValueChange = { cardText = it },
                        label = { Text("Amount to charge (BDT)") },
                        singleLine = true,
                        keyboardOptions = amountKeyboard,
                        keyboardActions = closeKeyboard,
                        modifier = Modifier.fillMaxWidth().onFocusChanged {
                            if (it.isFocused) focusedItem = cardItem else if (focusedItem == cardItem) focusedItem = null
                        },
                    )
                    val amount = Money.parse(cardText)
                    val ok = amount != null && amount > 0 && amount <= remaining
                    Button(onClick = { vm.chargeCard(view, amount!!) }, enabled = ok) {
                        Text(if (amount == remaining) "Charge card" else "Charge card (part payment)")
                    }
                    Text(
                        "Split payment: charge part on the card and take the rest in cash (or the other way round).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { vm.cancelCheckout(view) },
                enabled = inFlight == null && view.tenders.none { it.state == TenderState.RECEIVED || it.state == TenderState.APPROVED },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Cancel sale (back to the order)") }
            if (view.tenders.any { it.state == TenderState.RECEIVED || it.state == TenderState.APPROVED }) {
                Text(
                    "Money is already taken: hand cash back (Void) before cancelling. An approved card payment cannot be cancelled here.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun TenderRow(vm: PosViewModel, t: TenderRecord) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("#${t.seq} ${t.method.name}  ${Fmt.money(t.amount)}", fontWeight = FontWeight.Bold)
            Text(
                t.state.name,
                color = when (t.state) {
                    TenderState.APPROVED, TenderState.RECEIVED -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                    TenderState.DECLINED -> MaterialTheme.colorScheme.error
                    TenderState.UNKNOWN -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
                fontWeight = FontWeight.Bold,
            )
        }
        if (t.method == TenderMethod.CASH) {
            Text("tendered ${Fmt.money(t.tendered ?: t.amount)}, change ${Fmt.money(t.change ?: 0)}", style = MaterialTheme.typography.bodySmall)
            if (t.state == TenderState.RECEIVED) {
                TextButton(onClick = { vm.voidCash(t.id) }) { Text("Void (hand the cash back)") }
            }
        } else {
            t.cardRef?.let { ref ->
                Text(
                    "ref ${ref.take(8)}  -  terminal charge() calls: ${vm.c.terminal.attempts(ref)}" + (t.authCode?.let { "  -  $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        t.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun InFlightCard(vm: PosViewModel, t: TenderRecord) {
    val unknown = t.state == TenderState.UNKNOWN
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (unknown) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!unknown) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Waiting for the card terminal: ${Fmt.money(t.amount)}", style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    "Do not charge again. If the terminal gives no answer within 15 seconds the app asks it for the " +
                        "status of this payment (it never charges a second time).",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text("The card result is UNKNOWN: ${Fmt.money(t.amount)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "The terminal could not confirm this payment. The customer may have been charged. " +
                        "Check the terminal / receipt slip, then choose:",
                )
                Button(onClick = { vm.checkTerminal(t.id) }, modifier = Modifier.fillMaxWidth()) { Text("Ask the terminal again") }
                Button(
                    onClick = { vm.cardWasCharged(t.id) },
                    colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFF2E7D32)),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Customer WAS charged (count as paid)") }
                OutlinedButton(onClick = { vm.cardWasNotCharged(t.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Customer was NOT charged (try again)")
                }
            }
        }
    }
}

@Composable
fun ReceiptDialog(vm: PosViewModel, order: OrderRecord) {
    val details by produceState<OrderDetails?>(null, order.id) { value = vm.c.store.orderDetails(order.id) }
    val change = details?.payments?.sumOf { it.change ?: 0L } ?: 0L

    AlertDialog(
        onDismissRequest = {},
        title = { Text("Sale saved") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text(order.receiptNo, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Saved on this device. Upload to the server happens in the background.", style = MaterialTheme.typography.bodySmall)
                }
                if (change > 0) {
                    item {
                        Text(
                            "Give change: ${Fmt.money(change)}",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                details?.let { d ->
                    items(d.payments) { p ->
                        Text(
                            "${p.method.name} ${Fmt.money(p.amount)}" +
                                (if (p.method == TenderMethod.CASH) "  (tendered ${Fmt.money(p.tendered ?: p.amount)}, change ${Fmt.money(p.change ?: 0)})" else "  ${p.authCode.orEmpty()}"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                item { Mono(BreakdownText.render(order.breakdown)) }
            }
        },
        confirmButton = { Button(onClick = vm.c::dismissReceipt) { Text("Done") } },
    )
}
