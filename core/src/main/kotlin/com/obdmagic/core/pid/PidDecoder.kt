package com.obdmagic.core.pid

import com.obdmagic.core.uds.UdsResult
import com.obdmagic.core.util.Hex
import java.util.concurrent.ConcurrentHashMap

object PidDecoder {
    private val cache = ConcurrentHashMap<String, Formula>()

    fun formula(src: String): Formula = cache.getOrPut(src) { Formula.compile(src) }

    /** Strips the positive response SID and the echoed request parameters. */
    fun payload(request: String, response: ByteArray): ByteArray {
        val reqLen = Hex.parse(request).size
        return if (response.size >= reqLen) response.copyOfRange(reqLen, response.size) else ByteArray(0)
    }

    fun decode(def: PidDefinition, result: UdsResult): PidValue = when (result) {
        is UdsResult.Positive -> try {
            val data = payload(def.request, result.data)
            if (def.availableIf.isNotBlank() && formula(def.availableIf).evaluate(data) == 0.0) {
                unsupported(def, "Sensor not fitted / not reported by the ECU")
            } else {
                val v = formula(def.formula).evaluate(data)
                PidValue(def.id, v, format(v, def.decimals))
            }
        } catch (e: Exception) {
            PidValue(def.id, null, "—", e.message)
        }
        is UdsResult.Negative ->
            if (result.nrc == 0x31 || result.nrc == 0x11 || result.nrc == 0x12) unsupported(def, "Not supported by this vehicle (${result.summary})")
            else PidValue(def.id, null, "—", result.summary)
        else -> PidValue(def.id, null, "—", result.summary)
    }

    fun unsupported(def: PidDefinition, why: String) = PidValue(def.id, null, "n/a", why, unsupported = true)

    /** Parses mode 01 "supported PIDs" bitmaps (responses to 0100, 0120, …). */
    fun supportedFromBitmap(base: Int, bitmap: ByteArray): Set<Int> {
        val out = mutableSetOf<Int>()
        for (i in 0 until 32) {
            val byte = bitmap.getOrNull(i / 8)?.toInt() ?: continue
            if ((byte shr (7 - i % 8)) and 1 == 1) out += base + i + 1
        }
        return out
    }

    fun format(v: Double, decimals: Int): String =
        if (v.isNaN()) "—" else "%.${decimals.coerceIn(0, 4)}f".format(v)
}
