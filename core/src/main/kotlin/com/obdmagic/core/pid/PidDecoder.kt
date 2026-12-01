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
            val v = formula(def.formula).evaluate(payload(def.request, result.data))
            PidValue(def.id, v, format(v, def.decimals))
        } catch (e: Exception) {
            PidValue(def.id, null, "—", e.message)
        }
        else -> PidValue(def.id, null, "—", result.summary)
    }

    fun format(v: Double, decimals: Int): String =
        if (v.isNaN()) "—" else "%.${decimals.coerceIn(0, 4)}f".format(v)
}
