package com.obdmagic.core.actions

import com.obdmagic.core.elm.Bus
import com.obdmagic.core.util.Hex
import kotlinx.serialization.Serializable

/**
 * A user-defined sequence of diagnostic commands sent to one module, typically at every ignition
 * cycle (e.g. to switch off the speed-limit warning / ISA).
 *
 * The [script] is a small line-based language so it is easy to edit on a phone:
 *
 *     # comment
 *     uds 10 03                 # UDS request; must get a positive response
 *     uds 2E XX XX 00 expect 6E # check the response starts with these bytes
 *     uds 31 01 AB CD optional  # failure does not abort the action
 *     raw 01 02 03 04 05 06 07 08 x3 every 100   # raw CAN frame (no ISO-TP), 3 times, 100 ms apart
 *     delay 500                 # wait 500 ms
 */
@Serializable
data class StartupAction(
    val id: String,
    val name: String,
    val description: String = "",
    val enabled: Boolean = false,
    val runAtStartup: Boolean = true,
    val bus: Bus = Bus.HS_CAN,
    val txId: Int,
    val rxId: Int,
    val script: String,
)

sealed class Step {
    abstract val line: Int
    data class Uds(override val line: Int, val hex: String, val expect: String?, val optional: Boolean) : Step()
    data class Raw(override val line: Int, val hex: String, val times: Int, val everyMs: Long) : Step()
    data class Delay(override val line: Int, val ms: Long) : Step()
}

class ScriptError(val line: Int, message: String) : Exception("Line $line: $message")

object ActionScript {
    fun parse(script: String): List<Step> {
        val steps = mutableListOf<Step>()
        script.lines().forEachIndexed { i, rawLine ->
            val lineNo = i + 1
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val words = line.split(Regex("\\s+"))
            when (words[0].lowercase()) {
                "uds" -> {
                    val optional = words.any { it.equals("optional", true) }
                    val expectIdx = words.indexOfFirst { it.equals("expect", true) }
                    val endIdx = listOf(expectIdx, words.indexOfFirst { it.equals("optional", true) })
                        .filter { it > 0 }.minOrNull() ?: words.size
                    val hex = words.subList(1, endIdx).joinToString("")
                    checkHex(lineNo, hex)
                    val expect = if (expectIdx > 0) {
                        val e = words.drop(expectIdx + 1).takeWhile { !it.equals("optional", true) }.joinToString("")
                        checkHex(lineNo, e); e
                    } else null
                    steps += Step.Uds(lineNo, Hex.normalize(hex), expect?.let { Hex.normalize(it) }, optional)
                }
                "raw" -> {
                    var times = 1
                    var every = 50L
                    val hexParts = mutableListOf<String>()
                    var j = 1
                    while (j < words.size) {
                        val w = words[j]
                        when {
                            w.matches(Regex("[xX]\\d+")) -> times = w.drop(1).toInt()
                            w.equals("every", true) -> { every = words.getOrNull(j + 1)?.toLongOrNull()
                                ?: throw ScriptError(lineNo, "'every' needs milliseconds"); j++ }
                            else -> hexParts += w
                        }
                        j++
                    }
                    val hex = hexParts.joinToString("")
                    checkHex(lineNo, hex)
                    if (Hex.parse(hex).size > 8) throw ScriptError(lineNo, "raw CAN frame max 8 bytes")
                    steps += Step.Raw(lineNo, Hex.normalize(hex), times.coerceIn(1, 100), every.coerceIn(0, 10_000))
                }
                "delay", "wait" -> {
                    val ms = words.getOrNull(1)?.toLongOrNull() ?: throw ScriptError(lineNo, "delay needs milliseconds")
                    steps += Step.Delay(lineNo, ms.coerceIn(0, 60_000))
                }
                else -> throw ScriptError(lineNo, "unknown command '${words[0]}' (use uds, raw, delay)")
            }
        }
        if (steps.isEmpty()) throw ScriptError(0, "script has no steps")
        return steps
    }

    fun validate(script: String): String? = try { parse(script); null } catch (e: ScriptError) { e.message } catch (e: Exception) { e.message }

    private fun checkHex(line: Int, hex: String) {
        if (!Hex.isValid(hex)) throw ScriptError(line,
            if (hex.contains('X', true) || hex.contains('?')) "replace the XX placeholders with real values"
            else "'$hex' is not valid hex")
    }
}
