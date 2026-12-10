package com.obdmagic.core.pid

import com.obdmagic.core.pid.PidCategory.DPF
import com.obdmagic.core.pid.PidCategory.ENGINE
import com.obdmagic.core.pid.PidRole.*

/**
 * Default PID set.
 *
 * The DPF values use the standardised SAE J1979 diesel PIDs (0x7A, 0x7C, 0x78, 0x8B), which
 * emission-certified diesels like the Ranger (2.0 EcoBlue / 3.0 V6 / 2.2 & 3.2 TDCi) are
 * expected to support. PID 0x8B carries the official "DPF regeneration in progress" bit.
 *
 * Ford-specific DIDs (mode 22) are NOT publicly documented for the Ranger. The candidates below
 * are disabled by default and taken from community findings on other Ford diesels – verify them
 * with the DID scanner in the Console tab (reads are harmless; unsupported DIDs just return NRC 0x31).
 */
object DefaultPids {
    val all: List<PidDefinition> = listOf(
        // ---------- DPF (standard OBD-II) ----------
        PidDefinition("regen_active", "DPF regeneration active", "", DPF, REGEN_ACTIVE,
            request = "018B", formula = "bit(B,0)", decimals = 0,
            note = "SAE PID 8B byte B bit 0"),
        PidDefinition("regen_type", "Regeneration type active (1) / passive (0)", "", DPF, REGEN_TYPE_ACTIVE,
            request = "018B", formula = "bit(B,1)", decimals = 0),
        PidDefinition("regen_trigger", "Regen trigger (normalised soot load)", "%", DPF, REGEN_TRIGGER_PCT,
            request = "018B", formula = "C*100/255", decimals = 0,
            note = "0 % = clean, 100 % = regeneration threshold reached"),
        PidDefinition("regen_avg_time", "Avg time between regens", "min", DPF,
            request = "018B", formula = "u16(D,E)", decimals = 0),
        PidDefinition("regen_avg_dist", "Avg distance between regens", "km", DPF,
            request = "018B", formula = "u16(F,G)", decimals = 0),
        PidDefinition("dpf_dp", "DPF differential pressure", "kPa", DPF, DPF_DELTA_P,
            request = "017A", formula = "s16(B,C)/100", decimals = 2, availableIf = "bit(A,0)"),
        PidDefinition("dpf_p_in", "DPF inlet pressure", "kPa", DPF,
            request = "017A", formula = "u16(D,E)/100", decimals = 2, availableIf = "bit(A,1)"),
        PidDefinition("dpf_p_out", "DPF outlet pressure", "kPa", DPF,
            request = "017A", formula = "u16(F,G)/100", decimals = 2, availableIf = "bit(A,2)"),
        PidDefinition("dpf_t_in", "DPF inlet temperature", "°C", DPF, DPF_TEMP_IN,
            request = "017C", formula = "u16(B,C)/10-40", decimals = 0, availableIf = "bit(A,0)"),
        PidDefinition("dpf_t_out", "DPF outlet temperature", "°C", DPF, DPF_TEMP_OUT,
            request = "017C", formula = "u16(D,E)/10-40", decimals = 0, availableIf = "bit(A,1)"),
        // SAE numbering: sensor 1 is closest to the engine. On diesels with DOC + DPF the later
        // sensors normally sit at the DPF inlet / outlet – a regen shows as S2/S3 rising to 550–650 °C.
        PidDefinition("egt1", "Exhaust temp. S1 (turbo / DOC inlet)", "°C", DPF, EGT,
            request = "0178", formula = "u16(B,C)/10-40", decimals = 0, availableIf = "bit(A,0)"),
        PidDefinition("egt2", "Exhaust temp. S2 (≈ DPF inlet)", "°C", DPF, EGT,
            request = "0178", formula = "u16(D,E)/10-40", decimals = 0, availableIf = "bit(A,1)"),
        PidDefinition("egt3", "Exhaust temp. S3 (≈ DPF outlet)", "°C", DPF, EGT,
            request = "0178", formula = "u16(F,G)/10-40", decimals = 0, availableIf = "bit(A,2)"),
        PidDefinition("egt4", "Exhaust temp. S4", "°C", DPF, EGT,
            request = "0178", formula = "u16(H,I)/10-40", decimals = 0, availableIf = "bit(A,3)"),
        PidDefinition("pm_sensor", "Particulate matter sensor", "mg/m³", DPF,
            request = "0186", formula = "u16(B,C)/80", decimals = 2, availableIf = "bit(A,0)",
            note = "SAE PID 86 – PM sensor after the DPF (Euro 6). Rises if the filter leaks."),

        // ---------- DPF (Ford mode 22 candidates – unverified on Ranger) ----------
        PidDefinition("ford_soot_mass", "Soot mass (candidate DID 042C)", "g", DPF, SOOT_MASS_G,
            request = "22042C", formula = "u16(A,B)/100", decimals = 1, enabled = false,
            note = "Reported for Ford 6.7L Power Stroke; scaling uncertain. Verify on your truck."),
        PidDefinition("ford_dist_regen", "Distance since last regen (candidate DID 0434)", "km", DPF, DIST_SINCE_REGEN,
            request = "220434", formula = "u16(A,B)", decimals = 0, enabled = false,
            note = "Reported for Ford 6.7L Power Stroke. Verify on your truck."),

        // ---------- Engine ----------
        PidDefinition("rpm", "Engine speed", "rpm", ENGINE, ENGINE_RPM,
            request = "010C", formula = "u16(A,B)/4", decimals = 0),
        PidDefinition("speed", "Vehicle speed", "km/h", ENGINE, VEHICLE_SPEED,
            request = "010D", formula = "A", decimals = 0),
        PidDefinition("coolant", "Coolant temperature", "°C", ENGINE,
            request = "0105", formula = "A-40", decimals = 0),
        PidDefinition("load", "Engine load", "%", ENGINE,
            request = "0104", formula = "A*100/255", decimals = 0),
        PidDefinition("ecu_v", "Control module voltage", "V", ENGINE,
            request = "0142", formula = "u16(A,B)/1000", decimals = 2),
    )
}
