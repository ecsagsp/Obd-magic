package com.obdmagic.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.obdmagic.app.ObdApp
import com.obdmagic.core.asbuilt.AsBuiltFormat
import com.obdmagic.core.asbuilt.AsBuiltSetting
import com.obdmagic.core.session.AsBuiltReading
import com.obdmagic.core.session.ConnectionStatus
import com.obdmagic.core.session.EngineCheck
import com.obdmagic.core.util.Hex
import com.obdmagic.core.util.toHex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class PendingWrite(val setting: AsBuiltSetting, val current: ByteArray, val next: ByteArray, val title: String)

/** Read / change FORScan-style As-Built settings (auto start-stop). Writes only with the engine off. */
@Composable
fun ConfigScreen() {
    val app = ObdApp.instance
    val session = app.session
    val st by session.state.collectAsStateWithLifecycle()
    val cfg by app.config.flow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val readings = remember { mutableStateMapOf<String, AsBuiltReading>() }
    val messages = remember { mutableStateMapOf<String, Pair<Boolean, String>>() }
    var engine by remember { mutableStateOf<EngineCheck?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingWrite?>(null) }
    val connected = st.connection == ConnectionStatus.CONNECTED

    LaunchedEffect(connected) {
        while (connected) {
            if (!busy) engine = session.engineOffCheck()
            delay(3_000)
        }
        engine = null
    }

    fun readAll() = scope.launch {
        busy = true
        for (s in cfg.asBuilt) readings[s.id] = session.readAsBuilt(s)
        busy = false
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            SectionTitle("Module configuration · auto start-stop")
            val (color, text) = when {
                !connected -> Palette.Muted to "Not connected"
                engine == null -> Palette.Muted to "Checking engine status…"
                engine!!.ok -> Palette.Ok to "✔ ${engine!!.reason} – changes allowed"
                else -> Palette.Error to "✖ ${engine!!.reason} – changes locked"
            }
            Card(colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.18f)), modifier = Modifier.fillMaxWidth()) {
                Text(text, color = color, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(14.dp))
            }
            Text(
                "Reading is always safe. Before changing anything, compare the line shown here with FORScan's As-Built " +
                    "view for the same module. The original block is saved automatically before the first change so it can be restored.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { readAll() }, enabled = connected && !busy) { Text("Read all") }
                if (busy) CircularProgressIndicator(Modifier.padding(start = 12.dp).height(24.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        items(cfg.asBuilt, key = { it.id }) { s ->
            val r = readings[s.id]
            val data = r?.data
            val f = runCatching { s.field }.getOrNull()
            val backup = cfg.asBuiltBackups[s.key]
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${s.module} · ${s.label}", fontWeight = FontWeight.SemiBold)
                    Text("${s.address}  ${s.lineMask}  ${s.bitSpec} · DID %04X".format(s.did) + (r?.bus?.let { " · ${it.name}" } ?: ""),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    when {
                        r == null -> Text("Not read yet", color = Palette.Muted)
                        data == null -> Text(r.error ?: "error", color = Palette.Error)
                        f == null || f.byteIndex >= data.size -> Text("Block has only ${data.size} bytes – mask does not fit", color = Palette.Error)
                        else -> {
                            Text(AsBuiltFormat.line(s, data), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            val state = when {
                                f.isSet(data) -> s.meaningSet
                                f.isClear(data) -> s.meaningClear
                                else -> "Other value (0x%02X)".format(f.get(data))
                            }
                            Text("Field bits ${AsBuiltFormat.bits(data, f)} → $state",
                                color = MaterialTheme.colorScheme.primary)
                            if (s.writable) Row(horizontalArrangement = Spaced) {
                                val canWrite = engine?.ok == true && !busy
                                OutlinedButton(enabled = canWrite && !f.isSet(data), onClick = {
                                    pending = PendingWrite(s, data, f.apply(data, true), s.meaningSet)
                                }) { Text("Set: ${s.meaningSet}") }
                                OutlinedButton(enabled = canWrite && !f.isClear(data), onClick = {
                                    pending = PendingWrite(s, data, f.apply(data, false), s.meaningClear)
                                }) { Text("Clear: ${s.meaningClear}") }
                            }
                            if (backup != null && backup != data.toHex("")) {
                                TextButton(enabled = engine?.ok == true && !busy, onClick = {
                                    pending = PendingWrite(s, data, Hex.parse(backup), "Restore original block")
                                }) { Text("Restore original") }
                            }
                        }
                    }
                    if (s.note.isNotBlank()) Text(s.note, style = MaterialTheme.typography.bodySmall, color = Palette.Likely)
                    messages[s.id]?.let { (ok, msg) -> Text(msg, color = if (ok) Palette.Ok else Palette.Error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }

    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("${p.setting.module}: ${p.title}?") },
            text = {
                Column(verticalArrangement = Spaced) {
                    Text("Current:", style = MaterialTheme.typography.labelSmall)
                    Text(AsBuiltFormat.line(p.setting, p.current), fontFamily = FontFamily.Monospace)
                    Text("New:", style = MaterialTheme.typography.labelSmall)
                    Text(AsBuiltFormat.line(p.setting, p.next), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text("Engine must stay off. After writing, switch the ignition off and on again.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        busy = true
                        val s = p.setting
                        // Keep the factory block before the very first change.
                        app.config.update { c ->
                            if (s.key in c.asBuiltBackups) c else c.copy(asBuiltBackups = c.asBuiltBackups + (s.key to p.current.toHex("")))
                        }
                        val res = session.writeAsBuilt(s, p.current, p.next)
                        messages[s.id] = res.isSuccess to (res.getOrNull() ?: res.exceptionOrNull()?.message ?: "error")
                        // Refresh every setting stored in the same block.
                        cfg.asBuilt.filter { it.key == s.key }.forEach { readings[it.id] = session.readAsBuilt(it) }
                        busy = false
                    }
                }) { Text("Write") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
