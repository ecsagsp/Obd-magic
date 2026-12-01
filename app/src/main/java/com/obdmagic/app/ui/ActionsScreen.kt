package com.obdmagic.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.obdmagic.app.ObdApp
import com.obdmagic.core.actions.ActionScript
import com.obdmagic.core.actions.StartupAction
import com.obdmagic.core.elm.Bus
import com.obdmagic.core.session.ConnectionStatus
import com.obdmagic.core.util.hex3
import java.util.UUID

@Composable
fun ActionsScreen() {
    val app = ObdApp.instance
    val cfg by app.config.flow.collectAsStateWithLifecycle()
    val st by app.session.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<StartupAction?>(null) }
    var confirmRun by remember { mutableStateOf<StartupAction?>(null) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                SectionTitle("Run at every ignition")
                Text(
                    "Enabled actions run once per ignition cycle, ${cfg.startupDelayMs / 1000}s after the PCM answers" +
                        (if (cfg.requireStationary) ", only while the vehicle is stationary." else ".") +
                        " Templates contain XX placeholders – fill in the values for your truck before enabling.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
            }
            items(cfg.actions, key = { it.id }) { a ->
                val error = ActionScript.validate(a.script)
                val result = st.actionResults.firstOrNull { it.actionId == a.id }
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(a.name, fontWeight = FontWeight.SemiBold)
                                Text("${a.bus.name.replace('_', '-')} · ${a.txId.hex3()} → ${a.rxId.hex3()}" +
                                    if (a.runAtStartup) " · at startup" else " · manual only",
                                    style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                            }
                            Switch(
                                checked = a.enabled && error == null,
                                enabled = error == null,
                                onCheckedChange = { on -> app.config.update { c -> c.copy(actions = c.actions.map { if (it.id == a.id) it.copy(enabled = on) else it }) } },
                            )
                        }
                        if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodySmall)
                        if (error != null) Text(error, color = Palette.Likely, style = MaterialTheme.typography.bodySmall)
                        result?.let {
                            Text((if (it.success) "✔ " else "✖ ") + it.message,
                                color = if (it.success) Palette.Ok else Palette.Error, style = MaterialTheme.typography.bodySmall)
                        }
                        Row {
                            TextButton(onClick = { editing = a }) { Text("Edit") }
                            TextButton(
                                onClick = { confirmRun = a },
                                enabled = error == null && st.connection == ConnectionStatus.CONNECTED,
                            ) { Text("Run now") }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
        FloatingActionButton(
            onClick = { editing = StartupAction(UUID.randomUUID().toString(), "New action", txId = 0x720, rxId = 0x728, script = "uds 10 03\n") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add") }
    }

    editing?.let { a ->
        ActionEditor(a, isNew = cfg.actions.none { it.id == a.id }, onDismiss = { editing = null },
            onSave = { updated ->
                app.config.update { c ->
                    val exists = c.actions.any { it.id == updated.id }
                    c.copy(actions = if (exists) c.actions.map { if (it.id == updated.id) updated else it } else c.actions + updated)
                }
                editing = null
            },
            onDelete = { app.config.update { c -> c.copy(actions = c.actions.filterNot { it.id == a.id }) }; editing = null })
    }

    confirmRun?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmRun = null },
            title = { Text("Run \"${a.name}\"?") },
            text = { Text("This sends the script to module ${a.txId.hex3()} now. Only run it with the vehicle parked.") },
            confirmButton = { TextButton(onClick = { app.session.runActionsNow(a); confirmRun = null }) { Text("Run") } },
            dismissButton = { TextButton(onClick = { confirmRun = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ActionEditor(initial: StartupAction, isNew: Boolean, onDismiss: () -> Unit, onSave: (StartupAction) -> Unit, onDelete: () -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var desc by remember { mutableStateOf(initial.description) }
    var bus by remember { mutableStateOf(initial.bus) }
    var tx by remember { mutableStateOf(initial.txId.hex3()) }
    var rx by remember { mutableStateOf(initial.rxId.hex3()) }
    var script by remember { mutableStateOf(initial.script) }
    var atStartup by remember { mutableStateOf(initial.runAtStartup) }
    val scriptError = ActionScript.validate(script)
    val valid = name.isNotBlank() && tx.isNotEmpty() && rx.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New action" else "Edit action") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Spaced) {
                    Bus.entries.forEach { b ->
                        FilterChip(selected = bus == b, onClick = { bus = b }, label = { Text(b.name.replace('_', '-')) })
                    }
                }
                Row(horizontalArrangement = Spaced) {
                    HexIdField("Request ID", tx, { tx = it }, Modifier.weight(1f))
                    HexIdField("Response ID", rx, { rx = it }, Modifier.weight(1f))
                }
                OutlinedTextField(
                    script, { script = it }, label = { Text("Script") },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    isError = scriptError != null,
                    supportingText = { Text(scriptError ?: "Valid · uds <hex> [expect <hex>] [optional] · raw <hex> [xN] [every ms] · delay <ms>") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(atStartup, { atStartup = it })
                    Text("Run automatically at every ignition")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(initial.copy(
                    name = name.trim(), description = desc.trim(), bus = bus,
                    txId = tx.toInt(16), rxId = rx.toInt(16), script = script, runAtStartup = atStartup,
                    enabled = initial.enabled && scriptError == null,
                ))
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete", color = Palette.Error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
