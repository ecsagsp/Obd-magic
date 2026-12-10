package com.obdmagic.core

import com.obdmagic.core.elm.ObdTransport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Minimal ELM327 simulator: responds to commands using a lookup function. */
class FakeElm(private val respond: (header: String?, cmd: String) -> String) : ObdTransport {
    override val description = "fake"
    private val out = Channel<ByteArray>(Channel.UNLIMITED)
    private val pending = StringBuilder()
    var header: String? = null
    val sent = mutableListOf<String>()

    override suspend fun write(data: ByteArray) {
        pending.append(String(data, Charsets.US_ASCII))
        while (true) {
            val i = pending.indexOf("\r")
            if (i < 0) break
            val cmd = pending.substring(0, i).trim()
            pending.delete(0, i + 1)
            sent += cmd
            val up = cmd.uppercase().replace(" ", "")
            if (up.startsWith("ATSH")) header = up.removePrefix("ATSH")
            val resp = when {
                up == "ATZ" -> "\r\rELM327 v1.5\r\r>"
                up == "STI" -> "?\r\r>"
                up.startsWith("AT") || up.startsWith("ST") -> respond(header, up).let { if (it == "NO DATA") "OK\r\r>" else it }
                else -> respond(header, up) + "\r\r>"
            }
            out.send(resp.toByteArray())
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? = withTimeoutOrNull(timeoutMs) { out.receive() }
    override suspend fun close() {}
}
