package com.obdmagic.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.obdmagic.app.ObdApp
import com.obdmagic.core.elm.Bus
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun ConsoleScreen() {
    val session = ObdApp.instance.session
    val log by session.log.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var monitorBus by remember { mutableStateOf(Bus.HS_CAN) }
    var showScan by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<Job?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.scrollToItem(log.size - 1) }

    fun send(cmd: String) {
        if (cmd.isBlank()) return
        session.log("> $cmd")
        scope.launch { session.console(cmd.trim()).forEach { session.log("  $it") } }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Spaced) {
            listOf("ATI", "ATRV", "ATDP", "0100", "03").forEach { c -> AssistChip(onClick = { send(c) }, label = { Text(c) }) }
        }
        Row(horizontalArrangement = Spaced) {
            Bus.entries.forEach { b -> FilterChip(monitorBus == b, { monitorBus = b }, label = { Text(b.name.replace('_', '-')) }) }
            AssistChip(enabled = busy == null, onClick = {
                busy = scope.launch {
                    session.log("Monitoring ${monitorBus.name} for 10 s…")
                    session.monitor(monitorBus, 10_000) { session.log("  $it") }
                    session.log("Monitor finished")
                    busy = null
                }
            }, label = { Text("Monitor 10 s") })
            AssistChip(enabled = busy == null, onClick = { showScan = true }, label = { Text("DID scan") })
            if (busy != null) AssistChip(onClick = { busy?.cancel(); busy = null; session.setPaused(false) }, label = { Text("Stop") })
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0B0E11)).padding(8.dp),
        ) {
            items(log) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFFB8F5C8))
            }
        }
        Row(horizontalArrangement = Spaced, modifier = Modifier.padding(top = 8.dp)) {
            OutlinedTextField(input, { input = it.uppercase() }, singleLine = true, modifier = Modifier.weight(1f),
                label = { Text("AT / OBD command") },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
            Button(onClick = { send(input); input = "" }) { Text("Send") }
        }
    }

    if (showScan) DidScanDialog(onDismiss = { showScan = false }) { bus, tx, rx, from, to ->
        showScan = false
        busy = scope.launch {
            session.log("DID scan %03X %04X–%04X on %s (read-only)…".format(tx, from, to, bus.name))
            session.scanDids(bus, tx, rx, from, to, onHit = { session.log("  $it") }, onProgress = { did ->
                if (did % 0x100 == 0xFF) session.log("  …%04X".format(did))
            })
            session.log("DID scan finished")
            busy = null
        }
    }
}

@Composable
private fun DidScanDialog(onDismiss: () -> Unit, onStart: (Bus, Int, Int, Int, Int) -> Unit) {
    var bus by remember { mutableStateOf(Bus.HS_CAN) }
    var tx by remember { mutableStateOf("7E0") }
    var rx by remember { mutableStateOf("7E8") }
    var from by remember { mutableStateOf("0400") }
    var to by remember { mutableStateOf("04FF") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan ReadDataByIdentifier") },
        text = {
            Column(verticalArrangement = Spaced) {
                Text("Sends 22 xxxx for every DID in the range and lists the ones that answer. Read-only and safe, " +
                    "but takes ~0.1–0.5 s per DID. Compare values before/during a regen to find DPF data.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Spaced) {
                    Bus.entries.forEach { b -> FilterChip(bus == b, { bus = b }, label = { Text(b.name.replace('_', '-')) }) }
                }
                Row(horizontalArrangement = Spaced) {
                    HexIdField("Request ID", tx, { tx = it }, Modifier.weight(1f))
                    HexIdField("Response ID", rx, { rx = it }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Spaced) {
                    HexIdField("From DID", from, { from = it.take(4) }, Modifier.weight(1f))
                    HexIdField("To DID", to, { to = it.take(4) }, Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = listOf(tx, rx, from, to).all { it.isNotEmpty() }, onClick = {
                val f = from.toInt(16); val t = to.toInt(16)
                onStart(bus, tx.toInt(16), rx.toInt(16), minOf(f, t), maxOf(f, t))
            }) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
