package com.obdmagic.app.ha

import android.content.Context
import com.obdmagic.app.ObdApp
import com.obdmagic.core.ha.HaEntityState
import com.obdmagic.core.ha.HaStates
import com.obdmagic.core.ha.HomeAssistantClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The long-lived access token lives in private app storage, never in the exportable JSON. */
object HaSecrets {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    fun token(ctx: Context): String = prefs(ctx).getString("ha_token", "") ?: ""
    fun setToken(ctx: Context, token: String) = prefs(ctx).edit().putString("ha_token", token.trim()).apply()
}

/**
 * Pushes live data to Home Assistant while the OBD service runs. Only changed entities are sent
 * each interval (saves mobile data); everything is re-sent every 5 minutes so HA recovers after
 * a restart. Regeneration start/stop is pushed immediately.
 */
object HaPublisher {
    private val _status = MutableStateFlow("Not started")
    val status: StateFlow<String> = _status

    private var job: Job? = null
    private val lastSent = mutableMapOf<String, String>()
    private var lastFull = 0L

    fun start(scope: CoroutineScope, ctx: Context) {
        if (job?.isActive == true) return
        val app = ObdApp.instance
        job = scope.launch(Dispatchers.IO) {
            var lastRegen: Boolean? = null
            var nextPush = 0L
            while (isActive) {
                val cfg = app.config.current
                val token = HaSecrets.token(ctx)
                if (!cfg.haEnabled || cfg.haUrl.isBlank() || token.isBlank()) {
                    _status.value = if (cfg.haEnabled) "Enter URL and access token" else "Disabled"
                    delay(5_000); continue
                }
                val st = app.session.state.value
                val regenChanged = lastRegen != null && lastRegen != st.dpf.isRegenerating
                lastRegen = st.dpf.isRegenerating
                val now = System.currentTimeMillis()
                if (now >= nextPush || regenChanged) {
                    nextPush = now + cfg.haIntervalSec.coerceIn(2, 3600) * 1000L
                    push(HomeAssistantClient(cfg.haUrl, token), HaStates.build(cfg, st, cfg.vehicleName))
                }
                delay(1_000)
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    private fun push(client: HomeAssistantClient, entities: List<HaEntityState>) {
        val full = System.currentTimeMillis() - lastFull > 5 * 60_000
        val toSend = if (full) entities else entities.filter { lastSent[it.entityId] != it.body() }
        try {
            toSend.forEach { e -> client.post(e); lastSent[e.entityId] = e.body() }
            if (full) lastFull = System.currentTimeMillis()
            _status.value = "OK · ${toSend.size} updated · ${DateFormat.getTimeInstance().format(Date())}"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastFull = 0 // resend everything once the connection is back
            _status.value = "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    suspend fun test(ctx: Context): String = withContext(Dispatchers.IO) {
        val cfg = ObdApp.instance.config.current
        try {
            val client = HomeAssistantClient(cfg.haUrl, HaSecrets.token(ctx))
            val msg = client.ping()
            client.post(HaStates.build(cfg, ObdApp.instance.session.state.value, cfg.vehicleName).first())
            "Connected: $msg"
        } catch (e: Exception) {
            "Failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
