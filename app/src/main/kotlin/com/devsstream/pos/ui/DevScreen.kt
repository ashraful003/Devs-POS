package com.devsstream.pos.ui

import android.os.Process
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.devsstream.pos.domain.server.FailureMode
import com.devsstream.pos.domain.server.ServerOrderRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val inputFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm[:ss]")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevScreen(vm: PosViewModel) {
    val c = vm.c
    val catalog = c.catalogRepo.catalog.collectAsStateWithLifecycle().value
    val zone = catalog?.timezone ?: "Asia/Dhaka"
    val appNow = rememberServerNow(c.keeper).value

    val clocks by produceState(Triple<Instant?, Instant, Instant?>(null, Instant.now(), null)) {
        while (true) {
            value = Triple(c.server.serverNow(), Instant.now(), c.keeper.now())
            delay(1000)
        }
    }
    var mode by rememberSaveable { mutableStateOf(c.server.failureMode.name) }
    var timeText by rememberSaveable { mutableStateOf("") }
    var armed by rememberSaveable { mutableStateOf(false) }
    val serverOrders by produceState<List<ServerOrderRecord>>(emptyList()) {
        while (true) {
            value = c.server.serverOrders()
            delay(1500)
        }
    }
    var serverCatalogVersion by rememberSaveable { mutableIntStateOf(c.server.catalogVersion) }

    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Section("Clocks") {
                KeyValue("Server time the app uses", appNow?.let { Fmt.dateTime(it.toEpochMilli(), zone) } ?: "unknown")
                KeyValue("Confidence", c.keeper.confidence().name)
                KeyValue("Fake server's own clock", clocks.first?.let { Fmt.dateTime(it.toEpochMilli(), zone) } ?: "-")
                KeyValue("Phone clock (never used)", Fmt.dateTime(clocks.second.toEpochMilli(), zone))
                Text(
                    "Change the phone's date or time in Android settings: the first value does not move, because it follows the " +
                        "server through the phone's monotonic timer.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Section("Set the fake server's time ($zone)") {
                OutlinedTextField(
                    value = timeText,
                    onValueChange = { timeText = it },
                    label = { Text("yyyy-MM-dd HH:mm[:ss]") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = doneKeyboardActions(),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        try {
                            val t = LocalDateTime.parse(timeText.trim(), inputFormat).atZone(ZoneId.of(zone)).toInstant()
                            setServerTime(vm, t)
                        } catch (e: DateTimeParseException) {
                            vm.say("Use the format 2026-11-20 15:30")
                        }
                    }) { Text("Apply") }
                    OutlinedButton(onClick = { setServerTime(vm, c.server.serverNow().plus(Duration.ofHours(1))) }) { Text("+1 hour") }
                    OutlinedButton(onClick = { setServerTime(vm, c.server.serverNow().minus(Duration.ofHours(1))) }) { Text("-1 hour") }
                    OutlinedButton(onClick = { setServerTime(vm, c.server.serverNow().plus(Duration.ofDays(1))) }) { Text("+1 day") }
                    OutlinedButton(onClick = { setServerTime(vm, c.server.serverNow().minus(Duration.ofDays(1))) }) { Text("-1 day") }
                    OutlinedButton(onClick = { setServerTime(vm, Instant.now().plusSeconds(150)) }) { Text("Real time +150 s") }
                }
                Text(
                    "The app picks the new time up from the next server answer (it is requested right away).",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Section("Failures") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FailureMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m.name,
                            onClick = {
                                c.server.failureMode = m
                                mode = m.name
                            },
                            label = { Text(m.name) },
                        )
                    }
                }
                Text(
                    "RANDOM: 20% of calls throw IOException, a further 10% of uploads are saved and then answer HTTP 500.\n" +
                        "NONE: no failures.  ALWAYS_IO: no network.  ALWAYS_500_AFTER_SAVE: saved on the server, answer lost.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Section("Catalog") {
                KeyValue("Server serves", "v$serverCatalogVersion")
                KeyValue("App is using", catalog?.let { "v${it.version}" } ?: "-")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val v = c.server.bumpCatalog()
                        serverCatalogVersion = v
                        refreshCatalog(vm)
                    }) { Text("Publish next catalog version") }
                    OutlinedButton(onClick = {
                        c.server.resetCatalog()
                        serverCatalogVersion = c.server.catalogVersion
                        refreshCatalog(vm)
                    }) { Text("Back to v1") }
                    OutlinedButton(onClick = { refreshCatalog(vm) }) { Text("Refresh now") }
                }
                Text(
                    "Orders already saved keep the prices they were sold at; only new sales use the new catalog.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Section("Crash tests") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            c.armKillAfterNextServerSave()
                            armed = true
                            vm.say("Armed: the app dies right after the server saves the next upload")
                        },
                        enabled = !armed,
                    ) { Text(if (armed) "Armed" else "Kill app after next server save") }
                    OutlinedButton(onClick = { Process.killProcess(Process.myPid()) }) { Text("Kill app now") }
                }
                Text(
                    "Checkpoint C3 / TC-15: arm it, make a sale and press Sync now. The server stores the order, the app dies before " +
                        "reading the answer. Reopen the app: the order goes out again and the server answers duplicate, no second order.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Section("Orders stored on the fake server: ${serverOrders.size}") {
                if (serverOrders.isEmpty()) Text("none")
                serverOrders.takeLast(30).reversed().forEach {
                    Mono("${it.serverOrderNo}  ${it.clientOrderId.take(8)}  ${Fmt.dateTime(it.receivedAtServerMs, zone)}")
                }
            }
        }
    }
}

private fun setServerTime(vm: PosViewModel, t: Instant) {
    vm.c.server.setServerTime(t)
    refreshCatalog(vm)
    vm.say("Server time set. Re-reading it from the server...")
}

private fun refreshCatalog(vm: PosViewModel) {
    vm.c.scope.launch { vm.c.catalogRepo.refreshWithRetry() }
}
