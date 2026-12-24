package com.devsstream.pos.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.engine.ModifierGroup
import com.devsstream.pos.engine.Product
import com.devsstream.pos.engine.unitPriceOf
import com.devsstream.pos.engine.validate

@Composable
fun MenuScreen(vm: PosViewModel) {
    val catalog = vm.c.catalogRepo.catalog.collectAsStateWithLifecycle().value
    if (catalog == null) {
        Centered("Loading the catalog...\nThe app keeps retrying; once it has been loaded it also works offline.")
        return
    }
    val categories = catalog.products.map { it.category }.distinct()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val current = selected?.takeIf { it in categories } ?: categories.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(categories) { cat ->
                FilterChip(selected = cat == current, onClick = { selected = cat }, label = { Text(Fmt.category(cat)) })
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(catalog.products.filter { it.category == current }, key = { it.id }) { p ->
                Card(Modifier.fillMaxWidth().clickable { vm.startDraft(p.id) }) {
                    Row(
                        Modifier.padding(16.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            if (p.sizes.isNotEmpty()) {
                                Text(
                                    "Sizes: " + p.sizes.joinToString { it.name },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Text(
                            (if (p.sizes.isNotEmpty()) "from " else "") + Fmt.money(p.basePrice),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CustomizerDialog(vm: PosViewModel, draft: Draft) {
    val catalog = vm.c.catalogRepo.catalog.collectAsStateWithLifecycle().value ?: return
    val product = catalog.products.firstOrNull { it.id == draft.productId }
    if (product == null) {
        LaunchedEffect(draft.productId) { vm.cancelDraft() }
        return
    }
    val selection = draft.selection()
    val violations = validate(selection, product, catalog)
    val unit = runCatching { unitPriceOf(selection, catalog) }.getOrNull()

    Dialog(onDismissRequest = vm::cancelDraft, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(product.name, style = MaterialTheme.typography.headlineSmall)
                        Text("Base ${Fmt.money(product.basePrice)}", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = vm::cancelDraft) { Text("Close") }
                }
                HorizontalDivider()

                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (product.sizes.isNotEmpty()) {
                        item { SizePicker(product, draft, vm) }
                    }
                    items(product.modifierGroupIds.mapNotNull { id -> catalog.modifierGroups.firstOrNull { it.id == id } }, key = { it.id }) { g ->
                        GroupPicker(g, draft, vm)
                    }
                }

                HorizontalDivider()
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (violations.isEmpty()) {
                        Text("All rules satisfied", color = MaterialTheme.colorScheme.primary)
                    } else {
                        violations.forEach {
                            Text(
                                "• ${it.message}  [${it.ruleId}]",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Stepper(draft.quantity, onMinus = { vm.bumpDraftQuantity(-1) }, onPlus = { vm.bumpDraftQuantity(1) })
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Unit ${unit?.let { Fmt.money(it) } ?: "-"}", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Line ${unit?.let { Fmt.money(it * draft.quantity) } ?: "-"}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Button(
                        onClick = vm::commitDraft,
                        enabled = violations.isEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (draft.editingKey != null) "Update order line" else "Add to order") }
                }
            }
        }
    }
}

@Composable
private fun SizePicker(product: Product, draft: Draft, vm: PosViewModel) {
    Section("Size (choose one)") {
        product.sizes.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clickable { vm.setSize(s.id) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = draft.sizeId == s.id, onClick = { vm.setSize(s.id) })
                Text(s.name, Modifier.weight(1f))
                Text(if (s.price == 0L) "" else "+" + Fmt.money(s.price))
            }
        }
    }
}

@Composable
private fun GroupPicker(group: ModifierGroup, draft: Draft, vm: PosViewModel) {
    val limits = listOfNotNull(
        group.max?.let { "max $it in total" },
        group.maxDistinct?.let { "max $it different" },
        group.maxPerOption?.let { "max $it of each" },
    )
    Section(group.name + if (limits.isEmpty()) "" else "  (" + limits.joinToString(", ") + ")") {
        group.options.forEach { o ->
            val qty = draft.options[o.id] ?: 0
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(o.name)
                    Text("+" + Fmt.money(o.price), style = MaterialTheme.typography.bodySmall)
                }
                Stepper(qty, onMinus = { vm.bumpOption(o.id, -1) }, onPlus = { vm.bumpOption(o.id, 1) })
            }
        }
    }
}

@Composable
fun Stepper(value: Int, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = onMinus, enabled = minusEnabled, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("-") }
        Text(value.toString(), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleMedium)
        FilledTonalButton(onClick = onPlus, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("+") }
    }
}
