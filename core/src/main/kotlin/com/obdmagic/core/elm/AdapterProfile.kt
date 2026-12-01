package com.obdmagic.core.elm

import kotlinx.serialization.Serializable

/**
 * The AT/ST command sequences used to initialise the adapter and to select HS-CAN or MS-CAN.
 *
 * "Automatic switch" ELM327 adapters (the FORScan-style modified ones) watch the protocol the
 * host selects: a 125 kbps user CAN protocol (ATPB C1 04 + ATSP B) makes them route the CAN
 * transceiver to pins 3/11 (Ford MS-CAN); ATSP 6 (500 kbps) puts it back on pins 6/14 (HS-CAN).
 * Every command is editable in the app in case a particular adapter needs something else.
 */
@Serializable
data class AdapterProfile(
    val name: String,
    val initCommands: List<String>,
    val hsCanCommands: List<String>,
    val msCanCommands: List<String>,
) {
    fun commandsFor(bus: Bus): List<String> = when (bus) {
        Bus.HS_CAN -> hsCanCommands
        Bus.MS_CAN -> msCanCommands
    }

    companion object {
        private val COMMON_INIT = listOf(
            "ATE0",   // echo off
            "ATL0",   // no linefeeds
            "ATS1",   // spaces between bytes (simplifies parsing)
            "ATH1",   // show CAN IDs so we know which ECU answered
            "ATCAF1", // automatic ISO-TP formatting
            "ATAT1",  // adaptive timing
        )

        /** ELM327 v1.5+/v2.x clone with relay that switches HS/MS-CAN automatically. */
        val ELM327_AUTO_SWITCH = AdapterProfile(
            name = "ELM327 · automatic HS/MS-CAN switch",
            initCommands = COMMON_INIT,
            hsCanCommands = listOf("ATSP6"),
            // PP2C = C1: 11-bit IDs, fixed DLC 8, ISO 15765 formatting. PP2D = 04: 500/4 = 125 kbps.
            msCanCommands = listOf("ATPB C1 04", "ATSPB"),
        )

        /** OBDLink MX+/LX/EX (STN chip) – MS-CAN is a dedicated STN protocol. */
        val OBDLINK_STN = AdapterProfile(
            name = "OBDLink (STN) · MS-CAN via STP",
            initCommands = COMMON_INIT,
            hsCanCommands = listOf("ATSP6"),
            msCanCommands = listOf("STP 53"),
        )

        /** HS-CAN only adapters. MS-CAN modules will not be reachable. */
        val ELM327_HS_ONLY = AdapterProfile(
            name = "ELM327 · HS-CAN only",
            initCommands = COMMON_INIT,
            hsCanCommands = listOf("ATSP6"),
            msCanCommands = listOf("ATSP6"),
        )

        val ALL = listOf(ELM327_AUTO_SWITCH, OBDLINK_STN, ELM327_HS_ONLY)
    }
}
