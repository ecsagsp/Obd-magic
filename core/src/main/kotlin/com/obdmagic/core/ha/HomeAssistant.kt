package com.obdmagic.core.ha

import com.obdmagic.core.dpf.RegenState
import com.obdmagic.core.session.AppConfig
import com.obdmagic.core.session.SessionState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/** One entity as pushed to Home Assistant's REST API (`POST /api/states/<entity_id>`). */
data class HaEntityState(val entityId: String, val state: String, val attributes: JsonObject) {
    fun body(): String = buildJsonObject {
        put("state", state)
        put("attributes", attributes)
    }.toString()
}

/** Builds the Home Assistant entities from the current session state. */
object HaStates {
    fun sanitize(prefix: String): String =
        prefix.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifEmpty { "ranger_obd" }

    private fun deviceClass(unit: String): String? = when (unit) {
        "°C" -> "temperature"
        "kPa" -> "pressure"
        "V" -> "voltage"
        "km/h" -> "speed"
        "km" -> "distance"
        "min" -> "duration"
        else -> null
    }

    private fun attrs(name: String, unit: String? = null, icon: String? = null, deviceClass: String? = null,
                      measurement: Boolean = false, extra: Map<String, JsonElement> = emptyMap()) =
        JsonObject(buildMap {
            put("friendly_name", JsonPrimitive(name))
            unit?.takeIf { it.isNotEmpty() }?.let { put("unit_of_measurement", JsonPrimitive(if (it == "mg/m³") "mg/m³" else it)) }
            icon?.let { put("icon", JsonPrimitive(it)) }
            deviceClass?.let { put("device_class", JsonPrimitive(it)) }
            if (measurement) put("state_class", JsonPrimitive("measurement"))
            putAll(extra)
        })

    fun build(cfg: AppConfig, st: SessionState, vehicleName: String): List<HaEntityState> {
        val p = sanitize(cfg.haPrefix)
        val out = mutableListOf<HaEntityState>()
        val regen = st.dpf.isRegenerating
        out += HaEntityState("binary_sensor.${p}_dpf_regeneration", if (regen) "on" else "off",
            attrs("$vehicleName DPF regeneration", icon = if (regen) "mdi:fire" else "mdi:fire-off", deviceClass = "running",
                extra = buildMap {
                    put("source", JsonPrimitive(st.dpf.source))
                    st.dpf.activeSince?.let { put("since", JsonPrimitive(Instant.ofEpochMilli(it).toString())) }
                    put("likely_only", JsonPrimitive(st.dpf.state == RegenState.LIKELY_ACTIVE))
                }))
        out += HaEntityState("sensor.${p}_dpf_state", st.dpf.state.name.lowercase(),
            attrs("$vehicleName DPF state", icon = "mdi:filter"))
        st.dpf.history.lastOrNull { it.endedAt != null }?.let { e ->
            out += HaEntityState("sensor.${p}_dpf_last_regeneration", Instant.ofEpochMilli(e.endedAt!!).toString(),
                attrs("$vehicleName last DPF regeneration", deviceClass = "timestamp", extra = buildMap {
                    put("duration_min", JsonPrimitive((e.endedAt - e.startedAt) / 60_000))
                    e.maxTempC?.let { put("max_temp_c", JsonPrimitive(it.toInt())) }
                }))
        }
        out += HaEntityState("sensor.${p}_obd_connection", st.connection.name.lowercase(),
            attrs("$vehicleName OBD connection", icon = "mdi:car-connected",
                extra = buildMap { st.adapterInfo?.let { put("adapter", JsonPrimitive(it)) } }))
        out += HaEntityState("binary_sensor.${p}_ignition", if (st.ignitionOn) "on" else "off",
            attrs("$vehicleName ignition", deviceClass = "power"))
        st.voltage?.let {
            out += HaEntityState("sensor.${p}_adapter_voltage", "%.1f".format(java.util.Locale.US, it),
                attrs("$vehicleName battery voltage (adapter)", "V", deviceClass = "voltage", measurement = true))
        }
        for (pid in cfg.pids.filter { it.enabled }) {
            val v = st.values[pid.id] ?: continue
            val value = v.value ?: continue
            if (v.unsupported) continue
            out += HaEntityState("sensor.${p}_${sanitize(pid.id)}",
                "%.${pid.decimals.coerceIn(0, 4)}f".format(java.util.Locale.US, value),
                attrs("$vehicleName ${pid.name}", pid.unit, deviceClass = deviceClass(pid.unit), measurement = true))
        }
        return out
    }
}

/** Minimal Home Assistant REST client (no dependencies). */
class HomeAssistantClient(baseUrl: String, private val token: String, private val timeoutMs: Int = 6_000) {
    private val base = baseUrl.trim().trimEnd('/')

    private fun open(path: String, method: String): HttpURLConnection =
        (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }

    /** GET /api/ – returns HA's message ("API running.") or throws with the HTTP status. */
    fun ping(): String {
        val c = open("/api/", "GET")
        try {
            val code = c.responseCode
            if (code == 401) throw HaException("401 Unauthorized – check the long-lived access token")
            if (code !in 200..299) throw HaException("HTTP $code from $base/api/")
            val body = c.inputStream.bufferedReader().readText()
            return runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content
            }.getOrNull() ?: body.take(80)
        } finally { c.disconnect() }
    }

    fun post(e: HaEntityState) {
        val c = open("/api/states/${e.entityId}", "POST")
        try {
            c.doOutput = true
            c.outputStream.use { it.write(e.body().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code == 401) throw HaException("401 Unauthorized – check the long-lived access token")
            if (code !in 200..299) throw HaException("HTTP $code for ${e.entityId}")
        } finally { c.disconnect() }
    }
}

class HaException(message: String) : Exception(message)
