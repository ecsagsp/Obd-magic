package com.obdmagic.core.elm

import com.obdmagic.core.util.hex3
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * ELM327 / STN command layer. All access is serialised through a mutex so the polling loop,
 * startup actions and the manual console can share one adapter safely.
 */
class Elm327(
    private val transport: ObdTransport,
    private val log: (String) -> Unit = {},
) {
    private val mutex = Mutex()
    private val rx = StringBuilder()

    var currentBus: Bus? = null
        private set
    private var currentHeader: Int? = null
    private var currentFilter: Int? = null
    var version: String = "?"
        private set

    companion object {
        val ERROR_MARKERS = listOf(
            "NO DATA", "CAN ERROR", "BUS INIT", "BUS BUSY", "BUS ERROR", "UNABLE TO CONNECT",
            "STOPPED", "BUFFER FULL", "FB ERROR", "DATA ERROR", "LV RESET", "ACT ALERT", "ERR",
        )
        private const val PROMPT = '>'
    }

    /** Sends one command and returns the cleaned response lines (prompt, echo and blanks removed). */
    suspend fun command(cmd: String, timeoutMs: Long = 2_000): List<String> = mutex.withLock {
        rawCommandLocked(cmd, timeoutMs)
    }

    private suspend fun rawCommandLocked(cmd: String, timeoutMs: Long): List<String> {
        rx.setLength(0)
        // Drain anything stale that may be sitting in the pipe.
        while (true) {
            val stale = transport.read(1) ?: break
            if (stale.isEmpty()) break
        }
        transport.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val raw = readUntilPrompt(timeoutMs) ?: throw ObdException("Timeout waiting for response to '$cmd'")
        return cleanResponse(raw, cmd)
    }

    private suspend fun readUntilPrompt(timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val idx = rx.indexOf(PROMPT)
            if (idx >= 0) {
                val text = rx.substring(0, idx)
                rx.delete(0, idx + 1)
                return text
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            val chunk = transport.read(remaining) ?: continue
            rx.append(String(chunk, Charsets.US_ASCII))
        }
    }

    fun cleanResponse(raw: String, cmd: String): List<String> =
        raw.replace("\u0000", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.equals(cmd, ignoreCase = true) || it.replace(" ", "").equals(cmd.replace(" ", ""), true) }
            .filterNot { it.startsWith("SEARCHING", ignoreCase = true) }

    /** Full reset and initialisation. Returns the adapter identification string. */
    suspend fun initialise(profile: AdapterProfile): String {
        currentBus = null; currentHeader = null; currentFilter = null
        val id = try {
            command("ATZ", 5_000)
        } catch (e: ObdException) {
            // Some clones don't answer ATZ quickly; try a warm start.
            command("ATWS", 5_000)
        }
        version = id.lastOrNull { it.contains("ELM", true) || it.contains("STN", true) || it.contains("v", true) } ?: id.joinToString(" ")
        for (c in profile.initCommands) expectOk(c)
        try {
            val sti = command("STI", 1_000).firstOrNull()
            if (sti != null && sti != "?") version = "$version / $sti"
        } catch (_: ObdException) { /* not an STN device */ }
        log("Adapter: $version")
        return version
    }

    /** Forget cached bus/header state (e.g. after manual console commands). */
    fun invalidateState() {
        currentBus = null; currentHeader = null; currentFilter = null
    }

    /** Returns false (and logs) if the adapter answered "?" (unknown command). */
    suspend fun expectOk(cmd: String): Boolean {
        val r = command(cmd)
        if (r.any { it == "?" }) { log("Adapter rejected '$cmd'"); return false }
        return true
    }

    /** Runs a raw command list (used by MS-CAN detection). Forgets cached bus state. */
    suspend fun runCommands(cmds: List<String>): Boolean {
        invalidateState()
        var ok = true
        for (c in cmds) ok = expectOk(c) && ok
        return ok
    }

    /** Switches between HS-CAN and MS-CAN using the profile's commands. */
    suspend fun selectBus(bus: Bus, profile: AdapterProfile) {
        if (currentBus == bus) return
        for (c in profile.commandsFor(bus)) expectOk(c)
        currentBus = bus
        currentHeader = null
        currentFilter = null
        log("Bus -> ${bus.name}")
    }

    /** Configures the transmit header, receive filter and ISO-TP flow control for a physical ECU. */
    suspend fun setTarget(txId: Int, rxId: Int) {
        if (currentHeader != txId) {
            expectOk("ATSH ${txId.hex3()}")
            expectOk("ATFCSH ${txId.hex3()}")
            expectOk("ATFCSD 30 00 00")
            expectOk("ATFCSM 1")
            currentHeader = txId
        }
        if (currentFilter != rxId) {
            expectOk("ATCRA ${rxId.hex3()}")
            currentFilter = rxId
        }
    }

    /** Sends a diagnostic request (hex, without PCI) and returns reassembled ISO-TP messages. */
    suspend fun request(hex: String, timeoutMs: Long = 2_000): Pair<List<CanMessage>, List<String>> {
        val lines = command(hex.replace(" ", ""), timeoutMs)
        return IsoTp.reassemble(lines) to lines
    }

    /** Sends a single raw 8-byte CAN frame without ISO-TP formatting and without waiting for replies. */
    suspend fun sendRawFrame(txId: Int, dataHex: String) {
        expectOk("ATCAF0")
        expectOk("ATR0")
        expectOk("ATSH ${txId.hex3()}")
        currentHeader = null
        try {
            command(dataHex.replace(" ", ""), 1_000)
        } finally {
            expectOk("ATR1")
            expectOk("ATCAF1")
        }
    }

    suspend fun readVoltage(): Double? = try {
        command("ATRV", 1_000).firstOrNull()?.removeSuffix("V")?.trim()?.toDoubleOrNull()
    } catch (_: ObdException) {
        null
    }

    /**
     * Monitors all traffic (ATMA) on the current bus for [durationMs]. Note: Ford vehicles with a
     * gateway module (most 2019+ models incl. the 2022+ Ranger) only forward diagnostic traffic to
     * the OBD port, so you may see little or nothing here.
     */
    suspend fun monitor(durationMs: Long, onLine: (String) -> Unit) = mutex.withLock {
        rx.setLength(0)
        expectOkLocked("ATCRA")  // clear receive filter
        currentFilter = null
        transport.write("ATMA\r".toByteArray(Charsets.US_ASCII))
        val end = System.currentTimeMillis() + durationMs
        val line = StringBuilder()
        while (System.currentTimeMillis() < end) {
            val chunk = transport.read(end - System.currentTimeMillis()) ?: continue
            for (c in String(chunk, Charsets.US_ASCII)) {
                if (c == '\r' || c == '\n') {
                    if (line.isNotBlank()) onLine(line.toString().trim())
                    line.setLength(0)
                } else if (c != '>') line.append(c)
            }
        }
        // Any character stops monitoring.
        transport.write("\r".toByteArray(Charsets.US_ASCII))
        readUntilPrompt(2_000)
        rx.setLength(0)
    }

    private suspend fun expectOkLocked(cmd: String) {
        rawCommandLocked(cmd, 2_000)
    }

    suspend fun close() {
        try { transport.close() } catch (_: Exception) {}
    }
}

fun List<String>.firstError(): String? =
    firstOrNull { line -> line == "?" || Elm327.ERROR_MARKERS.any { line.contains(it, ignoreCase = true) } }
