package com.obdmagic.core.session

import com.obdmagic.core.actions.DefaultActions
import com.obdmagic.core.actions.StartupAction
import com.obdmagic.core.asbuilt.AsBuiltSetting
import com.obdmagic.core.asbuilt.DefaultAsBuilt
import com.obdmagic.core.elm.AdapterProfile
import com.obdmagic.core.pid.DefaultPids
import com.obdmagic.core.pid.PidDefinition
import com.obdmagic.core.pid.PidRole
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class TransportKind { AUTO, CLASSIC, BLE }

@Serializable
data class AppConfig(
    val adapterAddress: String? = null,
    val adapterName: String? = null,
    val transport: TransportKind = TransportKind.AUTO,
    val adapterProfile: AdapterProfile = AdapterProfile.VLINKER_FS,

    /** Bluetooth device whose connection starts the app in the background (usually the truck's SYNC). */
    val autoStartEnabled: Boolean = false,
    /** Start when this device boots – for head units / CarPlay boxes that power up with the ignition. */
    val startOnBoot: Boolean = false,
    /** Bring the app to the front when a DPF regeneration starts. */
    val popupOnRegen: Boolean = true,
    /** Floating "DPF REGEN" badge drawn over other apps (needs "display over other apps"). */
    val overlayBadge: Boolean = true,

    /** Home Assistant REST push. The access token is stored separately (not in this JSON). */
    val haEnabled: Boolean = false,
    val haUrl: String = "",
    val haPrefix: String = "ranger_obd",
    val vehicleName: String = "Ranger",
    val haIntervalSec: Int = 10,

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

    /**
     * Brings a saved configuration up to date with new app versions: adds default PIDs that did
     * not exist yet and refreshes support-bit formulas on built-in PIDs. User edits are kept.
     */
    fun migrated(): AppConfig {
        val defaults = DefaultPids.all.associateBy { it.id }
        val updated = pids.map { p ->
            val d = defaults[p.id]
            if (d != null && p.availableIf.isBlank() && d.availableIf.isNotBlank() && p.request == d.request)
                p.copy(availableIf = d.availableIf, name = if (p.name == OLD_NAMES[p.id]) d.name else p.name,
                    role = if (p.role == PidRole.NONE) d.role else p.role)
            else p
        }
        val missing = DefaultPids.all.filter { d -> updated.none { it.id == d.id } }
        // Insert new defaults next to their category neighbours by keeping default order.
        val merged = (updated + missing).sortedBy { p -> DefaultPids.all.indexOfFirst { it.id == p.id }.let { if (it < 0) Int.MAX_VALUE else it } }
        return copy(pids = merged)
    }

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
        fun fromJson(text: String): AppConfig = JSON.decodeFromString(serializer(), text).migrated()

        private val OLD_NAMES = mapOf(
            "egt1" to "Exhaust gas temp. B1 S1",
            "egt2" to "Exhaust gas temp. B1 S2",
        )
    }
}
