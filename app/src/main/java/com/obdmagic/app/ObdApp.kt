package com.obdmagic.app

import android.app.Application
import com.obdmagic.app.bt.BleTransport
import com.obdmagic.app.bt.ClassicTransport
import com.obdmagic.app.data.ConfigStore
import com.obdmagic.app.service.Notifications
import com.obdmagic.core.elm.ObdException
import com.obdmagic.core.session.TransportKind
import com.obdmagic.core.session.VehicleSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ObdApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var config: ConfigStore
        private set
    lateinit var session: VehicleSession
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        config = ConfigStore(this)
        Notifications.createChannels(this)
        session = VehicleSession(
            scope = appScope,
            transportFactory = { cfg ->
                val address = cfg.adapterAddress ?: throw ObdException("No OBD adapter selected (Settings)")
                when (cfg.transport) {
                    TransportKind.CLASSIC -> ClassicTransport.connect(this, address)
                    TransportKind.BLE -> BleTransport.connect(this, address)
                    // Dual-mode adapters such as the vLinker FS: Classic SPP first, BLE as fallback.
                    TransportKind.AUTO -> try {
                        ClassicTransport.connect(this, address)
                    } catch (classic: ObdException) {
                        session.log("Classic Bluetooth failed (${classic.message}), trying BLE…")
                        try {
                            BleTransport.connect(this, address)
                        } catch (ble: ObdException) {
                            throw ObdException("Classic: ${classic.message} / BLE: ${ble.message}")
                        }
                    }
                }
            },
            config = { config.current },
        )
    }

    companion object {
        lateinit var instance: ObdApp
            private set
    }
}
