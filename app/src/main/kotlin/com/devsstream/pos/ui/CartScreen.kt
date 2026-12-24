package com.devsstream.pos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.domain.order.BreakdownText
import com.devsstream.pos.engine.priceOrder
import com.devsstream.pos.engine.unitPriceOf
import com.devsstream.pos.engine.validateLine

@Composable
fun CartScreen(vm: PosViewModel) {
    val c = vm.c
    val cart by c.cart.state.collectAsStateWithLifecycle()
    val catalog = c.catalogRepo.catalog.collectAsStateWithLifecycle().value
    val now = rememberServerNow(c.keeper).value

    if (catalog == null) {
        Centered("Loading the catalog...")
        return
    }

    val problems = cart.lines.flatMap { l -> validateLine(l, catalog).map { it.message } }
    val coupon = cart.coupon.trim().ifEmpty { null }
    val priced = remember(cart, catalog, now?.epochSecond) {
        if (now == null || cart.lines.isEmpty() || problems.isNotEmpty()) {
            null
        } else {
            runCatching { priceOrder(cart.lines, catalog, coupon, now) }
        }
    }

    val payable = priced?.getOrNull()?.payable

    Column(Modifier.fillMaxSize().imePadding()) {
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (cart.lines.isEmpty()) {
            item { Centered("The order is empty.\nPick items on the Menu tab.") }
        }
        items(cart.lines, key = { it.selection.key() }) { line ->
            val unit = runCatching { unitPriceOf(line.selection, catalog) }.getOrNull()
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(describe(line.selection, catalog), style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Stepper(
                            line.quantity,
                            onMinus = { c.cart.setQuantity(line.selection.key(), line.quantity - 1) },
                            onPlus = { c.cart.setQuantity(line.selection.key(), line.quantity + 1) },
                        )
                        Text(
                            unit?.let { "${Fmt.money(it)} x ${line.quantity} = ${Fmt.money(it * line.quantity)}" } ?: "price unavailable",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Row {
                        TextButton(onClick = { vm.editLine(line) }) { Text("Edit") }
                        TextButton(onClick = { c.cart.setQuantity(line.selection.key(), 0) }) { Text("Remove") }
                    }
                }
            }
        }

        if (cart.lines.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = cart.coupon,
                    onValueChange = { c.cart.setCoupon(it.uppercase()) },
                    label = { Text("Coupon code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = doneKeyboardActions(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (problems.isNotEmpty()) {
            item {
                Section("Fix these before checkout") {
                    problems.distinct().forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
                }
            }
        }

        if (cart.lines.isNotEmpty() && now == null) {
            item {
                Section("Server time not known yet") {
                    Text("Prices (happy hour, coupon expiry) depend on the server clock. Connect once so it can be read.")
                }
            }
        }

        priced?.let { result ->
            item {
                result.fold(
                    onSuccess = { b ->
                        Section("Price breakdown (server time ${Fmt.dateTime(now!!.toEpochMilli(), catalog.timezone)})") {
                            Mono(BreakdownText.render(b))
                        }
                    },
                    onFailure = { e -> Text("Cannot price: ${e.message}", color = MaterialTheme.colorScheme.error) },
                )
            }
        }
    }

    if (cart.lines.isNotEmpty()) {
        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = vm::beginCheckout,
                enabled = payable != null && payable > 0 && problems.isEmpty(),
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            ) { Text(if (payable != null) "Checkout   ${Fmt.whole(payable)} BDT" else "Checkout") }
        }
    }
    }
}
