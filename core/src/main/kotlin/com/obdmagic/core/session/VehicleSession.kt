package com.obdmagic.core.session

import com.obdmagic.core.actions.ActionResult
import com.obdmagic.core.actions.ActionRunner
import com.obdmagic.core.actions.StartupAction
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
            val r = u.request(bus, tx, defs.first().rxId, req, 1_500)
            if (r is UdsResult.Positive) anyOk = true
            for (d in defs) values[d.id] = PidDecoder.decode(d, r)
        }
        if (elm?.currentBus != Bus.HS_CAN) elm?.selectBus(Bus.HS_CAN, cfg.adapterProfile)

        val roles = mutableMapOf<PidRole, Double>()
        for (d in enabled) {
            val v = values[d.id]?.value ?: continue
            if (d.role != PidRole.NONE && d.role !in roles) roles[d.role] = v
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
