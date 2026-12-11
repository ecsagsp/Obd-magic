package com.obdmagic.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import com.obdmagic.app.ObdApp
import com.obdmagic.app.ha.HaPublisher
import com.obdmagic.core.dpf.RegenState
import com.obdmagic.core.pid.PidRole
import com.obdmagic.core.session.ConnectionStatus
import com.obdmagic.core.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Foreground service (type connectedDevice) that keeps the adapter connection alive while the
 * phone is locked, updates the status notification and raises DPF regeneration alerts.
 */
class ObdService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collector: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var autoStarted = false
    private var lastRegen = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        autoStarted = autoStarted || intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        startForeground(
            Notifications.ID_STATUS,
            Notifications.status(this, "OBD Magic", "Connecting…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ObdMagic:session")
                .apply { acquire(6 * 60 * 60 * 1000L) }
        }
        val app = application as ObdApp
        app.session.start()
        if (collector == null) collector = scope.launch {
            app.session.state.collect { st -> onState(st) }
        }
        HaPublisher.start(app.appScope, applicationContext)
        return START_STICKY
    }

    private fun onState(st: SessionState) {
        val app = application as ObdApp
        val cfg = app.config.current
        val title = when (st.connection) {
            ConnectionStatus.CONNECTED -> if (st.ignitionOn) "Connected · ignition ON" else "Connected · ignition off"
            ConnectionStatus.CONNECTING -> "Connecting…"
            ConnectionStatus.ERROR -> "Adapter error – retrying"
            ConnectionStatus.DISCONNECTED -> "Disconnected"
        }
        val load = cfg.pids.firstOrNull { it.role == PidRole.REGEN_TRIGGER_PCT && it.enabled }
            ?.let { st.values[it.id]?.display }?.let { "soot $it %" }
        val dpfText = when (st.dpf.state) {
            RegenState.ACTIVE -> "DPF REGENERATING"
            RegenState.LIKELY_ACTIVE -> "DPF regen likely (high temp)"
            RegenState.IDLE -> "DPF idle"
            RegenState.UNKNOWN -> "DPF –"
        }
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.notify(Notifications.ID_STATUS, Notifications.status(this, title, listOfNotNull(dpfText, load).joinToString(" · ")))

        val regen = st.dpf.isRegenerating
        if (regen != lastRegen) {
            if (regen) {
                if (cfg.popupOnRegen) RegenPopup.bringToFront(this)
                if (cfg.overlayBadge) RegenPopup.showBadge(this, st.dpf.activeSince ?: System.currentTimeMillis())
            } else RegenPopup.hideBadge(this)
        }
        if (cfg.notifyOnRegen && regen != lastRegen) {
            if (regen) Notifications.regen(this, true, "Keep driving at a steady speed and don't switch off the engine.")
            else {
                val last = st.dpf.history.lastOrNull()
                val mins = last?.endedAt?.let { (it - last.startedAt) / 60_000 }
                Notifications.regen(this, false, mins?.let { "Completed after ~$it min." } ?: "Completed.")
            }
        }
        lastRegen = regen

        // Stop an auto-started session after the ignition has been off for a while.
        val offSince = st.ignitionOffSince
        if (autoStarted && cfg.idleStopMinutes > 0 && offSince != null && !st.ignitionOn &&
            System.currentTimeMillis() - offSince > cfg.idleStopMinutes * 60_000L
        ) shutdown()
    }

    private fun shutdown() {
        val app = application as ObdApp
        runBlocking { app.session.stop() }
        HaPublisher.stop()
        RegenPopup.hideBadge(this)
        collector?.cancel(); collector = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.obdmagic.STOP"
        const val EXTRA_AUTO = "auto"

        fun start(ctx: Context, auto: Boolean = false) {
            ctx.startForegroundService(Intent(ctx, ObdService::class.java).putExtra(EXTRA_AUTO, auto))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ObdService::class.java).setAction(ACTION_STOP))
        }
    }
}
