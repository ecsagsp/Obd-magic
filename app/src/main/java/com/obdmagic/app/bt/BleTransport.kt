package com.obdmagic.app.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import com.obdmagic.core.elm.ObdException
import com.obdmagic.core.elm.ObdTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.getOrElse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Bluetooth Low Energy adapter connection (vLinker MC+/BM+ BLE, OBDLink CX, many "iOS" ELM327
 * clones). Picks the first vendor service with a notify characteristic and a write characteristic.
 */
@SuppressLint("MissingPermission")
class BleTransport private constructor(
    private val gatt: BluetoothGatt,
    private val callback: Callback,
    private val writeChar: BluetoothGattCharacteristic,
) : ObdTransport {
    override val description = "BLE ${gatt.device.address}"
    private val writeMutex = Mutex()

    override suspend fun write(data: ByteArray) = writeMutex.withLock {
        val type = if (writeChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        for (chunk in data.toList().chunked(callback.mtuPayload)) {
            val done = CompletableDeferred<Int>()
            callback.writeDone = done
            val rc = gatt.writeCharacteristic(writeChar, chunk.toByteArray(), type)
            if (rc != BluetoothStatusCodes.SUCCESS) throw ObdException("BLE write failed ($rc)")
            withTimeoutOrNull(2_000) { done.await() } ?: throw ObdException("BLE write timeout")
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? = withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) {
        callback.incoming.receiveCatching().getOrElse { throw ObdException("BLE connection lost") }
    }

    override suspend fun close() {
        try { gatt.disconnect(); gatt.close() } catch (_: Exception) {}
    }

    private class Callback : BluetoothGattCallback() {
        val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val connected = CompletableDeferred<Unit>()
        val discovered = CompletableDeferred<Unit>()
        var descriptorDone: CompletableDeferred<Unit>? = null
        var mtuDone: CompletableDeferred<Unit>? = null
        @Volatile var writeDone: CompletableDeferred<Int>? = null
        @Volatile var mtuPayload = 20

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) connected.complete(Unit)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected.completeExceptionally(ObdException("BLE connect failed (status $status)"))
                incoming.close(ObdException("BLE disconnected"))
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) discovered.complete(Unit)
            else discovered.completeExceptionally(ObdException("Service discovery failed ($status)"))
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtuPayload = (mtu - 3).coerceIn(20, 244)
            mtuDone?.complete(Unit)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            descriptorDone?.complete(Unit)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            writeDone?.complete(status)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(value)
        }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val VGATE_SERVICE: UUID = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2")
        private val STANDARD_SERVICES = setOf("1800", "1801", "180a", "180f")

        private fun shortId(uuid: UUID) = uuid.toString().substring(4, 8).lowercase()

        suspend fun connect(context: Context, address: String): BleTransport {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw ObdException("Bluetooth not available")
            if (!adapter.isEnabled) throw ObdException("Bluetooth is off")
            val device = adapter.getRemoteDevice(address)
            val cb = Callback()
            val gatt = device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
                ?: throw ObdException("connectGatt failed")
            try {
                withTimeout(15_000) { cb.connected.await() }
                cb.mtuDone = CompletableDeferred()
                if (gatt.requestMtu(247)) withTimeoutOrNull(3_000) { cb.mtuDone?.await() }
                gatt.discoverServices()
                withTimeout(15_000) { cb.discovered.await() }

                // Preferred well-known layouts first, then any vendor service.
                val services = gatt.services.filter { shortId(it.uuid) !in STANDARD_SERVICES }
                    .sortedBy {
                        when {
                            it.uuid == VGATE_SERVICE -> -1 // vLinker / Vgate
                            shortId(it.uuid) == "fff0" -> 0
                            shortId(it.uuid) == "ffe0" -> 1
                            shortId(it.uuid) == "18f0" -> 2
                            else -> 3
                        }
                    }
                var notify: BluetoothGattCharacteristic? = null
                var write: BluetoothGattCharacteristic? = null
                for (s in services) {
                    val n = s.characteristics.firstOrNull {
                        it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    }
                    val w = s.characteristics.firstOrNull {
                        it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    }
                    if (n != null && w != null) { notify = n; write = w; break }
                }
                if (notify == null || write == null) throw ObdException("No OBD serial service found on BLE device")

                gatt.setCharacteristicNotification(notify, true)
                notify.getDescriptor(CCCD)?.let { d ->
                    val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    cb.descriptorDone = CompletableDeferred()
                    gatt.writeDescriptor(d, value)
                    withTimeoutOrNull(3_000) { cb.descriptorDone?.await() }
                }
                return BleTransport(gatt, cb, write)
            } catch (e: Exception) {
                gatt.disconnect(); gatt.close()
                throw if (e is ObdException) e else ObdException("BLE connect failed: ${e.message}", e)
            }
        }
    }
}
