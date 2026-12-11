package com.obdmagic.app.service

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.obdmagic.app.ui.MainActivity

/**
 * Makes a running DPF regeneration impossible to miss while another app (CarPlay, maps) is in front:
 *  1. brings OBD Magic to the foreground (allowed for apps with "display over other apps"), and
 *  2. shows a floating orange badge with the elapsed time over every app; tapping it opens the app.
 */
object RegenPopup {
    private const val TAG = "RegenPopup"
    private var badge: TextView? = null
    private val main = Handler(Looper.getMainLooper())
    private var since = 0L
    private val ticker = object : Runnable {
        override fun run() {
            val s = (System.currentTimeMillis() - since) / 1000
            badge?.text = "🔥 DPF REGEN  %d:%02d".format(s / 60, s % 60)
            if (badge != null) main.postDelayed(this, 1_000)
        }
    }

    fun bringToFront(ctx: Context) {
        try {
            ctx.startActivity(MainActivity.dashboardIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "Could not bring app to front", e)
        }
    }

    fun showBadge(ctx: Context, activeSince: Long) = main.post {
        if (badge != null || !Settings.canDrawOverlays(ctx)) return@post
        since = activeSince
        val wm = ctx.getSystemService(WindowManager::class.java)
        val density = ctx.resources.displayMetrics.density
        val view = TextView(ctx).apply {
            textSize = 18f
            setTextColor(android.graphics.Color.WHITE)
            setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 40 * density
                setColor(android.graphics.Color.rgb(255, 109, 0))
            }
            elevation = 8 * density
            setOnClickListener { bringToFront(ctx) }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (56 * density).toInt()
        }
        try {
            wm.addView(view, lp)
            badge = view
            ticker.run()
        } catch (e: Exception) {
            Log.w(TAG, "Overlay not allowed", e)
        }
    }

    fun hideBadge(ctx: Context) = main.post {
        val v = badge ?: return@post
        badge = null
        main.removeCallbacks(ticker)
        try { ctx.getSystemService(WindowManager::class.java).removeView(v) } catch (_: Exception) {}
    }
}
