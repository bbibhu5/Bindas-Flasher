package com.bindas.flasher.usb

import android.hardware.usb.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AdbSideloadClient(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface
) {
    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint

    companion object {
        private const val A_CNXN = 0x4e584e43
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_WRTE = 0x45545257
        private const val A_CLSE = 0x45534c43
        private const val VERSION = 0x01000000
        private const val MAX_DATA = 64 * 1024
    }

    init {
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until usbInterface.endpointCount) {
            val ep = usbInterface.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                else outEp = ep
            }
        }
        epIn = requireNotNull(inEp) { "ADB IN endpoint missing" }
        epOut = requireNotNull(outEp) { "ADB OUT endpoint missing" }
    }

    private fun checksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) sum += (b.toInt() and 0xFF)
        return sum
    }

    private fun sendPacket(cmd: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)): Boolean {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(cmd)
            putInt(arg0)
            putInt(arg1)
            putInt(data.size)
            putInt(checksum(data))
            putInt(cmd xor -1)
        }.array()
        if (connection.bulkTransfer(epOut, header, header.size, 5000) < 0) return false
        if (data.isNotEmpty()) {
            return connection.bulkTransfer(epOut, data, data.size, 15000) >= 0
        }
        return true
    }

    private data class AdbMsg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun readPacket(timeoutMs: Int = 30000): AdbMsg? {
        val hdr = ByteArray(24)
        val n = connection.bulkTransfer(epIn, hdr, hdr.size, timeoutMs)
        if (n < 24) return null
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val dataLen = bb.int
        val data = if (dataLen > 0) {
            val buf = ByteArray(dataLen)
            var read = 0
            while (read < dataLen) {
                val r = connection.bulkTransfer(epIn, buf, read, dataLen - read, timeoutMs)
                if (r <= 0) break
                read += r
            }
            buf
        } else ByteArray(0)
        return AdbMsg(cmd, arg0, arg1, data)
    }

    suspend fun sideloadZip(
        inputStream: InputStream,
        fileSize: Long,
        onProgress: (Float, String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val hostId = "host::features=shell_v2\u0000".toByteArray(Charsets.UTF_8)
        if (!sendPacket(A_CNXN, VERSION, MAX_DATA, hostId)) {
            return@withContext Result.failure(Exception("ADB A_CNXN handshake failed"))
        }
        readPacket(10000) ?: return@withContext Result.failure(Exception("No CNXN response from device"))

        onProgress(0.02f, "Opening sideload-host:$fileSize...")
        val cmdBytes = "sideload-host:$fileSize:65536\u0000".toByteArray(Charsets.UTF_8)
        if (!sendPacket(A_OPEN, 1, 0, cmdBytes)) {
            return@withContext Result.failure(Exception("Failed to open sideload-host stream"))
        }

        val openAck = readPacket(30000)
        if (openAck == null || openAck.cmd != A_OKAY) {
            return@withContext Result.failure(Exception("Device failed to accept sideload-host stream"))
        }

        val buffer = ByteArray(MAX_DATA)
        var sentTotal = 0L
        while (sentTotal < fileSize) {
            val read = inputStream.read(buffer, 0, buffer.size)
            if (read <= 0) break
            val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
            if (!sendPacket(A_WRTE, 1, 0, slice)) {
                return@withContext Result.failure(Exception("Sideload write aborted at $sentTotal bytes"))
            }
            val ack = readPacket(30000)
            if (ack == null || ack.cmd == A_CLSE) {
                if (sentTotal < fileSize * 0.99) {
                    return@withContext Result.failure(Exception("Target recovery closed connection early"))
                }
                break
            }
            sentTotal += read
            onProgress(
                if (fileSize > 0) sentTotal.toFloat() / fileSize.toFloat() else 0f,
                "Sending ${sentTotal / (1024 * 1024)} MB / ${fileSize / (1024 * 1024)} MB"
            )
        }

        sendPacket(A_CLSE, 1, 0)
        onProgress(0.99f, "Waiting for recovery to finish verifying...")
        readPacket(180000)
        onProgress(1f, "ADB Sideload completed on target device!")
        Result.success(Unit)
    }

    fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }
}
