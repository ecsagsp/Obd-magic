package com.obdmagic.app.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.obdmagic.core.elm.ObdException
import com.obdmagic.core.elm.ObdTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.getOrElse
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/** Bluetooth Classic (SPP / RFCOMM) adapter connection – used by most ELM327 and OBDLink MX+. */
class ClassicTransport private constructor(private val socket: BluetoothSocket) : ObdTransport {
    override val description: String = "Bluetooth Classic ${socket.remoteDevice.address}"
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            val buf = ByteArray(1024)
            val input = socket.inputStream
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) incoming.send(buf.copyOf(n))
                }
            } catch (_: IOException) {
            } finally {
                incoming.close(ObdException("Bluetooth connection lost"))
            }
        }
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        try {
            socket.outputStream.write(data)
            socket.outputStream.flush()
        } catch (e: IOException) {
            throw ObdException("Bluetooth write failed: ${e.message}", e)
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? = withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) {
        incoming.receiveCatching().getOrElse { throw ObdException("Bluetooth connection lost") }
    }

    override suspend fun close() {
        scope.cancel()
        withContext(Dispatchers.IO) { try { socket.close() } catch (_: IOException) {} }
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        @SuppressLint("MissingPermission")
        suspend fun connect(context: Context, address: String): ClassicTransport = withContext(Dispatchers.IO) {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw ObdException("Bluetooth not available")
            if (!adapter.isEnabled) throw ObdException("Bluetooth is off")
            val device = adapter.getRemoteDevice(address)
            adapter.cancelDiscovery()
            var lastError: Exception? = null
            for (attempt in 0 until 3) {
                val socket = try {
                    when (attempt) {
                        0 -> device.createRfcommSocketToServiceRecord(SPP_UUID)
                        1 -> device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                        // Last resort used by many OBD apps: RFCOMM channel 1 without SDP lookup.
                        else -> device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                            .invoke(device, 1) as BluetoothSocket
                    }
                } catch (e: Exception) {
                    lastError = e; continue
                }
                try {
                    socket.connect()
                    delay(300) // some adapters (incl. vLinker) drop the first bytes right after connect
                    return@withContext ClassicTransport(socket)
                } catch (e: IOException) {
                    lastError = e
                    try { socket.close() } catch (_: IOException) {}
                    delay(500)
                }
            }
            throw ObdException("Could not connect to $address: ${lastError?.message}", lastError)
        }
    }
}
