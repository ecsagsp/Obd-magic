package com.obdmagic.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.obdmagic.app.ObdApp
import com.obdmagic.app.service.ObdService
import com.obdmagic.core.dpf.DpfStatus
import com.obdmagic.core.dpf.RegenState
import com.obdmagic.core.pid.PidCategory
import com.obdmagic.core.pid.PidDefinition
import com.obdmagic.core.pid.PidRole
import com.obdmagic.core.session.ConnectionStatus
import com.obdmagic.core.session.SessionState
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
fun DashboardScreen() {
    val app = ObdApp.instance
    val st by app.session.state.collectAsStateWithLifecycle()
    val cfg by app.config.flow.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    BoxWithConstraints(Modifier.fillMaxSize()) {
    // Portrait car screens are often wide enough for more than two tiles per row.
    val columns = when {
        maxWidth >= 840.dp -> 4
        maxWidth >= 560.dp -> 3
        else -> 2
    }
    // Hide values the truck does not provide (unsupported PID / sensor not fitted).
    val enabled = cfg.pids.filter { it.enabled && st.values[it.id]?.unsupported != true }
    val load = enabled.firstOrNull { it.role == PidRole.REGEN_TRIGGER_PCT || it.role == PidRole.SOOT_LOAD_PCT }
    fun v(id: String) = st.values[id]?.takeIf { !it.unsupported }?.value
    val sensors = buildList {
        fun sensor(label: String, x: Float, vararg ids: String) {
            val id = ids.firstOrNull { v(it) != null } ?: return
            add(ExhaustSensor(label, v(id), x, id))
        }
        sensor("S1 · turbo", 0.06f, "egt1")
        sensor("DPF in", 0.325f, "dpf_t_in", "egt2")
        sensor("DPF out", 0.855f, "dpf_t_out", "egt3")
        sensor("S4", 0.95f, "egt4")
    }
    val onDiagram = PRESSURES_ON_DIAGRAM + sensors.map { it.pidId }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        // Pinned header: always visible while the rest scrolls.
        Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
            RegenBanner(st.dpf)
            DpfDiagram(
                sootPct = load?.let { v(it.id) },
                sensors = sensors,
                deltaPkPa = v("dpf_dp"),
                inletPkPa = v("dpf_p_in"),
                outletPkPa = v("dpf_p_out"),
                regenerating = st.dpf.isRegenerating,
                engineRunning = (v("rpm") ?: 0.0) > 300,
                modifier = Modifier.padding(top = 10.dp),
            )
        }

    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(8.dp))
        ConnectionCard(st, onConnect = { ObdService.start(ctx) }, onDisconnect = { ObdService.stop(ctx) },
            adapterName = cfg.adapterName)


        SectionTitle("Diesel particulate filter")
        TileGrid(enabled.filter { it.category == PidCategory.DPF && it != load && it.role != PidRole.REGEN_ACTIVE && it.id !in onDiagram && it.role != PidRole.EGT }, st, st.dpf.isRegenerating, columns)

        SectionTitle("Engine")
        TileGrid(enabled.filter { it.category != PidCategory.DPF }, st, false, columns)

        SectionTitle("Startup actions")
        if (st.actionResults.isEmpty()) {
            Text(
                if (cfg.actions.none { it.enabled }) "No actions enabled – configure them in the Startup tab."
                else "Waiting for ignition…",
                color = Palette.Muted,
            )
        }
        st.actionResults.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                Icon(if (r.success) Icons.Default.CheckCircle else Icons.Default.Error, null,
                    tint = if (r.success) Palette.Ok else Palette.Error)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(r.actionName, fontWeight = FontWeight.SemiBold)
                    Text("${DateFormat.getTimeInstance().format(Date(r.timestamp))} · ${r.message}",
                        style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                }
            }
        }
        OutlinedButton(onClick = { app.session.runActionsNow() }, enabled = st.connection == ConnectionStatus.CONNECTED,
            modifier = Modifier.padding(top = 6.dp)) { Text("Run enabled actions now") }

        if (st.dpf.history.isNotEmpty()) {
            SectionTitle("Regenerations this session")
            st.dpf.history.reversed().forEach { e ->
                val dur = e.endedAt?.let { "${(it - e.startedAt) / 60_000} min" } ?: "running"
                Text("${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.startedAt))} · $dur" +
                    (e.maxTempC?.let { " · max ${it.toInt()} °C" } ?: ""))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    }
    }
}


@Composable
private fun ConnectionCard(st: SessionState, adapterName: String?, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            val (label, color) = when (st.connection) {
                ConnectionStatus.CONNECTED -> "Connected" to Palette.Ok
                ConnectionStatus.CONNECTING -> "Connecting…" to Palette.Likely
                ConnectionStatus.ERROR -> "Error – retrying" to Palette.Error
                ConnectionStatus.DISCONNECTED -> "Disconnected" to Palette.Muted
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("●", color = color, fontSize = 20.sp)
                Spacer(Modifier.width(8.dp))
                Text(label, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (st.connection == ConnectionStatus.DISCONNECTED) Button(onClick = onConnect) { Text("Connect") }
                else OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
            }
            Text(adapterName ?: "No adapter selected", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            if (st.connection == ConnectionStatus.CONNECTED) {
                Text(
                    listOfNotNull(
                        st.adapterInfo,
                        st.bus?.name?.replace('_', '-'),
                        st.voltage?.let { "%.1f V".format(it) },
                        if (st.ignitionOn) "Ignition ON" else "Ignition off",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            st.lastError?.let { Text(it, color = Palette.Error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun RegenBanner(dpf: DpfStatus) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val alpha by pulse.animateFloat(0.55f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(dpf.isRegenerating) { while (dpf.isRegenerating) { now = System.currentTimeMillis(); delay(1000) } }

    val (bg, title, subtitle) = when (dpf.state) {
        RegenState.ACTIVE -> Triple(Palette.Regen, "DPF REGENERATION IN PROGRESS", "Keep driving – don't switch off the engine")
        RegenState.LIKELY_ACTIVE -> Triple(Palette.Likely, "DPF regeneration likely", "High exhaust temperature detected")
        RegenState.IDLE -> Triple(Palette.Ok, "No regeneration", "DPF in normal operation")
        RegenState.UNKNOWN -> Triple(Palette.Muted, "DPF status unknown", "Waiting for data…")
    }
    val active = dpf.isRegenerating
    Card(
        colors = CardDefaults.cardColors(containerColor = bg.copy(alpha = if (active) 0.9f else 0.18f)),
        modifier = Modifier.fillMaxWidth().then(if (active) Modifier.alpha(alpha) else Modifier),
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.LocalFireDepartment, null, tint = if (active) Color.White else bg,
                modifier = Modifier.padding(end = 12.dp))
            Column {
                Text(title, fontWeight = FontWeight.ExtraBold, fontSize = if (active) 20.sp else 17.sp,
                    color = if (active) Color.White else bg)
                Text(subtitle, color = if (active) Color.White else MaterialTheme.colorScheme.onSurface)
                if (active && dpf.activeSince != null) {
                    val s = (now - dpf.activeSince!!) / 1000
                    Text("Running for %d:%02d · %s".format(s / 60, s % 60, dpf.source), color = Color.White,
                        style = MaterialTheme.typography.bodySmall)
                } else if (dpf.source.isNotEmpty()) {
                    Text("Source: ${dpf.source}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                }
            }
        }
    }
}

@Composable
private fun TileGrid(pids: List<PidDefinition>, st: SessionState, regen: Boolean, columns: Int) {
    if (pids.isEmpty()) { Text("No PIDs enabled", color = Palette.Muted); return }
    pids.chunked(columns).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            row.forEach { p ->
                val v = st.values[p.id]
                val hot = regen && p.role in setOf(PidRole.DPF_TEMP_IN, PidRole.DPF_TEMP_OUT, PidRole.EGT)
                ValueTile(p.name, v?.display ?: "—", p.unit, Modifier.weight(1f),
                    highlight = if (hot) Palette.Regen else null, error = v?.error != null)
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Pressures drawn on the DPF diagram, so they are not repeated as tiles. */
private val PRESSURES_ON_DIAGRAM = setOf("dpf_dp", "dpf_p_in", "dpf_p_out")
