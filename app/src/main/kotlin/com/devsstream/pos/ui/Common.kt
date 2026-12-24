package com.devsstream.pos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.devsstream.pos.domain.model.OrderStatus
import com.devsstream.pos.domain.time.ServerTimeKeeper
import com.devsstream.pos.engine.Catalog
import com.devsstream.pos.engine.Money
import com.devsstream.pos.engine.Selection
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun doneKeyboardActions(): KeyboardActions {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    return KeyboardActions(onDone = { keyboard?.hide(); focus.clearFocus() })
}

object Fmt {
    fun money(poisha: Long): String = Money.format(poisha)
    fun whole(poisha: Long): String = Money.formatWhole(poisha)

    fun dateTime(epochMs: Long, zone: String): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of(zone)).format(Instant.ofEpochMilli(epochMs))

    fun time(epochMs: Long, zone: String): String =
        DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of(zone)).format(Instant.ofEpochMilli(epochMs))

    fun category(raw: String): String = raw.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}

fun describe(selection: Selection, catalog: Catalog): String {
    val product = catalog.products.firstOrNull { it.id == selection.productId }
        ?: return "${selection.productId} (not in catalog)"
    return buildString {
        append(product.name)
        selection.sizeId?.let { id -> append(" ").append(product.sizes.firstOrNull { it.id == id }?.name ?: id) }
        val all = catalog.modifierGroups.flatMap { it.options }
        selection.options.filterValues { it > 0 }.forEach { (id, qty) ->
            append(" +").append(all.firstOrNull { it.id == id }?.name ?: id)
            if (qty > 1) append(" x").append(qty)
        }
    }
}

@Composable
fun rememberServerNow(keeper: ServerTimeKeeper): State<Instant?> =
    produceState<Instant?>(keeper.now(), keeper) {
        while (true) {
            value = keeper.now()
            delay(1000)
        }
    }

@Composable
fun statusColor(status: OrderStatus): Color = when (status) {
    OrderStatus.PENDING -> MaterialTheme.colorScheme.tertiary
    OrderStatus.SYNCING -> MaterialTheme.colorScheme.primary
    OrderStatus.SYNCED -> Color(0xFF2E7D32)
    OrderStatus.FAILED -> MaterialTheme.colorScheme.error
}

@Composable
fun Mono(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
}

@Composable
fun KeyValue(key: String, value: String, bold: Boolean = false, valueColor: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(key, fontWeight = if (bold) FontWeight.Bold else null)
        Text(value, fontWeight = if (bold) FontWeight.Bold else null, color = valueColor)
    }
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
fun Centered(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(text) }
}
