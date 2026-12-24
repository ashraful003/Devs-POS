package com.devsstream.pos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.domain.model.OrderDetails
import com.devsstream.pos.domain.summary.SalesSummary
import com.devsstream.pos.domain.summary.summarize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.ZoneId

@Composable
fun SummaryScreen(vm: PosViewModel) {
    val c = vm.c
    val dates by c.store.observeBusinessDates().collectAsStateWithLifecycle(emptyList())
    val picked by vm.summaryDate.collectAsStateWithLifecycle()
    val catalog = c.catalogRepo.catalog.collectAsStateWithLifecycle().value
    val zone = catalog?.timezone ?: "Asia/Dhaka"
    val now = rememberServerNow(c.keeper).value
    val today = now?.atZone(ZoneId.of(zone))?.toLocalDate()?.toString()

    val date = picked ?: today ?: dates.firstOrNull()
    val summaryFlow: Flow<SalesSummary?> = remember(date) {
        if (date == null) flowOf(null) else c.store.observeDay(date).map<List<OrderDetails>, SalesSummary?> { summarize(date, it) }
    }
    val summary by summaryFlow.collectAsStateWithLifecycle(null)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Section("Business day") {
                Text(
                    "The day follows SERVER time in $zone. Server time now: " +
                        (now?.let { Fmt.dateTime(it.toEpochMilli(), zone) } ?: "unknown"),
                    style = MaterialTheme.typography.bodySmall,
                )
                val choices = (listOfNotNull(today) + dates).distinct().sortedDescending()
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices) { d ->
                        FilterChip(
                            selected = d == date,
                            onClick = { vm.summaryDate.value = d },
                            label = { Text(d + if (d == today) " (today)" else "") },
                        )
                    }
                }
            }
        }

        val s = summary
        if (date == null || s == null) {
            item { Centered("No day selected yet.") }
        } else {
            item { Totals(s) }
            item {
                Section("Units sold (units given free by a promotion count as sold)") {
                    if (s.items.isEmpty()) Text("No sales on this day.")
                    s.items.forEachIndexed { i, it ->
                        KeyValue((if (i == 0) "* " else "") + it.name, it.units.toString(), bold = i == 0)
                    }
                }
            }
        }

        item {
            Section("Appendix B sample orders") {
                Text(
                    "Adds the six sample orders of 2026-11-20 (priced by the engine from catalog v1, stored as already uploaded). Safe to press twice.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = vm::loadSeed) { Text("Load Appendix B orders") }
            }
        }
    }
}

@Composable
private fun Totals(s: SalesSummary) {
    Section("Sales on ${s.businessDate}") {
        KeyValue("Total payable", "${Fmt.whole(s.totalPayable)} BDT", bold = true)
        KeyValue("Orders", s.orderCount.toString())
        KeyValue("Top item", s.topItem?.let { "${it.name} (${it.units} units)" } ?: "-")
        KeyValue("Cash (kept, after change)", Fmt.money(s.cashTotal))
        KeyValue("Card", Fmt.money(s.cardTotal))
        KeyValue(
            "Not uploaded yet",
            s.unsyncedCount.toString(),
            valueColor = if (s.unsyncedCount > 0) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
        )
    }
}
