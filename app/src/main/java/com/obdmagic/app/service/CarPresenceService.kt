package com.obdmagic.app.service

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.util.Log
import com.obdmagic.app.ObdApp

/**
 * Woken by the system when the associated "trigger" device (normally the truck's SYNC
 * Bluetooth, which only connects when the ignition is on) comes into range / connects.
 * Companion-device apps are allowed to start foreground services from the background on
 * Android 12+, which is what makes fully automatic operation possible on Android 15.
 */
class CarPresenceService : CompanionDeviceService() {
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val cfg = ObdApp.instance.config.current
        Log.i(TAG, "Trigger device appeared: ${associationInfo.deviceMacAddress}")
        if (cfg.autoStartEnabled && cfg.adapterAddress != null) {
            try {
                ObdService.start(this, auto = true)
            } catch (e: Exception) {
                Log.e(TAG, "Could not start service", e)
            }
        }
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        Log.i(TAG, "Trigger device disappeared: ${associationInfo.deviceMacAddress}")
        // The session itself detects ignition-off and the service stops after the idle timeout.
    }

    companion object { private const val TAG = "CarPresence" }
}
