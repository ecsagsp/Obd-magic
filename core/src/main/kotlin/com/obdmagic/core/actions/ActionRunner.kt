package com.obdmagic.core.actions

import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.elm.Elm327
import com.obdmagic.core.uds.UdsClient
import com.obdmagic.core.uds.UdsResult
import com.obdmagic.core.util.toHex
import kotlinx.coroutines.delay

data class ActionResult(
    val actionId: String,
    val actionName: String,
    val success: Boolean,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)

class ActionRunner(
    private val elm: Elm327,
    private val uds: UdsClient,
    private val profile: () -> AdapterProfile,
    private val log: (String) -> Unit,
) {
    suspend fun run(action: StartupAction): ActionResult {
        val steps = try {
            ActionScript.parse(action.script)
        } catch (e: Exception) {
            return ActionResult(action.id, action.name, false, "Script error: ${e.message}")
        }
        log("▶ ${action.name}")
        for (step in steps) {
            when (step) {
                is Step.Delay -> delay(step.ms)
                is Step.Raw -> {
                    elm.selectBus(action.bus, profile())
                    repeat(step.times) { i ->
                        elm.sendRawFrame(action.txId, step.hex)
                        if (i < step.times - 1) delay(step.everyMs)
                    }
                    log("  raw ${step.hex} ×${step.times} sent")
                }
                is Step.Uds -> {
                    val r = uds.request(action.bus, action.txId, action.rxId, step.hex, timeoutMs = 3_000)
                    val ok = r is UdsResult.Positive &&
                        (step.expect == null || r.data.toHex("").startsWith(step.expect))
                    log("  ${step.hex} → ${r.summary}")
                    if (!ok && !step.optional) {
                        val why = if (r is UdsResult.Positive) "unexpected response ${r.data.toHex()}" else r.summary
                        return ActionResult(action.id, action.name, false, "Step on line ${step.line} failed: $why")
                    }
                }
            }
        }
        log("✔ ${action.name}")
        return ActionResult(action.id, action.name, true, "Done")
    }
}
