package com.obdmagic.core.elm

import java.io.ByteArrayOutputStream

class CanMessage(val id: Int, val data: ByteArray) {
    override fun toString(): String = "%03X: %s".format(id, data.joinToString(" ") { "%02X".format(it) })
}

/**
 * Reassembles ISO 15765-2 (ISO-TP) messages from ELM327 output produced with ATH1 + ATCAF1.
 * With headers enabled the ELM prints every frame including its PCI byte, e.g.
 *   7E8 10 14 62 F1 88 4A 42 33
 *   7E8 21 54 2D 31 34 43 30 32
 */
object IsoTp {
    private val HEX_TOKEN = Regex("^[0-9A-Fa-f]+$")

    fun parseFrame(line: String): Pair<Int, ByteArray>? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        var tokens = trimmed.split(Regex("\\s+"))
        if (!tokens.all { HEX_TOKEN.matches(it) }) return null

        // Output without spaces (ATS0): "7E8064162..." -> split manually.
        if (tokens.size == 1) {
            val t = tokens[0]
            if (t.length < 5) return null
            val idLen = if (t.length % 2 == 1) 3 else 8
            val rest = t.substring(idLen)
            tokens = listOf(t.substring(0, idLen)) + rest.chunked(2)
        }

        return when {
            tokens[0].length == 3 -> {
                val id = tokens[0].toInt(16)
                id to tokens.drop(1).map { it.toInt(16).toByte() }.toByteArray()
            }
            tokens[0].length == 8 -> {
                val id = tokens[0].toLong(16).toInt()
                id to tokens.drop(1).map { it.toInt(16).toByte() }.toByteArray()
            }
            // 29-bit with spaces: "18 DA F1 10 ..."
            tokens[0].length == 2 && tokens.size >= 5 -> {
                val id = tokens.take(4).joinToString("").toLong(16).toInt()
                id to tokens.drop(4).map { it.toInt(16).toByte() }.toByteArray()
            }
            else -> null
        }
    }

    fun reassemble(lines: List<String>): List<CanMessage> {
        val out = mutableListOf<CanMessage>()
        val partial = mutableMapOf<Int, Pair<Int, ByteArrayOutputStream>>()

        for (line in lines) {
            val (id, bytes) = parseFrame(line) ?: continue
            if (bytes.isEmpty()) continue
            val b0 = bytes[0].toInt() and 0xFF
            when (b0 shr 4) {
                0x0 -> { // single frame
                    val len = b0 and 0x0F
                    if (len in 1..(bytes.size - 1)) out += CanMessage(id, bytes.copyOfRange(1, 1 + len))
                }
                0x1 -> { // first frame
                    if (bytes.size < 2) continue
                    val len = ((b0 and 0x0F) shl 8) or (bytes[1].toInt() and 0xFF)
                    val buf = ByteArrayOutputStream()
                    buf.write(bytes, 2, bytes.size - 2)
                    partial[id] = len to buf
                }
                0x2 -> { // consecutive frame
                    val (len, buf) = partial[id] ?: continue
                    buf.write(bytes, 1, bytes.size - 1)
                    if (buf.size() >= len) {
                        out += CanMessage(id, buf.toByteArray().copyOf(len))
                        partial.remove(id)
                    }
                }
                else -> Unit // flow control or garbage
            }
        }
        // Emit incomplete messages too (better than nothing for diagnostics)
        partial.forEach { (id, p) -> out += CanMessage(id, p.second.toByteArray()) }
        return out
    }
}
