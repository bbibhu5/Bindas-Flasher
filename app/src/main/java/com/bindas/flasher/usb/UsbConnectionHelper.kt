package com.bindas.flasher.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface

enum class UsbProtocolMode(val label: String) {
    FASTBOOT("FASTBOOT"),
    ADB_SIDELOAD("ADB / SIDELOAD"),
    UNKNOWN("USB DEVICE")
}

data class DetectedInterface(
    val usbInterface: UsbInterface,
    val mode: UsbProtocolMode
)

object UsbConnectionHelper {
    /**
     * Scans ALL interfaces of a USB device instead of blindly assuming interface(0).
     * Properly matches Fastboot (0xFF, 0x42, 0x03) and ADB/Sideload (0xFF, 0x42, 0x01),
     * with a bulk-endpoint fallback for OEM-specific descriptors.
     */
    fun findBestInterface(device: UsbDevice): DetectedInterface? {
        var adbFallback: UsbInterface? = null
        var bulkFallback: UsbInterface? = null

        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            val hasIn = (0 until intf.endpointCount).any {
                val ep = intf.getEndpoint(it)
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN
            }
            val hasOut = (0 until intf.endpointCount).any {
                val ep = intf.getEndpoint(it)
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT
            }
            if (!hasIn || !hasOut) continue

            if (intf.interfaceClass == 255 && intf.interfaceSubclass == 66) {
                if (intf.interfaceProtocol == 3) {
                    return DetectedInterface(intf, UsbProtocolMode.FASTBOOT)
                }
                if (intf.interfaceProtocol == 1) {
                    adbFallback = intf
                }
            }
            if (bulkFallback == null) bulkFallback = intf
        }

        return when {
            adbFallback != null -> DetectedInterface(adbFallback, UsbProtocolMode.ADB_SIDELOAD)
            bulkFallback != null -> DetectedInterface(bulkFallback, UsbProtocolMode.UNKNOWN)
            else -> null
        }
    }
}
