package com.obdmagic.core.session

import com.obdmagic.core.actions.ActionResult
import com.obdmagic.core.actions.ActionRunner
import com.obdmagic.core.actions.StartupAction
import com.obdmagic.core.asbuilt.AsBuiltSetting
import com.obdmagic.core.util.toHex
import com.obdmagic.core.dpf.DpfAnalyzer
import com.obdmagic.core.dpf.DpfStatus
import com.obdmagic.core.elm.Bus
import com.obdmagic.core.elm.Elm327
import com.obdmagic.core.elm.ObdTransport
import com.obdmagic.core.pid.PidDecoder
import com.obdmagic.core.pid.PidRole
import com.obdmagic.core.pid.PidValue
import com.obdmagic.core.uds.UdsClient
import com.obdmagic.core.uds.UdsResult
import com.obdmagic.core.util.hex3
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class EngineCheck(val ok: Boolean, val reason: String, val rpm: Double? = null, val speed: Int? = null)

class AsBuiltReading(val setting: AsBuiltSetting, val bus: Bus?, val data: ByteArray?, val error: String?)

enum class ConnectionStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

data class SessionState(
    val connection: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val adapterInfo: String? = null,
    val ignitionOn: Boolean = false,
    val ignitionOffSince: Long? = null,
    val bus: Bus? = null,
    val voltage: Double? = null,
    val values: Map<String, PidValue> = emptyMap(),
    val dpf: DpfStatus = DpfStatus(),
    val actionResults: List<ActionResult> = emptyList(),
    val actionsDoneThisCycle: Boolean = false,
    val paused: Boolean = false,
    val lastError: String? = null,
    /** Mode 01 PIDs the PCM reports as supported (null = not read yet). */
    val supportedPids: Set<Int>? = null,
)

/**
 * Owns the adapter connection and implements the main loop:
 *  connect → wait for ignition → (once per ignition cycle) run startup actions → poll PIDs.
 */
class VehicleSession(
    private val scope: CoroutineScope,
    private val transportFactory: suspend (AppConfig) -> ObdTransport,
    private val config: () -> AppConfig,
) {
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private var job: Job? = null
    private var elm: Elm327? = null
    private var uds: UdsClient? = null
    private var runner: ActionRunner? = null
    private val dpf = DpfAnalyzer()
    private val requests = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val isRunning get() = job?.isActive == true

    fun log(msg: String) {
        val line = "${timeFmt.format(Date())}  $msg"
        _log.update { (it + line).takeLast(500) }
    }

    fun start() {
        if (isRunning) return
        job = scope.launch { loop() }
    }

    suspend fun stop() {
        job?.cancel()
        job = null
        elm?.close()
        elm = null
        _state.update { SessionState(actionResults = it.actionResults) }
        log("Disconnected")
    }

    fun setPaused(paused: Boolean) = _state.update { it.copy(paused = paused) }

    /** Runs startup actions now (manually), regardless of the ignition cycle flag. */
    fun runActionsNow(only: StartupAction? = null) {
        requests.trySend {
            val list = only?.let { listOf(it) } ?: config().actions.filter { it.enabled }
            executeActions(list, manual = true)
        }
    }

    /** Sends a raw AT / OBD command from the console. */
    suspend fun console(cmd: String): List<String> {
        val e = elm ?: return listOf("Not connected")
        return try {
            e.command(cmd, 5_000)
        } catch (ex: Exception) {
            listOf("Error: ${ex.message}")
        } finally {
            e.invalidateState()
        }
    }

    suspend fun monitor(bus: Bus, ms: Long, onLine: (String) -> Unit) {
        val e = elm ?: return onLine("Not connected")
        setPaused(true)
        try {
            e.selectBus(bus, config().adapterProfile)
            e.monitor(ms, onLine)
        } finally { setPaused(false) }
    }

    /** Read-only scan of ReadDataByIdentifier DIDs to discover what a module supports. */
    suspend fun scanDids(bus: Bus, tx: Int, rx: Int, from: Int, to: Int, onHit: (String) -> Unit, onProgress: (Int) -> Unit) {
        val u = uds ?: return onHit("Not connected")
        setPaused(true)
        try {
            for (did in from..to) {
                if (!coroutineContext.isActive) break
                val r = u.request(bus, tx, rx, "22%04X".format(did), 500)
                if (r is UdsResult.Positive) onHit("DID %04X → %s".format(did, r.summary))
                onProgress(did)
            }
        } finally { setPaused(false) }
    }

    // ---------------------------------------------------------------- MS-CAN detection

    /**
     * Finds which command set switches this adapter to MS-CAN. A module only counts if it is
     * silent on HS-CAN but answers after the switch – an auto-switch adapter that did NOT switch
     * would otherwise give false positives. Needs ignition ON. Returns the working commands or null.
     */
    suspend fun detectMsCan(report: (String) -> Unit): List<String>? {
        val e = elm ?: run { report("Not connected"); return null }
        val u = uds ?: return null
        val cfg = config()
        val modules = listOf(0x726 to "BCM", 0x720 to "IPC", 0x7D0 to "APIM", 0x740 to "DDM", 0x741 to "PDM",
            0x727 to "ACM", 0x775 to "FCIM", 0x765 to "OCS")
        setPaused(true)
        try {
            suspend fun answers(bus: Bus, tx: Int): Boolean {
                val r = u.request(bus, tx, tx + 8, "22F188", 800)
                return r is UdsResult.Positive || r is UdsResult.Negative
            }
            report("Adapter: ${e.version}")
            report("Scanning HS-CAN…")
            e.runCommands(cfg.adapterProfile.hsCanCommands)
            val onHs = modules.filter { (tx, _) ->
                // force header/filter for HS without re-running bus commands
                answers(Bus.HS_CAN, tx)
            }.map { it.first }.toSet()
            report("HS-CAN modules: " + modules.filter { it.first in onHs }.joinToString { "${it.second} ${it.first.hex3()}" }.ifEmpty { "none" })
            val candidates = modules.filter { it.first !in onHs }
            if (candidates.isEmpty()) {
                report("All probed modules are on HS-CAN – this truck may have no MS-CAN modules (typical for 2022+ Ranger). Nothing to switch.")
                return null
            }
            for (cmds in listOf(cfg.adapterProfile.msCanCommands) + com.obdmagic.core.elm.AdapterProfile.MS_CAN_CANDIDATES) {
                report("Trying MS-CAN: ${cmds.joinToString(" ; ")}")
                if (!e.runCommands(cmds)) { report("  adapter rejected these commands"); continue }
                // runCommands invalidated the bus; mark as MS without re-running
                val profile = cfg.adapterProfile.copy(msCanCommands = cmds)
                val hits = candidates.filter { (tx, _) ->
                    val r = UdsClient(e) { profile }.request(Bus.MS_CAN, tx, tx + 8, "22F188", 800)
                    r is UdsResult.Positive || r is UdsResult.Negative
                }
                if (hits.isNotEmpty()) {
                    report("✔ MS-CAN works: " + hits.joinToString { "${it.second} ${it.first.hex3()}" })
                    return cmds
                }
                report("  no MS-CAN module answered")
            }
            report("✖ No command set reached MS-CAN modules.")
            return null
        } finally {
            e.invalidateState()
            e.selectBus(Bus.HS_CAN, config().adapterProfile)
            setPaused(false)
        }
    }

    // ---------------------------------------------------------------- As-Built configuration

    private val moduleBus = mutableMapOf<Int, Bus>()

    /** Modules must be awake (ignition ON) but the engine must NOT be running and the truck must stand still. */
    suspend fun engineOffCheck(): EngineCheck {
        val u = uds ?: return EngineCheck(false, "Not connected")
        val rpmR = u.request(Bus.HS_CAN, 0x7E0, 0x7E8, "010C", 1_500)
        if (rpmR !is UdsResult.Positive || rpmR.data.size < 4)
            return EngineCheck(false, "No answer from the engine ECU – switch the ignition ON (engine off)")
        val rpm = (((rpmR.data[2].toInt() and 0xFF) shl 8) or (rpmR.data[3].toInt() and 0xFF)) / 4.0
        if (rpm > 50) return EngineCheck(false, "Engine is running (${rpm.toInt()} rpm) – switch it off, ignition ON", rpm)
        val spR = u.request(Bus.HS_CAN, 0x7E0, 0x7E8, "010D", 1_500)
        val speed = (spR as? UdsResult.Positive)?.data?.getOrNull(2)?.toInt()?.and(0xFF)
            ?: return EngineCheck(false, "Vehicle speed unknown", rpm)
        if (speed > 0) return EngineCheck(false, "Vehicle is moving ($speed km/h)", rpm, speed)
        return EngineCheck(true, "Engine off, vehicle stationary", rpm, speed)
    }

    private suspend fun readBlock(s: AsBuiltSetting, bus: Bus): UdsResult =
        uds!!.request(bus, s.txId, s.rxId, "22%04X".format(s.did), 2_000)

    /** Reads the DID holding [s]; tries the preferred bus first, then the other one. */
    suspend fun readAsBuilt(s: AsBuiltSetting): AsBuiltReading {
        if (uds == null) return AsBuiltReading(s, null, null, "Not connected")
        setPaused(true)
        try {
            val order = listOfNotNull(moduleBus[s.txId], s.preferredBus) + Bus.entries
            var last = "no response"
            for (bus in order.distinct()) {
                when (val r = readBlock(s, bus)) {
                    is UdsResult.Positive -> {
                        moduleBus[s.txId] = bus
                        val data = r.data.copyOfRange(3, r.data.size)
                        log("As-Built ${s.address} (DID %04X on %s): %s".format(s.did, bus.name, data.toHex()))
                        return AsBuiltReading(s, bus, data, null)
                    }
                    is UdsResult.Negative -> { moduleBus[s.txId] = bus; return AsBuiltReading(s, bus, null, r.summary) }
                    is UdsResult.NoResponse -> last = r.summary
                }
            }
            return AsBuiltReading(s, null, null, "Module ${s.module} not found on HS-CAN or MS-CAN ($last)")
        } finally {
            elm?.selectBus(Bus.HS_CAN, config().adapterProfile)
            setPaused(false)
        }
    }

    /**
     * Writes a complete As-Built block. Refuses unless the engine is off and the module still
     * holds [expectedCurrent] (protects against stale screens). Verifies by reading back.
     */
    suspend fun writeAsBuilt(s: AsBuiltSetting, expectedCurrent: ByteArray, newData: ByteArray): Result<String> {
        if (!s.writable) return Result.failure(IllegalStateException("${s.label} is read-only"))
        val u = uds ?: return Result.failure(IllegalStateException("Not connected"))
        setPaused(true)
        try {
            val check = engineOffCheck()
            if (!check.ok) return Result.failure(IllegalStateException(check.reason))
            val bus = moduleBus[s.txId] ?: return Result.failure(IllegalStateException("Read the module first"))

            val now = readBlock(s, bus)
            if (now !is UdsResult.Positive) return Result.failure(IllegalStateException("Re-read failed: ${now.summary}"))
            val current = now.data.copyOfRange(3, now.data.size)
            if (!current.contentEquals(expectedCurrent))
                return Result.failure(IllegalStateException("Module data changed since it was read – read again"))
            if (newData.size != current.size) return Result.failure(IllegalStateException("Block length mismatch"))

            log("As-Built write ${s.address}: ${current.toHex()} → ${newData.toHex()}")
            val session = u.request(bus, s.txId, s.rxId, "1003", 2_000)
            if (session !is UdsResult.Positive) return Result.failure(IllegalStateException("Extended session refused: ${session.summary}"))
            val w = u.request(bus, s.txId, s.rxId, "2E%04X".format(s.did) + newData.toHex(""), 5_000)
            if (w !is UdsResult.Positive) {
                val hint = if (w is UdsResult.Negative && w.nrc == 0x33)
                    " – this module requires Ford security access, use FORScan for it" else ""
                return Result.failure(IllegalStateException("Write refused: ${w.summary}$hint"))
            }
            val back = readBlock(s, bus)
            if (back !is UdsResult.Positive || !back.data.copyOfRange(3, back.data.size).contentEquals(newData))
                return Result.failure(IllegalStateException("Write acknowledged but read-back differs – check in FORScan"))
            u.request(bus, s.txId, s.rxId, "1001", 1_000) // back to default session
            log("As-Built write ${s.address} verified")
            return Result.success("Written and verified. Switch the ignition off and on for the change to take effect.")
        } finally {
            elm?.selectBus(Bus.HS_CAN, config().adapterProfile)
            setPaused(false)
        }
    }

    private suspend fun loop() {
        while (coroutineContext.isActive) {
            try {
                connect()
                mainLoop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Connection error: ${e.message}")
                _state.update { it.copy(connection = ConnectionStatus.ERROR, lastError = e.message, ignitionOn = false) }
                elm?.close(); elm = null
                delay(5_000)
            }
        }
    }

    private suspend fun connect() {
        val cfg = config()
        _state.update { it.copy(connection = ConnectionStatus.CONNECTING, lastError = null) }
        log("Connecting to ${cfg.adapterName ?: cfg.adapterAddress ?: "adapter"}…")
        val t = transportFactory(cfg)
        val e = Elm327(t, ::log)
        elm = e
        val u = UdsClient(e) { config().adapterProfile }
        uds = u
        runner = ActionRunner(e, u, { config().adapterProfile }, ::log)
        val info = e.initialise(cfg.adapterProfile)
        e.selectBus(Bus.HS_CAN, cfg.adapterProfile)
        _state.update { it.copy(connection = ConnectionStatus.CONNECTED, adapterInfo = info, bus = Bus.HS_CAN, voltage = e.readVoltage()) }
    }

    private suspend fun mainLoop() {
        val e = elm!!
        var misses = 0
        while (coroutineContext.isActive) {
            // Handle queued manual requests first.
            while (true) { val r = requests.tryReceive().getOrNull() ?: break; r() }

            if (_state.value.paused) { delay(250); continue }
            val cfg = config()
            dpf.tempThresholdC = cfg.regenTempThresholdC

            if (!_state.value.ignitionOn) {
                if (probeIgnition()) {
                    misses = 0
                    log("Ignition ON detected")
                    _state.update { it.copy(ignitionOn = true, ignitionOffSince = null) }
                    if (_state.value.supportedPids == null) readSupportedPids()
                } else {
                    _state.update { it.copy(voltage = e.readVoltage(), ignitionOffSince = it.ignitionOffSince ?: System.currentTimeMillis()) }
                    withTimeoutOrNull(2_000) { requests.receive() }?.invoke()
                    continue
                }
            }

            if (!_state.value.actionsDoneThisCycle) {
                val auto = cfg.actions.filter { it.enabled && it.runAtStartup }
                if (auto.isNotEmpty()) {
                    log("Waiting ${cfg.startupDelayMs} ms for modules to wake up…")
                    delay(cfg.startupDelayMs)
                    executeActions(auto, manual = false)
                }
                _state.update { it.copy(actionsDoneThisCycle = true) }
            }

            val ok = pollOnce(cfg)
            if (ok) misses = 0 else misses++
            if (misses >= 3) {
                log("Ignition OFF (no ECU response)")
                dpf.reset()
                _state.update {
                    it.copy(ignitionOn = false, actionsDoneThisCycle = false, ignitionOffSince = System.currentTimeMillis(),
                        dpf = it.dpf.copy(state = com.obdmagic.core.dpf.RegenState.UNKNOWN))
                }
                misses = 0
                continue
            }
            withTimeoutOrNull(cfg.pollIntervalMs) { requests.receive() }?.invoke()
        }
    }

    /** Reads the mode 01 support bitmaps (0100, 0120, …) so unsupported PIDs are skipped. */
    private suspend fun readSupportedPids() {
        val u = uds ?: return
        val supported = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xC0) {
            val r = u.request(Bus.HS_CAN, 0x7E0, 0x7E8, "01%02X".format(base), 1_500)
            if (r !is UdsResult.Positive || r.data.size < 6) break
            supported += PidDecoder.supportedFromBitmap(base, r.data.copyOfRange(2, 6))
            if ((base + 0x20) !in supported) break
            base += 0x20
        }
        if (supported.isEmpty()) return
        log("PCM supports mode 01 PIDs: " + supported.sorted().joinToString(" ") { "%02X".format(it) })
        _state.update { it.copy(supportedPids = supported) }
    }

    private suspend fun probeIgnition(): Boolean {
        val r = uds!!.request(Bus.HS_CAN, 0x7E0, 0x7E8, "0100", 1_500)
        _state.update { it.copy(bus = elm?.currentBus) }
        return r is UdsResult.Positive
    }

    private suspend fun executeActions(actions: List<StartupAction>, manual: Boolean) {
        if (actions.isEmpty()) { log("No enabled actions"); return }
        val cfg = config()
        if (cfg.requireStationary && !manual) {
            val speed = uds!!.request(Bus.HS_CAN, 0x7E0, 0x7E8, "010D", 1_500)
            val kmh = (speed as? UdsResult.Positive)?.data?.getOrNull(2)?.toInt()?.and(0xFF)
            if (kmh == null || kmh > 0) {
                log("Startup actions skipped: vehicle ${if (kmh == null) "speed unknown" else "moving ($kmh km/h)"}")
                _state.update { it.copy(actionResults = actions.map { a -> ActionResult(a.id, a.name, false, "Skipped – vehicle not stationary") }) }
                return
            }
        }
        val results = actions.map { a ->
            try { runner!!.run(a) } catch (ex: CancellationException) { throw ex } catch (ex: Exception) {
                ActionResult(a.id, a.name, false, ex.message ?: "error")
            }
        }
        // Return to HS-CAN for polling.
        elm?.selectBus(Bus.HS_CAN, cfg.adapterProfile)
        _state.update { st ->
            val merged = (st.actionResults.filter { old -> results.none { it.actionId == old.actionId } } + results)
            st.copy(actionResults = merged, bus = elm?.currentBus)
        }
    }

    /** Polls all enabled PIDs once (grouped by bus and request). Returns true if the PCM answered. */
    private suspend fun pollOnce(cfg: AppConfig): Boolean {
        val u = uds!!
        val enabled = cfg.pids.filter { it.enabled }
        val values = _state.value.values.toMutableMap()
        var anyOk = false
        // Several PIDs can share one request (e.g. 018B) – query each request once.
        val groups = enabled.groupBy { Triple(it.bus, it.txId, it.request.uppercase()) }
            .entries.sortedBy { it.key.first.ordinal }
        for ((key, defs) in groups) {
            val (bus, tx, req) = key
            val supported = _state.value.supportedPids
            if (supported != null && tx == 0x7E0 && req.length == 4 && req.startsWith("01") && req.substring(2).toInt(16) !in supported) {
                for (d in defs) values[d.id] = PidDecoder.unsupported(d, "Not supported by this vehicle (PCM support list)")
                continue
            }
            val r = u.request(bus, tx, defs.first().rxId, req, 1_500)
            if (r is UdsResult.Positive) anyOk = true
            for (d in defs) values[d.id] = PidDecoder.decode(d, r)
        }
        if (elm?.currentBus != Bus.HS_CAN) elm?.selectBus(Bus.HS_CAN, cfg.adapterProfile)

        val roles = mutableMapOf<PidRole, Double>()
        for (d in enabled) {
            val v = values[d.id]?.value ?: continue
            if (d.role == PidRole.NONE) continue
            // Several exhaust sensors share a role – the hottest one matters for regen detection.
            val maxRoles = setOf(PidRole.EGT, PidRole.DPF_TEMP_IN, PidRole.DPF_TEMP_OUT)
            if (d.role !in roles || (d.role in maxRoles && v > roles[d.role]!!)) roles[d.role] = v
        }
        val status = dpf.update(roles)
        val prev = _state.value.dpf
        if (status.isRegenerating && !prev.isRegenerating) log("DPF regeneration STARTED (${status.source})")
        if (!status.isRegenerating && prev.isRegenerating) log("DPF regeneration finished")
        _state.update { it.copy(values = values, dpf = status, bus = elm?.currentBus) }
        return anyOk
    }

    companion object {
        fun describeTarget(tx: Int, rx: Int) = "${tx.hex3()}/${rx.hex3()}"
    }
}
