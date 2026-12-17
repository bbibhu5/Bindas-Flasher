package com.bindas.flasher.payload

import android.content.Context
import android.net.Uri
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
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val outDir = File(context.getExternalFilesDir(null), "BindasPayloads").apply { mkdirs() }
            val outFile = File(outDir, "payload.bin")
            var extracted = false

            context.contentResolver.openInputStream(zipUri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (entry.name.endsWith("payload.bin", ignoreCase = true)) {
                            onProgress("Extracting payload.bin to app storage...")
                            FileOutputStream(outFile).use { fos ->
                                zis.copyTo(fos, bufferSize = 1024 * 1024)
                            }
                            extracted = true
                            break
                        }
                        entry = zis.nextEntry
                    }
                }
            }
            require(extracted) { "payload.bin not found in ZIP." }
            onProgress("Saved: ${outFile.name} (${outFile.length() / (1024 * 1024)} MB)")
            outFile
        }
    }
}
