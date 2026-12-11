package com.obdmagic.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import com.obdmagic.app.R
import com.obdmagic.app.ui.MainActivity

object Notifications {
    const val CHANNEL_STATUS = "status"
    const val CHANNEL_REGEN = "regen"
    const val ID_STATUS = 1
    const val ID_REGEN = 2

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_STATUS, "Connection status", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_REGEN, "DPF regeneration", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Alerts when a diesel particulate filter regeneration starts or ends"
            enableVibration(true)
            lightColor = Color.rgb(255, 120, 0)
        })
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, MainActivity.dashboardIntent(ctx),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(ctx: Context, title: String, text: String): Notification {
        val stop = PendingIntent.getService(
            ctx, 1, Intent(ctx, ObdService::class.java).setAction(ObdService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(ctx, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_obd)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
            .build()
    }

    fun regen(ctx: Context, active: Boolean, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val n = Notification.Builder(ctx, CHANNEL_REGEN)
            .setSmallIcon(R.drawable.ic_stat_obd)
            .setContentTitle(if (active) "DPF regeneration in progress" else "DPF regeneration finished")
            .setContentText(text)
            .setColor(if (active) Color.rgb(255, 120, 0) else Color.rgb(46, 204, 113))
            .setColorized(active)
            .setOngoing(active)
            .setAutoCancel(!active)
            .setContentIntent(openApp(ctx))
            .apply {
                // Opens the app full screen where the system allows it (screen off / locked).
                if (active && nm.canUseFullScreenIntent()) setFullScreenIntent(openApp(ctx), true)
            }
            .build()
        nm.notify(ID_REGEN, n)
    }
}
