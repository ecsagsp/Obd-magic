package com.obdmagic.core

import com.obdmagic.core.actions.ActionScript
import com.obdmagic.core.actions.DefaultActions
import com.obdmagic.core.actions.Step
import com.obdmagic.core.dpf.DpfAnalyzer
import com.obdmagic.core.dpf.RegenState
import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.elm.Bus
import com.obdmagic.core.elm.Elm327
import com.obdmagic.core.elm.IsoTp
import com.obdmagic.core.pid.DefaultPids
import com.obdmagic.core.pid.Formula
import com.obdmagic.core.pid.PidDecoder
import com.obdmagic.core.pid.PidRole
import com.obdmagic.core.session.AppConfig
import com.obdmagic.core.uds.UdsClient
import com.obdmagic.core.uds.UdsResult
import com.obdmagic.core.util.Hex
import com.obdmagic.core.util.toHex
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun isoTpSingleAndMultiFrame() {
        val msgs = IsoTp.reassemble(listOf(
            "7E8 06 41 00 BE 3F A8 13",
            "728 10 0B 62 F1 88 4A 42 33",
            "728 21 54 2D 31 34 43 30 32",
        ))
        assertEquals(2, msgs.size)
        assertEquals(0x7E8, msgs[0].id)
        assertEquals("41 00 BE 3F A8 13", msgs[0].data.toHex())
        assertEquals(0x728, msgs[1].id)
        assertEquals("62 F1 88 4A 42 33 54 2D 31 34 43", msgs[1].data.toHex())
    }

    @Test fun isoTpWithoutSpaces() {
        val m = IsoTp.reassemble(listOf("7E803410D00"))
        assertEquals("41 0D 00", m.single().data.toHex())
    }

    @Test fun formulas() {
        val b = Hex.parse("1A F8 00 10")
        assertEquals(1726.0, Formula.compile("(A*256+B)/4").evaluate(b), 0.001)
        assertEquals(1.0, Formula.compile("bit(D,4)").evaluate(b), 0.0)
        assertEquals(-2.0, Formula.compile("s16(0xFF, 0xFE)").evaluate(b), 0.0)
        assertEquals(3452.0, Formula.compile("u16(A,B)>>1").evaluate(b), 0.0)
        assertNotNull(Formula.validate("foo(A)"))
        assertNotNull(Formula.validate("(A+"))
        assertNull(Formula.validate("min(A,B,C)*2"))
    }

    @Test fun decodeAftertreatmentPid() {
        val regen = DefaultPids.all.first { it.id == "regen_active" }
        val trigger = DefaultPids.all.first { it.id == "regen_trigger" }
        val temp = DefaultPids.all.first { it.id == "dpf_t_in" }
        // 41 8B | A=support B=status(bit0 regen, bit1 active) C=trigger ...
        val resp = Hex.parse("41 8B 1F 03 CC 01 2C 01 90")
        assertEquals(1.0, PidDecoder.decode(regen, UdsResult.Positive(resp)).value!!, 0.0)
        assertEquals(80.0, PidDecoder.decode(trigger, UdsResult.Positive(resp)).value!!, 0.01)
        // 41 7C 0F 19 64 ... -> 0x1964 = 6500 -> 650 - 40 = 610 °C
        val t = PidDecoder.decode(temp, UdsResult.Positive(Hex.parse("41 7C 0F 19 64 12 34 00 00 00 00")))
        assertEquals(610.0, t.value!!, 0.01)
        // short response -> error, no crash
        assertNull(PidDecoder.decode(temp, UdsResult.Positive(Hex.parse("41 7C 0F"))).value)
    }

    @Test fun actionScriptParsing() {
        val steps = ActionScript.parse("""
            # comment
            uds 10 03
            uds 2E 12 34 00 expect 6E 12 34
            uds 3E 00 optional
            raw 01 02 03 x3 every 100
            delay 250
        """.trimIndent())
        assertEquals(5, steps.size)
        assertEquals(Step.Uds(3, "2E123400", "6E1234", false), steps[1])
        assertTrue((steps[2] as Step.Uds).optional)
        assertEquals(Step.Raw(5, "010203", 3, 100), steps[3])
        assertEquals(Step.Delay(6, 250), steps[4])
        // Templates must not validate until placeholders are replaced.
        assertTrue(ActionScript.validate(DefaultActions.all.first { it.id == "isa_off" }.script)!!.contains("placeholder"))
    }

    @Test fun dpfAnalyzerFlagAndHeuristic() {
        val a = DpfAnalyzer(450.0, heuristicSamples = 2)
        assertEquals(RegenState.IDLE, a.update(mapOf(PidRole.REGEN_ACTIVE to 0.0), 0).state)
        val s = a.update(mapOf(PidRole.REGEN_ACTIVE to 1.0, PidRole.DPF_TEMP_IN to 600.0), 1000)
        assertEquals(RegenState.ACTIVE, s.state)
        assertEquals(1000L, s.activeSince)
        val done = a.update(mapOf(PidRole.REGEN_ACTIVE to 0.0), 61_000)
        assertEquals(61_000L, done.history.single().endedAt)

        val h = DpfAnalyzer(450.0, heuristicSamples = 2)
        assertEquals(RegenState.IDLE, h.update(mapOf(PidRole.DPF_TEMP_IN to 600.0)).state)
        assertEquals(RegenState.LIKELY_ACTIVE, h.update(mapOf(PidRole.DPF_TEMP_IN to 600.0)).state)
    }

    @Test fun udsOverFakeElmWithBusSwitch() = runBlocking {
        val fake = FakeElm { header, cmd ->
            when {
                header == "720" && cmd == "22F188" -> "728 10 0B 62 F1 88 4A 42 33\r728 21 54 2D 31 34 43 30 32"
                header == "720" && cmd == "2E123400" -> "728 03 7F 2E 33"
                header == "7E0" && cmd == "0100" -> "7E8 06 41 00 BE 3F A8 13"
                else -> "NO DATA"
            }
        }
        val elm = Elm327(fake)
        val profile = AdapterProfile.ELM327_AUTO_SWITCH
        elm.initialise(profile)
        val uds = UdsClient(elm) { profile }

        val r = uds.request(Bus.MS_CAN, 0x720, 0x728, "22F188")
        assertTrue(r is UdsResult.Positive)
        assertTrue(fake.sent.contains("ATPB C1 04"))
        assertTrue(fake.sent.contains("ATSPB"))
        assertTrue(fake.sent.contains("ATCRA 728"))

        val n = uds.request(Bus.MS_CAN, 0x720, 0x728, "2E123400")
        assertEquals(0x33, (n as UdsResult.Negative).nrc)

        val p = uds.request(Bus.HS_CAN, 0x7E0, 0x7E8, "0100")
        assertTrue(p is UdsResult.Positive)
        assertEquals("ATSP6", fake.sent.last { it.startsWith("ATSP") })

        val none = uds.request(Bus.HS_CAN, 0x7E0, 0x7E8, "0199")
        assertTrue(none is UdsResult.NoResponse)
    }

    @Test fun configJsonRoundTrip() {
        val c = AppConfig(adapterAddress = "AA:BB:CC:DD:EE:FF")
        val back = AppConfig.fromJson(c.toJson())
        assertEquals(c, back)
    }
}

class AsBuiltTest {
    private fun s(id: String) = com.obdmagic.core.asbuilt.DefaultAsBuilt.all.first { it.id == id }

    @Test fun mapping() {
        val apim = s("apim_ass_disabled")           // 7D0-09-02 xxxx xxxx *x-- Bit2
        assertEquals(0xDE08, apim.did)
        assertEquals(com.obdmagic.core.asbuilt.AsBuiltField(9, 0x20, 0x20), apim.field)
        val opt = s("apim_ss_option")               // 7D0-01-02 xxxx *xxx xx-- Bit1
        assertEquals(0xDE00, opt.did)
        assertEquals(com.obdmagic.core.asbuilt.AsBuiltField(7, 0x10, 0x10), opt.field)
        val ddm = s("ddm_ss")                       // 740-06-01 xxxx xxxx x*-- All
        assertEquals(com.obdmagic.core.asbuilt.AsBuiltField(4, 0x0F, 0x01), ddm.field)
        val pscm = s("pscm_ss")                     // **-- whole byte
        assertEquals(0xFF, pscm.field.mask)
    }

    @Test fun applyAndFormat() {
        val apim = s("apim_ass_disabled")
        val data = Hex.parse("00 11 22 33 44 55 66 77 88 9F 10")
        assertFalse(apim.field.isSet(data))         // byte 9 = 9F -> bit 0x20 clear
        val set = apim.field.apply(data, true)
        assertEquals("BF", "%02X".format(set[9]))
        assertTrue(apim.field.isSet(set))
        assertEquals("9F", "%02X".format(apim.field.apply(set, false)[9]))
        assertEquals("7D0-09-02  5566 7788 BF--", com.obdmagic.core.asbuilt.AsBuiltFormat.line(apim, set))
        assertEquals("1011", com.obdmagic.core.asbuilt.AsBuiltFormat.bits(set, apim.field))
    }
}

class MsCanDetectTest {
    /** Fake auto-switch adapter: BCM 726 answers only after the 125 kbps protocol is selected. */
    @Test fun detectsSwitchCommands() = runBlocking {
        var ms = false
        val fake = FakeElm { header, cmd ->
            when {
                cmd == "ATSPB" -> { ms = true; "OK\r\r>" }
                cmd == "ATSP6" -> { ms = false; "OK\r\r>" }
                header == "720" && cmd == "22F188" -> "728 06 62 F1 88 41 42 43"   // IPC on HS and MS
                header == "726" && cmd == "22F188" && ms -> "72E 03 7F 22 31"     // BCM only on MS
                else -> "NO DATA"
            }
        }
        val session = com.obdmagic.core.session.VehicleSession(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default), { fake },
            { com.obdmagic.core.session.AppConfig() })
        session.start()
        withTimeoutOrNull(5_000) { while (session.state.value.connection != com.obdmagic.core.session.ConnectionStatus.CONNECTED) kotlinx.coroutines.delay(20) }
        val log = mutableListOf<String>()
        val cmds = session.detectMsCan { log += it }
        session.stop()
        assertEquals(listOf("ATPB C1 04", "ATSPB"), cmds)
        assertTrue(log.joinToString("\n"), log.any { it.contains("BCM 726") && it.startsWith("✔") })
    }
}

class SupportTest {
    private fun pid(id: String) = DefaultPids.all.first { it.id == id }

    @Test fun supportBitsAndNrc() {
        // 41 78 | A=03 (sensors 1+2 fitted) | S1=0x0A0A (217 °C) S2=0x09A0 (206 °C) S3/S4 = 0
        val resp = UdsResult.Positive(Hex.parse("41 78 03 0A 0A 09 A0 00 00 00 00"))
        assertEquals(217.0, PidDecoder.decode(pid("egt1"), resp).value!!, 0.01)
        assertEquals(206.4, PidDecoder.decode(pid("egt2"), resp).value!!, 0.01)
        assertTrue(PidDecoder.decode(pid("egt3"), resp).unsupported)
        // 7A with only outlet pressure reported -> differential pressure hidden instead of showing 0.00
        val dp = UdsResult.Positive(Hex.parse("41 7A 04 00 00 00 00 27 10"))
        assertTrue(PidDecoder.decode(pid("dpf_dp"), dp).unsupported)
        assertEquals(100.0, PidDecoder.decode(pid("dpf_p_out"), dp).value!!, 0.01)
        // NRC 0x31 -> unsupported, not an error
        assertTrue(PidDecoder.decode(pid("dpf_t_in"), UdsResult.Negative(0x01, 0x31)).unsupported)
    }

    @Test fun supportedBitmap() {
        // 41 00 BE 3F A8 13 -> PIDs 01,03,04,05,06,07,0B,0C,0D,0E,0F,10,11,13,15,1C,1F,20
        val s = PidDecoder.supportedFromBitmap(0x00, Hex.parse("BE 3F A8 13"))
        assertTrue(0x0C in s && 0x0D in s && 0x20 in s)
        assertFalse(0x02 in s)
    }

    @Test fun migrationAddsNewPids() {
        val old = AppConfig(pids = DefaultPids.all.filter { it.id !in setOf("egt3", "egt4", "pm_sensor") }
            .map { it.copy(availableIf = "") })
        val m = AppConfig.fromJson(old.toJson())
        assertTrue(m.pids.any { it.id == "egt3" })
        assertEquals("bit(A,1)", m.pids.first { it.id == "egt2" }.availableIf)
    }
}

class HomeAssistantTest {
    @Test fun buildsEntitiesAndPostsThem() {
        val cfg = AppConfig(haPrefix = "My Ranger!")
        val st = com.obdmagic.core.session.SessionState(
            ignitionOn = true,
            values = mapOf(
                "egt2" to com.obdmagic.core.pid.PidValue("egt2", 612.4, "612"),
                "dpf_t_in" to com.obdmagic.core.pid.PidValue("dpf_t_in", null, "n/a", unsupported = true),
                "regen_trigger" to com.obdmagic.core.pid.PidValue("regen_trigger", 42.0, "42"),
            ),
            dpf = com.obdmagic.core.dpf.DpfStatus(com.obdmagic.core.dpf.RegenState.ACTIVE, "ECU regeneration flag", 1_000L),
        )
        val e = com.obdmagic.core.ha.HaStates.build(cfg, st, "Ranger").associateBy { it.entityId }
        assertEquals("on", e["binary_sensor.my_ranger_dpf_regeneration"]!!.state)
        assertEquals("612", e["sensor.my_ranger_egt2"]!!.state)
        assertTrue(e["sensor.my_ranger_egt2"]!!.body().contains("\"device_class\":\"temperature\""))
        assertNull(e["sensor.my_ranger_dpf_t_in"])

        // round-trip against a local fake Home Assistant
        val received = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/") { ex ->
            val ok = ex.requestHeaders.getFirst("Authorization") == "Bearer secret"
            received += ex.requestURI.path + " " + ex.requestBody.readBytes().decodeToString()
            val body = if (ex.requestURI.path == "/api/") "{\"message\": \"API running.\"}" else "{}"
            ex.sendResponseHeaders(if (ok) 200 else 401, body.length.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/"
            val client = com.obdmagic.core.ha.HomeAssistantClient(url, "secret")
            assertEquals("API running.", client.ping())
            client.post(e["binary_sensor.my_ranger_dpf_regeneration"]!!)
            assertTrue(received.any { it.startsWith("/api/states/binary_sensor.my_ranger_dpf_regeneration {\"state\":\"on\"") })
            val bad = com.obdmagic.core.ha.HomeAssistantClient(url, "wrong")
            assertTrue(runCatching { bad.ping() }.exceptionOrNull()!!.message!!.contains("401"))
        } finally { server.stop(0) }
    }
}
