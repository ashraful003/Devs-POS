package com.devsstream.pos.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.model.OrderRecord
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.model.TenderMethod
import com.devsstream.pos.domain.order.BreakdownText

@Composable
fun OrdersScreen(vm: PosViewModel) {
    var showBoard by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(selected = !showBoard, onClick = { showBoard = false }, label = { Text("My orders") })
            FilterChip(selected = showBoard, onClick = { showBoard = true }, label = { Text("Live board") })
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = vm::syncNow) { Text("Sync now") }
            }
        }
        if (showBoard) BoardList(vm) else OrderList(vm, onOpen = { openId = it })
    }

    openId?.let { id -> OrderDetailDialog(vm, id, onClose = { openId = null }) }
}

@Composable
private fun OrderList(vm: PosViewModel, onOpen: (Long) -> Unit) {
    val orders by vm.c.orders.collectAsStateWithLifecycle()
    val zone = vm.c.catalogRepo.catalog.collectAsStateWithLifecycle().value?.timezone ?: "Asia/Dhaka"
    val real = orders.filter { !it.isSeed }
    val seeds = orders.size - real.size

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val unsynced = orders.count { it.status != OrderStatus.SYNCED }
        item {
            Text(
                "${orders.size} orders, $unsynced not uploaded yet" + if (seeds > 0) "  ($seeds are Appendix B seed orders)" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (orders.isEmpty()) item { Centered("No orders yet.") }
        items(orders, key = { it.id }) { o ->
            Card(Modifier.fillMaxWidth().clickable { onOpen(o.id) }) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(o.receiptNo, fontWeight = FontWeight.Bold)
                        Text(o.status.name, color = statusColor(o.status), fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(Fmt.dateTime(o.createdAtServerMs, zone), style = MaterialTheme.typography.bodySmall)
                        Text("${Fmt.whole(o.payable)} BDT", fontWeight = FontWeight.Bold)
                    }
                    val syncInfo = buildString {
                        when (o.status) {
                            OrderStatus.SYNCED -> append("server ${o.serverOrderNo}" + if (o.serverDuplicate == true) " (server already had it)" else "")
                            else -> append("upload attempts: ${o.syncAttempts}")
                        }
                    }
                    Text(syncInfo, style = MaterialTheme.typography.bodySmall)
                    o.lastError?.let { Text("last error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    if (o.status == OrderStatus.FAILED) {
                        Text(
                            "Failed after ${o.syncAttempts} attempts. The sale is safe on this device.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = { vm.retry(o.id) }) { Text("Retry") }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardList(vm: PosViewModel) {
    val board by vm.c.board.collectAsStateWithLifecycle()
    val orders by vm.c.orders.collectAsStateWithLifecycle()
    val zone = vm.c.catalogRepo.catalog.collectAsStateWithLifecycle().value?.timezone ?: "Asia/Dhaka"
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                "Orders as the server receives them (a fake WebSocket Flow). Newest first.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (board.isEmpty()) item { Centered("Nothing received since the app started.") }
        items(board) { e ->
            val local = orders.firstOrNull { it.clientOrderId == e.clientOrderId }
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text(e.serverOrderNo, fontWeight = FontWeight.Bold)
                        Text(local?.receiptNo ?: e.clientOrderId.take(8), style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (e.duplicate) "DUPLICATE (ignored)" else "NEW", color = if (e.duplicate) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                        Text(Fmt.time(e.atServerMs, zone), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderDetailDialog(vm: PosViewModel, id: Long, onClose: () -> Unit) {
    val details by produceState<OrderDetails?>(null, id) { value = vm.c.store.orderDetails(id) }
    val d = details
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(d?.order?.receiptNo ?: "Order") },
        text = {
            if (d == null) {
                Text("Loading...")
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { OrderMeta(d.order) }
                    items(d.payments) { p ->
                        Text(
                            "${p.method.name} ${Fmt.money(p.amount)}" +
                                (if (p.method == TenderMethod.CASH) "  (tendered ${Fmt.money(p.tendered ?: p.amount)}, change ${Fmt.money(p.change ?: 0)})" else "  ${p.authCode.orEmpty()}"),
                        )
                    }
                    item { Mono(BreakdownText.render(d.order.breakdown)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun OrderMeta(o: OrderRecord) {
    Column {
        Text("${o.status.name}  -  catalog v${o.catalogVersion}  -  business day ${o.businessDate}", style = MaterialTheme.typography.bodySmall)
        Text("client order id ${o.clientOrderId}", style = MaterialTheme.typography.bodySmall)
        o.serverOrderNo?.let { Text("server order no $it", style = MaterialTheme.typography.bodySmall) }
    }
}
