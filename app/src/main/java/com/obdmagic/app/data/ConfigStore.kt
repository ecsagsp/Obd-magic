package com.obdmagic.app.data

import android.content.Context
import com.obdmagic.core.session.AppConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Persists the whole configuration (adapter, actions, PIDs) as a single JSON file. */
class ConfigStore(context: Context) {
    private val file = File(context.filesDir, "config.json")
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppConfig> = _flow.asStateFlow()
    val current: AppConfig get() = _flow.value

    private fun load(): AppConfig = try {
        if (file.exists()) AppConfig.fromJson(file.readText()) else AppConfig()
    } catch (e: Exception) {
        file.copyTo(File(file.parentFile, "config.broken.json"), overwrite = true)
        AppConfig()
    }

    @Synchronized
    fun update(transform: (AppConfig) -> AppConfig) {
        val next = transform(_flow.value)
        _flow.value = next
        val tmp = File(file.parentFile, "config.json.tmp")
        tmp.writeText(next.toJson())
        tmp.renameTo(file)
    }

    fun import(json: String) {
        val parsed = AppConfig.fromJson(json) // throws on invalid JSON
        update { parsed }
    }
}
