package com.obdmagic.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.obdmagic.app.ObdApp

/**
 * Starts the OBD session after boot. Intended for devices that power up with the ignition
 * (Carlinkit Tbox and similar CarPlay/Android boxes). Android 15 still allows starting a
 * connectedDevice foreground service from BOOT_COMPLETED.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cfg = ObdApp.instance.config.current
        Log.i("BootReceiver", "${intent.action} startOnBoot=${cfg.startOnBoot}")
        // Also restart after the app was updated, so a new APK does not need a reboot.
        if (!cfg.startOnBoot || cfg.adapterAddress == null) return
        try {
            // auto = false: keep running (no idle stop) – the box itself powers down with the truck.
            ObdService.start(context, auto = false)
        } catch (e: Exception) {
            Log.e("BootReceiver", "Could not start service", e)
        }
    }
}
