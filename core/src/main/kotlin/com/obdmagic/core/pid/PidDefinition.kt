package com.obdmagic.core.pid

import com.obdmagic.core.elm.Bus
import kotlinx.serialization.Serializable

@Serializable
enum class PidCategory { DPF, ENGINE, OTHER }

/** Semantic meaning used by the DPF dashboard and the regeneration detector. */
@Serializable
enum class PidRole {
    NONE,
    REGEN_ACTIVE,        // non-zero = regeneration running
    REGEN_TYPE_ACTIVE,   // 1 = active (fuel-injected) regen, 0 = passive
    SOOT_LOAD_PCT,
    SOOT_MASS_G,
    DPF_DELTA_P,
    DPF_TEMP_IN,
    DPF_TEMP_OUT,
    EGT,
    DIST_SINCE_REGEN,
    REGEN_TRIGGER_PCT,
    VEHICLE_SPEED,
    ENGINE_RPM,
}

@Serializable
data class PidDefinition(
    val id: String,
    val name: String,
    val unit: String = "",
    val category: PidCategory = PidCategory.OTHER,
    val role: PidRole = PidRole.NONE,
    val bus: Bus = Bus.HS_CAN,
    val txId: Int = 0x7E0,
    val rxId: Int = 0x7E8,
    /** Full request in hex, e.g. "017C" (OBD mode 01) or "22F48B" (UDS ReadDataByIdentifier). */
    val request: String,
    /** See [Formula]. Variables start at the first byte after the echoed request. */
    val formula: String,
    val decimals: Int = 1,
    val enabled: Boolean = true,
    val note: String = "",
    /**
     * Optional formula on the same payload; if it evaluates to 0 the ECU says this value is not
     * fitted (e.g. "bit(A,1)" = support bit for sensor 2 in SAE PIDs 78/7A/7C).
     */
    val availableIf: String = "",
)

data class PidValue(
    val pidId: String,
    val value: Double?,
    val display: String,
    val error: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    /** The vehicle does not provide this value (PID not supported or sensor not fitted). */
    val unsupported: Boolean = false,
)
