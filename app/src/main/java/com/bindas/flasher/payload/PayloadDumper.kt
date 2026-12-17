package com.bindas.flasher.payload

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

data class PayloadInfo(
    val magic: String,
    val formatVersion: Long,
    val manifestSize: Long,
    val metadataSignatureSize: Int,
    val sourceFileName: String,
    val totalSizeBytes: Long
)

data class ExtractResult(
    val displayPath: String,
    val sizeBytes: Long,
    val method: String
)

object PayloadDumper {
    fun getDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "payload.bin"
        }
        return uri.lastPathSegment?.substringAfterLast("/") ?: "payload.bin"
    }

    suspend fun inspectPayload(context: Context, uri: Uri): Result<PayloadInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val displayName = getDisplayName(context, uri)
                val isZip = displayName.endsWith(".zip", ignoreCase = true)

                val headerBytes = ByteArray(24)
                var totalSize = 0L

                if (isZip) {
                    var found = false
                    context.contentResolver.openInputStream(uri)?.use { raw ->
                        ZipInputStream(raw).use { zis ->
                            var entry = zis.nextEntry
                            while (entry != null) {
                                if (entry.name.endsWith("payload.bin", ignoreCase = true)) {
                                    totalSize = entry.size
                                    DataInputStream(zis).readFully(headerBytes)
                                    found = true
                                    break
                                }
                                entry = zis.nextEntry
                            }
                        }
                    }
                    require(found) { "No payload.bin found inside the selected ZIP archive." }
                } else {
                    context.contentResolver.openInputStream(uri)?.use { raw ->
                        totalSize = raw.available().toLong()
                        DataInputStream(raw).readFully(headerBytes)
                    } ?: error("Unable to open payload.bin stream.")
                }

                val magic = String(headerBytes, 0, 4, Charsets.US_ASCII)
                require(magic == "CrAU") { "Invalid payload magic ($magic). Expected CrAU." }

                val dis = DataInputStream(headerBytes.inputStream(4, 20))
                val formatVersion = dis.readLong()
                val manifestSize = dis.readLong()
                val metadataSigSize = dis.readInt()

                PayloadInfo(
                    magic = magic,
                    formatVersion = formatVersion,
                    manifestSize = manifestSize,
                    metadataSignatureSize = metadataSigSize,
                    sourceFileName = displayName,
                    totalSizeBytes = totalSize
                )
            }
        }

    suspend fun extractPayloadBin(
        context: Context,
        zipUri: Uri,
        onProgress: (String) -> Unit
    ): Result<ExtractResult> = withContext(Dispatchers.IO) {
        runCatching {
            val baseName = getDisplayName(context, zipUri).substringBeforeLast(".")
            val targetName = "${baseName}_payload.bin"
            var bytesWritten = 0L
            var extracted = false

            context.contentResolver.openInputStream(zipUri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (entry.name.endsWith("payload.bin", ignoreCase = true)) {
                            // Strategy 1: Direct public Download/BindasPayloads folder (Android 11-17 with All Files Access or Android <=9)
                            val canDirectWrite = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                Environment.isExternalStorageManager()
                            } else true

                            if (canDirectWrite) {
                                val dir = File(
                                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                                    "BindasPayloads"
                                )
                                if (!dir.exists()) dir.mkdirs()
                                val outFile = File(dir, targetName)
                                onProgress("Writing directly to Download/BindasPayloads/$targetName...")
                                FileOutputStream(outFile).use { fos ->
                                    bytesWritten = zis.copyTo(fos, bufferSize = 1024 * 1024)
                                }
                                extracted = true
                                val displayPath = "Download/BindasPayloads/$targetName"
                                onProgress("Saved: $displayPath (${bytesWritten / (1024 * 1024)} MB)")
                                return@runCatching ExtractResult(displayPath, bytesWritten, "Direct")
                            }

                            // Strategy 2: MediaStore.Downloads (works on Android 10-17 with NO storage permission needed)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                onProgress("Saving via MediaStore to Download/BindasPayloads/$targetName...")
                                val values = ContentValues().apply {
                                    put(MediaStore.Downloads.DISPLAY_NAME, targetName)
                                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/BindasPayloads")
                                    put(MediaStore.Downloads.IS_PENDING, 1)
                                }
                                val outUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                                    ?: error("MediaStore could not create Download/BindasPayloads/$targetName")
                                context.contentResolver.openOutputStream(outUri)?.use { os ->
                                    bytesWritten = zis.copyTo(os, bufferSize = 1024 * 1024)
                                } ?: error("Could not open MediaStore output stream")
                                values.clear()
                                values.put(MediaStore.Downloads.IS_PENDING, 0)
                                context.contentResolver.update(outUri, values, null, null)
                                extracted = true
                                val displayPath = "Download/BindasPayloads/$targetName"
                                onProgress("Saved: $displayPath (${bytesWritten / (1024 * 1024)} MB)")
                                return@runCatching ExtractResult(displayPath, bytesWritten, "MediaStore")
                            }
                        }
                        entry = zis.nextEntry
                    }
                }
            }
            require(extracted) { "payload.bin not found in ZIP." }
            error("Extraction terminated unexpectedly.")
        }
    }
}
