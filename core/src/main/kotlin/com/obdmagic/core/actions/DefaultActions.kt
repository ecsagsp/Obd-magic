package com.obdmagic.core.actions

import com.obdmagic.core.elm.Bus

/**
 * Templates only. Ford does not publish the identifiers that store the driver-assist defaults and
 * they differ per model year / software level, so these ship DISABLED with XX placeholders. Find
 * the real values for your truck (e.g. by comparing FORScan module configuration before/after
 * toggling the setting, see README) and edit the script.
 *
 * Common Ford module addresses (request / response, 11-bit):
 *   PCM 7E0/7E8 · IPC (cluster) 720/728 · BCM 726/72E · IPMA (camera) 706/70E
 *   PSCM 730/738 · APIM (SYNC) 7D0/7D8 · ABS 760/768 · GWM 716/71E
 */
object DefaultActions {
    val all = listOf(
        StartupAction(
            id = "test_ipc",
            name = "Test: read cluster (IPC) part number",
            description = "Read-only check that the cluster answers. Run it manually first.",
            enabled = false, runAtStartup = false,
            bus = Bus.HS_CAN, txId = 0x720, rxId = 0x728,
            script = "uds 22 F1 88 expect 62 F1 88",
        ),
        StartupAction(
            id = "isa_off",
            name = "Speed limit warning (ISA) OFF",
            description = "Template – replace XX with the DID/value for your truck.",
            enabled = false,
            bus = Bus.HS_CAN, txId = 0x720, rxId = 0x728,
            script = """
                # Extended diagnostic session
                uds 10 03
                # Write the speed-limit-warning setting (DID XXXX, value XX = off)
                uds 2E XX XX XX expect 6E
            """.trimIndent(),
        ),
        StartupAction(
            id = "lka_off",
            name = "Lane keeping assist OFF",
            description = "Template – camera module (IPMA). Replace XX placeholders.",
            enabled = false,
            bus = Bus.HS_CAN, txId = 0x706, rxId = 0x70E,
            script = """
                uds 10 03
                uds 2E XX XX XX expect 6E
            """.trimIndent(),
        ),
        StartupAction(
            id = "ass_off",
            name = "Auto start-stop OFF",
            description = "Template – BCM/PCM. Replace XX placeholders.",
            enabled = false,
            bus = Bus.HS_CAN, txId = 0x726, rxId = 0x72E,
            script = """
                uds 10 03
                uds 2E XX XX XX expect 6E
            """.trimIndent(),
        ),
    )
}
