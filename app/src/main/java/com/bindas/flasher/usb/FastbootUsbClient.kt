package com.bindas.flasher.usb

import android.hardware.usb.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.InputStream

class FastbootUsbClient(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface
) {
    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint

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
        epIn = requireNotNull(inEp) { "Fastboot IN bulk endpoint missing" }
        epOut = requireNotNull(outEp) { "Fastboot OUT bulk endpoint missing" }
    }

    private fun drainStaleIn() {
        val scratch = ByteArray(512)
        var guard = 0
        while (guard++ < 8) {
            val n = connection.bulkTransfer(epIn, scratch, scratch.size, 25)
            if (n <= 0) break
        }
    }

    suspend fun sendCommand(cmd: String, onInfo: (String) -> Unit = {}): Result<String> =
        withContext(Dispatchers.IO) {
            drainStaleIn()
            val payload = cmd.toByteArray(Charsets.US_ASCII)
            var sent = connection.bulkTransfer(epOut, payload, payload.size, 4000)
            if (sent < 0) {
                delay(50)
                sent = connection.bulkTransfer(epOut, payload, payload.size, 4000)
            }
            if (sent < 0) return@withContext Result.failure(Exception("USB write error on: $cmd"))

            val rxBuffer = ByteArray(512)
            while (true) {
                val read = connection.bulkTransfer(epIn, rxBuffer, rxBuffer.size, 15000)
                if (read < 4) return@withContext Result.failure(Exception("Bootloader read timeout"))

                val response = String(rxBuffer, 0, read, Charsets.US_ASCII)
                val header = response.substring(0, 4)
                val message = response.substring(4).trim()

                when (header) {
                    "INFO" -> onInfo(message)
                    "OKAY" -> return@withContext Result.success(message)
                    "FAIL" -> return@withContext Result.failure(Exception("Bootloader FAIL: $message"))
                    "DATA" -> return@withContext Result.success("DATA:$message")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Result.failure(Exception("Protocol terminated unexpectedly"))
        }

    suspend fun flashStream(
        partition: String,
        stream: InputStream,
        byteSize: Long,
        onProgress: (Float, Long) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        require(byteSize > 0L) { "Empty image file (0 bytes)" }
        val hexSize = byteSize.toString(16).padStart(8, '0')
        val handshake = sendCommand("download:$hexSize").getOrElse {
            return@withContext Result.failure(it)
        }
        if (!handshake.startsWith("DATA:")) {
            return@withContext Result.failure(Exception("Invalid DATA handshake: $handshake"))
        }

        val chunk = ByteArray(16 * 1024)
        var totalSent = 0L
        while (totalSent < byteSize) {
            val toRead = minOf(chunk.size.toLong(), byteSize - totalSent).toInt()
            val readCount = stream.read(chunk, 0, toRead)
            if (readCount <= 0) break

            var transferred = connection.bulkTransfer(epOut, chunk, readCount, 20000)
            if (transferred < 0) {
                delay(40)
                transferred = connection.bulkTransfer(epOut, chunk, readCount, 20000)
            }
            if (transferred < 0) {
                return@withContext Result.failure(Exception("USB transfer interrupted at $totalSent bytes"))
            }
            totalSent += transferred
            onProgress(totalSent.toFloat() / byteSize.toFloat(), totalSent)
        }

        val rx = ByteArray(256)
        val ackLen = connection.bulkTransfer(epIn, rx, rx.size, 45000)
        val ack = if (ackLen >= 4) String(rx, 0, ackLen, Charsets.US_ASCII) else ""
        if (!ack.startsWith("OKAY")) {
            return@withContext Result.failure(Exception("Download verification failed: $ack"))
        }

        sendCommand("flash:$partition").map { Unit }
    }

    fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }
}
