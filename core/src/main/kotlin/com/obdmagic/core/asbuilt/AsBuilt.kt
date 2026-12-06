package com.obdmagic.core.asbuilt

import com.obdmagic.core.elm.Bus
import com.obdmagic.core.util.hex2
import com.obdmagic.core.util.hex3
import kotlinx.serialization.Serializable

/**
 * One FORScan-style As-Built field, e.g. `7D0-09-02  xxxx xxxx *x--  Bit2`.
 *
 * Mapping used (FORScan / UCDS convention):
 *  - block NN  -> UDS DataIdentifier 0xDE00 + (NN - 1)   (7D0-01 = DE00, 7D0-09 = DE08)
 *  - line  LL  -> 5 data bytes starting at (LL - 1) * 5 within that DID
 *  - the trailing two characters of a FORScan line are a display checksum and are not
 *    part of the module data
 *  - in the mask, each character is one hex digit (nibble) of the line; `*` marks the
 *    nibble(s) holding the setting
 *  - "BitN" = bit with value N inside the marked nibble (1, 2, 4 or 8); "All" = whole nibble(s)
 */
@Serializable
data class AsBuiltSetting(
    val id: String,
    val module: String,
    val txId: Int,
    val label: String,
    val block: Int,
    val line: Int,
    val lineMask: String,
    val bitSpec: String,
    /** Value written (inside the field, unshifted) for the "set" state. For BitN this is N. */
    val setValue: Int = 1,
    val meaningSet: String,
    val meaningClear: String,
    val writable: Boolean = true,
    val preferredBus: Bus = Bus.HS_CAN,
    val note: String = "",
) {
    val rxId: Int get() = txId + 8
    val did: Int get() = 0xDE00 + (block - 1)
    val address: String get() = "%s-%02X-%02X".format(txId.hex3(), block, line)
    val field: AsBuiltField get() = AsBuiltField.parse(line, lineMask, bitSpec, setValue)
    val key: String get() = "${txId.hex3()}:%04X".format(did)
}

/** Resolved position of a setting inside the DID data. */
data class AsBuiltField(val byteIndex: Int, val mask: Int, val setBits: Int) {
    fun get(data: ByteArray): Int = (data[byteIndex].toInt() and 0xFF) and mask
    fun isSet(data: ByteArray): Boolean = get(data) == setBits
    fun isClear(data: ByteArray): Boolean = get(data) == 0

    fun apply(data: ByteArray, set: Boolean): ByteArray {
        require(byteIndex < data.size) { "Block too short (${data.size} bytes) for byte $byteIndex" }
        val out = data.copyOf()
        val b = out[byteIndex].toInt() and 0xFF
        out[byteIndex] = ((b and mask.inv()) or (if (set) setBits else 0)).toByte()
        return out
    }

    companion object {
        fun parse(line: Int, lineMask: String, bitSpec: String, setValue: Int): AsBuiltField {
            require(line >= 1) { "line must be ≥ 1" }
            val m = lineMask.replace(" ", "").lowercase()
            val stars = m.indices.filter { m[it] == '*' }
            require(stars.isNotEmpty()) { "mask '$lineMask' has no '*'" }
            require(stars.last() < 10) { "mask '$lineMask': '*' in checksum position" }
            val firstByte = stars.first() / 2
            require(stars.all { it / 2 == firstByte }) { "mask '$lineMask': field spans several bytes" }
            var nibbleMask = 0
            stars.forEach { nibbleMask = nibbleMask or (if (it % 2 == 0) 0xF0 else 0x0F) }
            val shift = if (nibbleMask == 0x0F) 0 else if (nibbleMask == 0xF0) 4 else 0
            val spec = bitSpec.trim().lowercase()
            val (mask, setBits) = if (spec.startsWith("bit")) {
                val weight = spec.removePrefix("bit").trim().toInt()
                require(weight in listOf(1, 2, 4, 8)) { "Bit value must be 1, 2, 4 or 8" }
                require(nibbleMask != 0xFF) { "BitN needs a single-nibble mask" }
                (weight shl shift) to (weight shl shift)
            } else {
                nibbleMask to ((setValue shl shift) and nibbleMask)
            }
            return AsBuiltField((line - 1) * 5 + firstByte, mask, setBits)
        }
    }
}

object AsBuiltFormat {
    /** Formats one line the way FORScan shows it (checksum replaced by "--"). */
    fun line(s: AsBuiltSetting, data: ByteArray): String {
        val start = (s.line - 1) * 5
        val hex = (0 until 5).joinToString("") { i -> data.getOrNull(start + i)?.toInt()?.hex2() ?: "  " }
        return "${s.address}  ${hex.substring(0, 4)} ${hex.substring(4, 8)} ${hex.substring(8, 10)}--"
    }

    /** The nibble(s) containing the field, in binary, e.g. "0110". */
    fun bits(data: ByteArray, field: AsBuiltField): String {
        val b = data.getOrNull(field.byteIndex)?.toInt()?.and(0xFF) ?: return "----"
        return when {
            field.mask and 0x0F == 0 -> (b shr 4).toString(2).padStart(4, '0')
            field.mask and 0xF0 == 0 -> (b and 0x0F).toString(2).padStart(4, '0')
            else -> b.toString(2).padStart(8, '0')
        }
    }
}

/** Auto start-stop related entries as supplied for the Ranger. */
object DefaultAsBuilt {
    val all = listOf(
        AsBuiltSetting("apim_ass_disabled", "APIM (SYNC)", 0x7D0, "Auto Stop Start – disabled flag",
            block = 0x09, line = 0x02, lineMask = "xxxx xxxx *x--", bitSpec = "Bit2", setValue = 2,
            meaningSet = "Auto start-stop DISABLED", meaningClear = "Auto start-stop enabled (factory)"),
        AsBuiltSetting("apim_ss_option", "APIM (SYNC)", 0x7D0, "Start/Stop option (menu)",
            block = 0x01, line = 0x02, lineMask = "xxxx *xxx xx--", bitSpec = "Bit1", setValue = 1,
            meaningSet = "Start/Stop option present", meaningClear = "Start/Stop option not present"),
        AsBuiltSetting("ipc_ass", "IPC (cluster)", 0x720, "Auto Stop Start",
            block = 0x01, line = 0x01, lineMask = "xxxx *xxx xx--", bitSpec = "Bit2", setValue = 2,
            meaningSet = "Auto start-stop enabled", meaningClear = "Auto start-stop not enabled"),
        AsBuiltSetting("ddm_ss", "DDM (driver door)", 0x740, "Stop / Start",
            block = 0x06, line = 0x01, lineMask = "xxxx xxxx x*--", bitSpec = "All", setValue = 1,
            meaningSet = "1 = enabled", meaningClear = "0 = disabled", preferredBus = Bus.MS_CAN),
        AsBuiltSetting("pdm_ss", "PDM (passenger door)", 0x741, "Stop / Start",
            block = 0x06, line = 0x01, lineMask = "xxxx xxxx x*--", bitSpec = "All", setValue = 1,
            meaningSet = "1 = enabled", meaningClear = "0 = disabled", preferredBus = Bus.MS_CAN),
        AsBuiltSetting("pscm_ss", "PSCM (steering)", 0x730, "Start Stop (steering angle inhibit)",
            block = 0x03, line = 0x01, lineMask = "xxxx xxxx **--", bitSpec = "All", setValue = 0,
            meaningSet = "00", meaningClear = "00", writable = false,
            note = "Read-only: changing the steering module to fake steering activity is not supported."),
    )
}
