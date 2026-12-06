package com.obdmagic.core.session

import com.obdmagic.core.actions.DefaultActions
import com.obdmagic.core.actions.StartupAction
import com.obdmagic.core.asbuilt.AsBuiltSetting
import com.obdmagic.core.asbuilt.DefaultAsBuilt
import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.pid.DefaultPids
import com.obdmagic.core.pid.PidDefinition
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class TransportKind { CLASSIC, BLE }

@Serializable
data class AppConfig(
    val adapterAddress: String? = null,
    val adapterName: String? = null,
    val transport: TransportKind = TransportKind.CLASSIC,
    val adapterProfile: AdapterProfile = AdapterProfile.ELM327_AUTO_SWITCH,

    /** Bluetooth device whose connection starts the app in the background (usually the truck's SYNC). */
    val autoStartEnabled: Boolean = false,
    /** Start when this device boots – for head units / CarPlay boxes that power up with the ignition. */
    val startOnBoot: Boolean = false,
    /** Extra UI zoom for car screens viewed from further away (1.0 = Android default). */
    val uiScale: Float = 1.0f,
    val triggerAddress: String? = null,
    val triggerName: String? = null,
    /** Stop the background service after this long with the ignition off (0 = never). */
    val idleStopMinutes: Int = 10,

    val startupDelayMs: Long = 6_000,
    val requireStationary: Boolean = true,
    val pollIntervalMs: Long = 1_000,
    val regenTempThresholdC: Double = 450.0,
    val notifyOnRegen: Boolean = true,

    val actions: List<StartupAction> = DefaultActions.all,
    val pids: List<PidDefinition> = DefaultPids.all,
    val asBuilt: List<AsBuiltSetting> = DefaultAsBuilt.all,
    /** Original As-Built blocks captured before the first write: "TX:DID" -> hex. */
    val asBuiltBackups: Map<String, String> = emptyMap(),
) {
    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
        fun fromJson(text: String): AppConfig = JSON.decodeFromString(serializer(), text)
    }
}
