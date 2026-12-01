package com.obdmagic.core.util

object Hex {
    private val HEX_CHARS = Regex("^[0-9A-Fa-f]*$")

    /** Removes whitespace and an optional "0x" prefix. */
    fun normalize(s: String): String = s.replace(Regex("\\s+"), "").removePrefix("0x").removePrefix("0X").uppercase()

    fun isValid(s: String): Boolean {
        val n = normalize(s)
        return n.isNotEmpty() && n.length % 2 == 0 && HEX_CHARS.matches(n)
    }

    fun parse(s: String): ByteArray {
        val n = normalize(s)
        require(n.length % 2 == 0 && HEX_CHARS.matches(n)) { "Invalid hex string: '$s'" }
        return ByteArray(n.length / 2) { i -> n.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun format(bytes: ByteArray, separator: String = " "): String =
        bytes.joinToString(separator) { "%02X".format(it.toInt() and 0xFF) }

    fun parseId(s: String): Int = normalize(s).toInt(16)
}

fun Int.hex3(): String = "%03X".format(this)
fun Int.hex2(): String = "%02X".format(this and 0xFF)
fun ByteArray.u(i: Int): Int = this[i].toInt() and 0xFF
fun ByteArray.toHex(separator: String = " "): String = Hex.format(this, separator)
