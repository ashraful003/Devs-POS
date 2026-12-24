package com.devsstream.pos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.domain.model.OrderStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun PosRoot(vm: PosViewModel) {
    MaterialTheme(colorScheme = lightColorScheme()) {
        Content(vm)
    }
}

@Composable
private fun Content(vm: PosViewModel) {
    val c = vm.c
    val tab by vm.tab.collectAsStateWithLifecycle()
    val open by c.openCheckout.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val completed by c.justCompleted.collectAsStateWithLifecycle()

    var banner by remember { mutableStateOf<UiMessage?>(null) }
    LaunchedEffect(Unit) {
        vm.messages.collect { m ->
            banner = m
            launch {
                delay(if (m.long) 7_000 else 2_500)
                if (banner === m) banner = null
            }
        }
    }

    Scaffold(
        topBar = { StatusHeader(vm, banner) },
        bottomBar = {
            if (open == null) {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { vm.goTo(t) },
                            icon = {},
                            label = { Text(t.title) },
                            alwaysShowLabel = true,
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            val openView = open
            if (openView != null) {
                CheckoutScreen(vm, openView)
            } else {
                when (tab) {
                    Tab.MENU -> MenuScreen(vm)
                    Tab.CART -> CartScreen(vm)
                    Tab.ORDERS -> OrdersScreen(vm)
                    Tab.SUMMARY -> SummaryScreen(vm)
                    Tab.DEV -> DevScreen(vm)
                }
            }
        }
    }

    if (open == null) draft?.let { CustomizerDialog(vm, it) }
    completed?.let { ReceiptDialog(vm, it) }
}

@Composable
private fun StatusHeader(vm: PosViewModel, banner: UiMessage?) {
    val c = vm.c
    val catalog = c.catalogRepo.catalog.collectAsStateWithLifecycle().value
    val orders by c.orders.collectAsStateWithLifecycle()
    val now = rememberServerNow(c.keeper).value
    val zone = catalog?.timezone ?: "Asia/Dhaka"
    val unsynced = orders.count { it.status != OrderStatus.SYNCED }
    val failed = orders.count { it.status == OrderStatus.FAILED }

    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Devs POS", fontWeight = FontWeight.Bold)
                Text(
                    now?.let { Fmt.dateTime(it.toEpochMilli(), zone) } ?: "server time unknown",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (banner != null) {
                Text(
                    banner.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (banner.long) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                )
            } else {
                Text(
                    "server clock ($zone)  -  catalog " + (catalog?.let { "v${it.version}" } ?: "loading") +
                        "  -  to upload: $unsynced" + if (failed > 0) "  ($failed FAILED)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}
