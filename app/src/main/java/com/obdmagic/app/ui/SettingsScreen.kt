package com.obdmagic.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.obdmagic.app.ObdApp
import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.session.AppConfig
import com.obdmagic.core.session.TransportKind

private data class Dev(val name: String, val address: String)

@SuppressLint("MissingPermission")
private fun bondedDevices(ctx: Context): List<Dev> {
    if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
    val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return adapter.bondedDevices.orEmpty().map { Dev(it.name ?: it.address, it.address) }.sortedBy { it.name }
}

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val store = ObdApp.instance.config
    val cfg by store.flow.collectAsStateWithLifecycle()
    var picker by remember { mutableStateOf<String?>(null) } // "adapter" | "trigger"
    var showImport by remember { mutableStateOf(false) }
    var showDetect by remember { mutableStateOf(false) }

    val cdm = remember { ctx.getSystemService(CompanionDeviceManager::class.java) }
    val associateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }

    fun associate(dev: Dev) {
        if (cdm == null) { Toast.makeText(ctx, "Companion device manager not available", Toast.LENGTH_LONG).show(); return }
        val req = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(dev.address).build())
            .setSingleDevice(true)
            .build()
        cdm.associate(req, ctx.mainExecutor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                associateLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                try {
                    @Suppress("DEPRECATION")
                    cdm.startObservingDevicePresence(dev.address)
                    store.update { it.copy(triggerAddress = dev.address, triggerName = dev.name, autoStartEnabled = true) }
                    Toast.makeText(ctx, "Auto-start linked to ${dev.name}", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, "Presence observation failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }

            override fun onFailure(error: CharSequence?) {
                Toast.makeText(ctx, "Association failed: $error", Toast.LENGTH_LONG).show()
            }
        })
    }

    fun disableAutoStart() {
        cdm?.myAssociations?.forEach { a ->
            try {
                @Suppress("DEPRECATION")
                a.deviceMacAddress?.toString()?.let { cdm.stopObservingDevicePresence(it) }
                cdm.disassociate(a.id)
            } catch (_: Exception) { }
        }
        store.update { it.copy(autoStartEnabled = false, triggerAddress = null, triggerName = null) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        SectionTitle("OBD adapter")
        Text(cfg.adapterName?.let { "$it (${cfg.adapterAddress})" } ?: "None selected", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Spaced) {
            TransportKind.entries.forEach { t ->
                FilterChip(cfg.transport == t, { store.update { it.copy(transport = t) } },
                    label = { Text(when (t) { TransportKind.AUTO -> "Auto"; TransportKind.CLASSIC -> "Classic"; TransportKind.BLE -> "BLE" }) })
            }
        }
        Button(onClick = { picker = "adapter" }) { Text("Choose adapter") }

        Dropdown("Adapter type", AdapterProfile.ALL, AdapterProfile.ALL.firstOrNull { it.name == cfg.adapterProfile.name } ?: cfg.adapterProfile,
            { it.name }, { p -> store.update { it.copy(adapterProfile = p) } }, Modifier.padding(top = 8.dp))
        val st by ObdApp.instance.session.state.collectAsStateWithLifecycle()
        OutlinedButton(
            onClick = { showDetect = true },
            enabled = st.connection == com.obdmagic.core.session.ConnectionStatus.CONNECTED,
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("Detect MS-CAN switching (ignition ON)") }
        CommandListField("HS-CAN select commands", cfg.adapterProfile.hsCanCommands) { l ->
            store.update { it.copy(adapterProfile = it.adapterProfile.copy(hsCanCommands = l)) }
        }
        CommandListField("MS-CAN select commands", cfg.adapterProfile.msCanCommands) { l ->
            store.update { it.copy(adapterProfile = it.adapterProfile.copy(msCanCommands = l)) }
        }
        CommandListField("Init commands", cfg.adapterProfile.initCommands) { l ->
            store.update { it.copy(adapterProfile = it.adapterProfile.copy(initCommands = l)) }
        }

        SectionTitle("Display")
        val scales = listOf(1.0f, 1.15f, 1.3f, 1.5f, 1.75f)
        Dropdown("Screen zoom (larger for car displays)", scales, cfg.uiScale, { "${(it * 100).toInt()} %" },
            { v -> store.update { it.copy(uiScale = v) } })

        SectionTitle("Automatic start")
        SwitchRow("Start when this device boots (Tbox / head unit)", cfg.startOnBoot) { v -> store.update { it.copy(startOnBoot = v) } }
        Text(
            "Use this when the app runs on a box that powers up with the ignition, e.g. a Carlinkit Tbox on the " +
                "CarPlay USB port. The app connects to the OBD adapter right after boot.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        Text("Phone setup: link the truck's SYNC Bluetooth instead", fontWeight = FontWeight.SemiBold)
        Text(
            "Link the truck's own Bluetooth (SYNC / head unit). It only connects to your phone when the ignition is on, " +
                "so Android wakes OBD Magic in the background, the adapter is connected and startup actions run without opening the app.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (cfg.autoStartEnabled && cfg.triggerAddress != null) {
            Text("Linked to: ${cfg.triggerName} (${cfg.triggerAddress})", fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { disableAutoStart() }) { Text("Disable auto-start") }
        } else {
            Button(onClick = { picker = "trigger" }) { Text("Link vehicle Bluetooth…") }
        }
        NumberField("Stop after ignition off (min, 0 = never)", cfg.idleStopMinutes.toLong()) { v -> store.update { it.copy(idleStopMinutes = v.toInt()) } }

        SectionTitle("Startup actions")
        NumberField("Delay after ignition before actions (ms)", cfg.startupDelayMs) { v -> store.update { it.copy(startupDelayMs = v) } }
        SwitchRow("Only run when vehicle is stationary", cfg.requireStationary) { v -> store.update { it.copy(requireStationary = v) } }

        SectionTitle("DPF monitoring")
        NumberField("Poll interval (ms)", cfg.pollIntervalMs) { v -> store.update { it.copy(pollIntervalMs = v.coerceAtLeast(200)) } }
        NumberField("Regen temperature threshold (°C, heuristic)", cfg.regenTempThresholdC.toLong()) { v ->
            store.update { it.copy(regenTempThresholdC = v.toDouble()) }
        }
        SwitchRow("Notify when regeneration starts / ends", cfg.notifyOnRegen) { v -> store.update { it.copy(notifyOnRegen = v) } }

        BackgroundSection(cfg.startOnBoot)
        HomeAssistantSection()

        SectionTitle("Backup")
        Row(horizontalArrangement = Spaced) {
            OutlinedButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("OBD Magic config", cfg.toJson()))
                Toast.makeText(ctx, "Configuration copied to clipboard", Toast.LENGTH_SHORT).show()
            }) { Text("Export (copy JSON)") }
            OutlinedButton(onClick = { showImport = true }) { Text("Import") }
        }
        Spacer(Modifier.height(32.dp))
    }

    picker?.let { which ->
        DevicePicker(
            title = if (which == "adapter") "Select OBD adapter" else "Select vehicle Bluetooth (SYNC)",
            ble = which == "adapter" && cfg.transport != TransportKind.CLASSIC,
            onDismiss = { picker = null },
        ) { dev ->
            picker = null
            if (which == "adapter") store.update { it.copy(adapterAddress = dev.address, adapterName = dev.name) }
            else associate(dev)
        }
    }

    if (showDetect) MsCanDetectDialog(onDismiss = { showDetect = false })

    if (showImport) {
        var text by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("Import configuration") },
            text = {
                OutlinedTextField(text, { text = it }, label = { Text("Paste JSON") }, isError = err != null,
                    supportingText = { err?.let { Text(it) } },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp))
            },
            confirmButton = {
                TextButton(onClick = {
                    try { AppConfig.fromJson(text); store.import(text); showImport = false } catch (e: Exception) { err = e.message }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImport = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CommandListField(label: String, value: List<String>, onChange: (List<String>) -> Unit) {
    var text by remember(value) { mutableStateOf(value.joinToString("; ")) }
    OutlinedTextField(
        text, { text = it }, label = { Text(label) }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        supportingText = { Text("Separate with ;") },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        trailingIcon = {
            TextButton(onClick = { onChange(text.split(';').map { it.trim().uppercase() }.filter { it.isNotEmpty() }) },
                enabled = text != value.joinToString("; ")) { Text("Apply") }
        },
    )
}

@Composable
private fun NumberField(label: String, value: Long, onChange: (Long) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text, { v -> text = v.filter(Char::isDigit).take(7); text.toLongOrNull()?.let(onChange) },
        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun DevicePicker(title: String, ble: Boolean, onDismiss: () -> Unit, onPick: (Dev) -> Unit) {
    val ctx = LocalContext.current
    val devices = remember { mutableStateListOf<Dev>().apply { addAll(bondedDevices(ctx)) } }

    if (ble) DisposableEffect(Unit) {
        val scanner = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = Dev(result.device.name ?: result.scanRecord?.deviceName ?: result.device.address, result.device.address)
                if (devices.none { it.address == d.address }) devices.add(0, d)
            }
        }
        val canScan = ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        if (canScan) scanner?.startScan(cb)
        onDispose { if (canScan) try { scanner?.stopScan(cb) } catch (_: Exception) {} }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (devices.isEmpty()) Text(
                    "No devices. Pair the device in Android Bluetooth settings first" +
                        (if (ble) " or wait for the BLE scan." else ".") + " Also grant the Nearby devices permission.",
                )
                devices.forEach { d ->
                    Column(Modifier.fillMaxWidth().clickable { onPick(d) }.padding(vertical = 10.dp)) {
                        Text(d.name, fontWeight = FontWeight.SemiBold)
                        Text(d.address, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MsCanDetectDialog(onDismiss: () -> Unit) {
    val app = ObdApp.instance
    val lines = remember { mutableStateListOf<String>() }
    var result by remember { mutableStateOf<List<String>?>(null) }
    var running by remember { mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        result = app.session.detectMsCan { lines.add(it) }
        running = false
    }
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("MS-CAN detection") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                lines.forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                if (running) Text("Working…", color = Palette.Muted)
            }
        },
        confirmButton = {
            val r = result
            if (!running && r != null) TextButton(onClick = {
                app.config.update { it.copy(adapterProfile = it.adapterProfile.copy(msCanCommands = r)) }
                onDismiss()
            }) { Text("Use these commands") }
        },
        dismissButton = { TextButton(enabled = !running, onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text((if (granted) "✔ " else "✖ ") + label, color = if (granted) Palette.Ok else Palette.Likely, modifier = Modifier.weight(1f))
        if (!granted) TextButton(onClick = onFix) { Text("Allow") }
    }
}

@Composable
private fun BackgroundSection(startOnBoot: Boolean) {
    val ctx = LocalContext.current
    val store = ObdApp.instance.config
    val cfg by store.flow.collectAsStateWithLifecycle()
    var resumed by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { resumed++; onPauseOrDispose { } }
    val pkg = android.net.Uri.parse("package:${ctx.packageName}")
    // re-evaluated whenever the screen is resumed (after returning from system settings)
    val overlayOk = remember(resumed) { android.provider.Settings.canDrawOverlays(ctx) }
    val batteryOk = remember(resumed) {
        ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }
    val fsiOk = remember(resumed) {
        ctx.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
    }
    val notifOk = remember(resumed) {
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    fun open(action: String, withPackage: Boolean = true) = try {
        ctx.startActivity(android.content.Intent(action).apply { if (withPackage) data = pkg }
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    SectionTitle("Background operation & regen pop-up")
    if (!startOnBoot) Text("Tip: turn on \"Start when this device boots\" above for fully automatic operation on the Tbox.",
        color = Palette.Likely, style = MaterialTheme.typography.bodySmall)
    SwitchRow("Bring app to the front when a regeneration starts", cfg.popupOnRegen) { v -> store.update { it.copy(popupOnRegen = v) } }
    SwitchRow("Floating \"DPF REGEN\" badge over other apps", cfg.overlayBadge) { v -> store.update { it.copy(overlayBadge = v) } }
    PermissionRow("Display over other apps (pop-up + badge)", overlayOk) {
        open(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
    }
    PermissionRow("Not battery-optimised (keeps running in background)", batteryOk) {
        @SuppressLint("BatteryLife")
        val a = android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        open(a)
    }
    PermissionRow("Notifications", notifOk) { open(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS, withPackage = false) }
    PermissionRow("Full-screen alerts", fsiOk) { open(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }
    Text("Some Android head units also have their own \"autostart\" list – allow OBD Magic there if it doesn't start after a reboot.",
        style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
}

@Composable
private fun HomeAssistantSection() {
    val ctx = LocalContext.current
    val store = ObdApp.instance.config
    val cfg by store.flow.collectAsStateWithLifecycle()
    val status by com.obdmagic.app.ha.HaPublisher.status.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var url by remember { mutableStateOf(cfg.haUrl) }
    var token by remember { mutableStateOf(com.obdmagic.app.ha.HaSecrets.token(ctx)) }
    var prefix by remember { mutableStateOf(cfg.haPrefix) }
    var name by remember { mutableStateOf(cfg.vehicleName) }
    var testResult by remember { mutableStateOf<String?>(null) }

    fun save() {
        com.obdmagic.app.ha.HaSecrets.setToken(ctx, token)
        store.update { it.copy(haUrl = url.trim(), haPrefix = prefix.trim().ifEmpty { "ranger_obd" }, vehicleName = name.trim().ifEmpty { "Ranger" }) }
    }

    SectionTitle("Home Assistant")
    SwitchRow("Send live data to Home Assistant", cfg.haEnabled) { v -> save(); store.update { it.copy(haEnabled = v) } }
    OutlinedTextField(url, { url = it }, label = { Text("Home Assistant URL") }, singleLine = true,
        placeholder = { Text("https://xxxx.ui.nabu.casa") },
        supportingText = { Text("Must be reachable from the Tbox's internet connection (Nabu Casa or your external URL).") },
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(token, { token = it }, label = { Text("Long-lived access token") }, singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        supportingText = { Text("HA → your profile → Security → Long-lived access tokens. Stored only on this device, not in exports.") },
        modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Spaced) {
        OutlinedTextField(prefix, { prefix = it }, label = { Text("Entity prefix") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(name, { name = it }, label = { Text("Vehicle name") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    NumberField("Update interval (seconds)", cfg.haIntervalSec.toLong()) { v -> store.update { it.copy(haIntervalSec = v.toInt().coerceIn(2, 3600)) } }
    Row(horizontalArrangement = Spaced, verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { save(); testResult = "Testing…"; scope.launch { testResult = com.obdmagic.app.ha.HaPublisher.test(ctx) } }) {
            Text("Save & test")
        }
    }
    testResult?.let { Text(it, color = if (it.startsWith("Connected")) Palette.Ok else Palette.Likely) }
    Text("Status: $status", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    Text("Entities: binary_sensor.${com.obdmagic.core.ha.HaStates.sanitize(prefix)}_dpf_regeneration, " +
        "sensor.${com.obdmagic.core.ha.HaStates.sanitize(prefix)}_regen_trigger (soot %), _egt1…, _obd_connection, _ignition …",
        style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
}
