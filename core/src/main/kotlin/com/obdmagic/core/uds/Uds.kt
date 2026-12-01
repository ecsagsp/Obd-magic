package com.obdmagic.core.uds

import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.elm.Bus
import com.obdmagic.core.elm.Elm327
import com.obdmagic.core.elm.ObdException
import com.obdmagic.core.elm.firstError
import com.obdmagic.core.util.Hex
import com.obdmagic.core.util.hex2
import com.obdmagic.core.util.toHex

sealed class UdsResult {
    abstract val summary: String

    class Positive(val data: ByteArray) : UdsResult() {
        override val summary get() = "OK ${data.toHex()}"
    }

    class Negative(val service: Int, val nrc: Int) : UdsResult() {
        override val summary get() = "NRC 0x${nrc.hex2()} (${Nrc.describe(nrc)}) for service 0x${service.hex2()}"
    }

    class NoResponse(val detail: String) : UdsResult() {
        override val summary get() = "No response${if (detail.isNotBlank()) ": $detail" else ""}"
    }
}

object Nrc {
    private val names = mapOf(
        0x10 to "general reject",
        0x11 to "service not supported",
        0x12 to "sub-function not supported",
        0x13 to "incorrect message length",
        0x14 to "response too long",
        0x22 to "conditions not correct",
        0x24 to "request sequence error",
        0x31 to "request out of range / DID not supported",
        0x33 to "security access denied",
        0x35 to "invalid key",
        0x36 to "exceeded number of attempts",
        0x37 to "required time delay not expired",
        0x72 to "general programming failure",
        0x78 to "response pending",
        0x7E to "sub-function not supported in active session",
        0x7F to "service not supported in active session",
    )

    fun describe(nrc: Int) = names[nrc] ?: "unknown"
}

/** Thin UDS / OBD-II request helper on top of [Elm327]. */
class UdsClient(
    private val elm: Elm327,
    private val profile: () -> AdapterProfile,
) {
    suspend fun request(bus: Bus, txId: Int, rxId: Int, requestHex: String, timeoutMs: Long = 2_000): UdsResult {
        val req = Hex.parse(requestHex)
        return try {
            elm.selectBus(bus, profile())
            elm.setTarget(txId, rxId)
            val (messages, lines) = elm.request(requestHex, timeoutMs)
            val sid = req[0].toInt() and 0xFF
            val relevant = messages
                .filter { it.id == rxId }
                .filterNot { m -> // drop "response pending"
                    m.data.size >= 3 && (m.data[0].toInt() and 0xFF) == 0x7F && (m.data[2].toInt() and 0xFF) == 0x78
                }
            val positive = relevant.firstOrNull { it.data.isNotEmpty() && (it.data[0].toInt() and 0xFF) == sid + 0x40 }
            if (positive != null) return UdsResult.Positive(positive.data)
            val negative = relevant.firstOrNull { it.data.size >= 3 && (it.data[0].toInt() and 0xFF) == 0x7F }
            if (negative != null) return UdsResult.Negative(negative.data[1].toInt() and 0xFF, negative.data[2].toInt() and 0xFF)
            UdsResult.NoResponse(lines.firstError() ?: lines.joinToString(" | "))
        } catch (e: ObdException) {
            UdsResult.NoResponse(e.message ?: "error")
        }
    }
}
