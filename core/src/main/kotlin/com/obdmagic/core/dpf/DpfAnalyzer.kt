package com.obdmagic.core.dpf

import com.obdmagic.core.pid.PidRole

enum class RegenState { UNKNOWN, IDLE, ACTIVE, LIKELY_ACTIVE }

data class RegenEvent(val startedAt: Long, val endedAt: Long?, val source: String, val maxTempC: Double?)

data class DpfStatus(
    val state: RegenState = RegenState.UNKNOWN,
    /** How the state was determined (ECU flag or temperature heuristic). */
    val source: String = "",
    val activeSince: Long? = null,
    val history: List<RegenEvent> = emptyList(),
) {
    val isRegenerating get() = state == RegenState.ACTIVE || state == RegenState.LIKELY_ACTIVE
}

/**
 * Determines whether a DPF regeneration is running.
 * 1. If the ECU reports the regen flag (SAE PID 8B or a configured Ford DID) that is authoritative.
 * 2. Otherwise fall back to a temperature heuristic: DPF inlet / EGT above the threshold for
 *    several consecutive samples while the engine runs (normal diesel exhaust rarely exceeds
 *    ~400 °C at the DPF; active regeneration drives it to 550–650 °C).
 */
class DpfAnalyzer(var tempThresholdC: Double = 450.0, private val heuristicSamples: Int = 3) {
    private var hotSamples = 0
    private var status = DpfStatus()
    private var maxTemp: Double? = null

    fun reset() {
        hotSamples = 0
        status = status.copy(state = RegenState.UNKNOWN, activeSince = null, source = "")
    }

    fun update(values: Map<PidRole, Double>, now: Long = System.currentTimeMillis()): DpfStatus {
        val flag = values[PidRole.REGEN_ACTIVE]
        val temp = listOfNotNull(values[PidRole.DPF_TEMP_IN], values[PidRole.EGT]).maxOrNull()
        val rpm = values[PidRole.ENGINE_RPM]

        val (newState, source) = when {
            flag != null -> (if (flag >= 0.5) RegenState.ACTIVE else RegenState.IDLE) to "ECU regeneration flag"
            temp != null -> {
                if (temp >= tempThresholdC && (rpm == null || rpm > 400)) hotSamples++ else hotSamples = 0
                (if (hotSamples >= heuristicSamples) RegenState.LIKELY_ACTIVE else RegenState.IDLE) to
                    "temperature ≥ ${tempThresholdC.toInt()} °C heuristic"
            }
            else -> RegenState.UNKNOWN to "no DPF data"
        }

        val wasActive = status.isRegenerating
        val nowActive = newState == RegenState.ACTIVE || newState == RegenState.LIKELY_ACTIVE
        var history = status.history
        var since = status.activeSince
        if (nowActive) {
            maxTemp = listOfNotNull(maxTemp, temp).maxOrNull()
            if (!wasActive) {
                since = now
                history = (history + RegenEvent(now, null, source, temp)).takeLast(50)
            } else if (history.isNotEmpty()) {
                history = history.dropLast(1) + history.last().copy(maxTempC = maxTemp)
            }
        } else if (wasActive) {
            if (history.isNotEmpty()) history = history.dropLast(1) + history.last().copy(endedAt = now, maxTempC = maxTemp)
            since = null
            maxTemp = null
        }
        status = DpfStatus(newState, source, since, history)
        return status
    }
}
