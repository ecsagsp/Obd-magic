package com.obdmagic.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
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
import com.obdmagic.core.elm.Bus
import com.obdmagic.core.pid.DefaultPids
import com.obdmagic.core.pid.Formula
import com.obdmagic.core.pid.PidCategory
import com.obdmagic.core.pid.PidDefinition
import com.obdmagic.core.pid.PidRole
import com.obdmagic.core.util.Hex
import com.obdmagic.core.util.hex3
import java.util.UUID

@Composable
fun PidsScreen() {
    val app = ObdApp.instance
    val cfg by app.config.flow.collectAsStateWithLifecycle()
    val st by app.session.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<PidDefinition?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Monitored PIDs", Modifier.weight(1f))
                    TextButton(onClick = { confirmReset = true }) { Text("Reset defaults") }
                }
                Text("Tap a PID to edit. Use the Console → DID scan to discover Ford-specific identifiers.",
                    style = MaterialTheme.typography.bodySmall)
            }
            items(cfg.pids, key = { it.id }) { p ->
                val v = st.values[p.id]
                Row(Modifier.fillMaxWidth().clickable { editing = p }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        Text("${p.request} @ ${p.txId.hex3()} · ${p.bus.name.replace('_', '-')} · ${p.formula}",
                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Palette.Muted)
                        if (v?.error != null && p.enabled) Text(v.error!!, style = MaterialTheme.typography.bodySmall,
                            color = if (v.unsupported) Palette.Muted else Palette.Likely)
                    }
                    Text("${v?.display ?: "—"} ${p.unit}", modifier = Modifier.padding(horizontal = 8.dp))
                    Switch(p.enabled, { on -> app.config.update { c -> c.copy(pids = c.pids.map { if (it.id == p.id) it.copy(enabled = on) else it }) } })
                }
                HorizontalDivider()
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
        FloatingActionButton(
            onClick = { editing = PidDefinition(UUID.randomUUID().toString(), "New PID", request = "22", formula = "u16(A,B)") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add") }
    }

    editing?.let { p ->
        PidEditor(p, isNew = cfg.pids.none { it.id == p.id }, onDismiss = { editing = null },
            onSave = { u ->
                app.config.update { c ->
                    c.copy(pids = if (c.pids.any { it.id == u.id }) c.pids.map { if (it.id == u.id) u else it } else c.pids + u)
                }
                editing = null
            },
            onDelete = { app.config.update { c -> c.copy(pids = c.pids.filterNot { it.id == p.id }) }; editing = null })
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Reset PID list?") },
        text = { Text("Custom PIDs will be removed.") },
        confirmButton = { TextButton(onClick = { app.config.update { it.copy(pids = DefaultPids.all) }; confirmReset = false }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
    )
}

@Composable
private fun PidEditor(initial: PidDefinition, isNew: Boolean, onDismiss: () -> Unit, onSave: (PidDefinition) -> Unit, onDelete: () -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var unit by remember { mutableStateOf(initial.unit) }
    var request by remember { mutableStateOf(initial.request) }
    var formula by remember { mutableStateOf(initial.formula) }
    var bus by remember { mutableStateOf(initial.bus) }
    var tx by remember { mutableStateOf(initial.txId.hex3()) }
    var rx by remember { mutableStateOf(initial.rxId.hex3()) }
    var role by remember { mutableStateOf(initial.role) }
    var category by remember { mutableStateOf(initial.category) }
    var decimals by remember { mutableStateOf(initial.decimals.toString()) }
    val formulaError = Formula.validate(formula)
    val requestOk = Hex.isValid(request)
    val valid = formulaError == null && requestOk && name.isNotBlank() && tx.isNotEmpty() && rx.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New PID" else "Edit PID") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Spaced) {
                    OutlinedTextField(request, { request = it.uppercase() }, label = { Text("Request (hex)") }, singleLine = true,
                        isError = !requestOk, modifier = Modifier.weight(2f),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                    OutlinedTextField(unit, { unit = it }, label = { Text("Unit") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(formula, { formula = it }, label = { Text("Formula") }, singleLine = true,
                    isError = formulaError != null,
                    supportingText = { Text(formulaError ?: "A = first byte after the echoed request. bit(), s16(), u16() …") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Spaced) {
                    Bus.entries.forEach { b -> FilterChip(bus == b, { bus = b }, label = { Text(b.name.replace('_', '-')) }) }
                }
                Row(horizontalArrangement = Spaced) {
                    HexIdField("Request ID", tx, { tx = it }, Modifier.weight(1f))
                    HexIdField("Response ID", rx, { rx = it }, Modifier.weight(1f))
                }
                Dropdown("Role", PidRole.entries, role, { it.name.lowercase().replace('_', ' ') }, { role = it })
                Dropdown("Category", PidCategory.entries, category, { it.name }, { category = it })
                OutlinedTextField(decimals, { decimals = it.filter(Char::isDigit).take(1) }, label = { Text("Decimals") }, singleLine = true)
                if (initial.note.isNotBlank()) Text(initial.note, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(initial.copy(name = name.trim(), unit = unit.trim(), request = Hex.normalize(request), formula = formula.trim(),
                    bus = bus, txId = tx.toInt(16), rxId = rx.toInt(16), role = role, category = category,
                    decimals = decimals.toIntOrNull() ?: 1))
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
