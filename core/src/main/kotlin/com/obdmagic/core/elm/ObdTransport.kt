package com.obdmagic.core.elm

/** Byte pipe to the OBD adapter (Bluetooth Classic SPP, BLE, or a fake in tests). */
interface ObdTransport {
    val description: String

    suspend fun write(data: ByteArray)

    /** Returns the next chunk of received bytes, or null if nothing arrived within [timeoutMs]. */
    suspend fun read(timeoutMs: Long): ByteArray?

    suspend fun close()
}

class ObdException(message: String, cause: Throwable? = null) : Exception(message, cause)
