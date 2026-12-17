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
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream

data class PayloadExtent(val startBlock: Long, val numBlocks: Long)

data class PayloadInstallOp(
    val type: Int, // 0=REPLACE, 1=REPLACE_BZ, 6=ZERO, 8=REPLACE_XZ
    val dataOffset: Long,
    val dataLength: Long,
    val dstExtents: List<PayloadExtent>
)

data class PayloadPartition(
    val name: String,
    val sizeBytes: Long,
    val operations: List<PayloadInstallOp>
)

data class PayloadInfo(
    val magic: String,
    val formatVersion: Long,
    val manifestSize: Long,
    val metadataSignatureSize: Int,
    val sourceFileName: String,
    val totalSizeBytes: Long,
    val blockSize: Int,
    val dataOffsetBase: Long,
    val partitions: List<PayloadPartition>
)

data class ExtractResult(
    val displayPath: String,
    val extractedCount: Int,
    val totalBytes: Long
)

private class ProtoReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    fun hasMore(): Boolean = pos < end

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (pos < end) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        return result
    }

    fun readTag(): Pair<Int, Int>? {
        if (pos >= end) return null
        val tag = readVarint()
        return Pair((tag ushr 3).toInt(), (tag and 0x7L).toInt())
    }

    fun readBytes(): ByteArray {
        val len = readVarint().toInt().coerceAtLeast(0)
        val endSlice = (pos + len).coerceAtMost(end)
        val out = data.copyOfRange(pos, endSlice)
        pos = endSlice
        return out
    }

    fun skip(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> pos = (pos + 8).coerceAtMost(end)
            2 -> {
                val len = readVarint().toInt().coerceAtLeast(0)
                pos = (pos + len).coerceAtMost(end)
            }
            5 -> pos = (pos + 4).coerceAtMost(end)
            else -> pos = end
        }
    }
}

object PayloadDumper {
    fun getDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "payload.bin"
        }
        return uri.lastPathSegment?.substringAfterLast("/") ?: "payload.bin"
    }

    /**
     * Stages a local seekable payload.bin file (extracting from OTA .zip if needed)
     * so individual partitions can be extracted directly at random offsets.
     */
    suspend fun stageAndInspect(
        context: Context,
        uri: Uri,
        onStatus: (String) -> Unit
    ): Result<Pair<File, PayloadInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = getDisplayName(context, uri)
            val isZip = displayName.endsWith(".zip", ignoreCase = true)
            val stagedFile = File(context.cacheDir, "active_payload.bin")

            if (isZip) {
                onStatus("Staging payload.bin from $displayName...")
                var found = false
                context.contentResolver.openInputStream(uri)?.use { raw ->
                    ZipInputStream(raw).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (entry.name.endsWith("payload.bin", ignoreCase = true)) {
                                FileOutputStream(stagedFile).use { fos ->
                                    zis.copyTo(fos, bufferSize = 1024 * 1024)
                                }
                                found = true
                                break
                            }
                            entry = zis.nextEntry
                        }
                    }
                }
                require(found) { "No payload.bin found inside selected ZIP archive." }
            } else {
                onStatus("Staging $displayName for partition parsing...")
                context.contentResolver.openInputStream(uri)?.use { raw ->
                    FileOutputStream(stagedFile).use { fos ->
                        raw.copyTo(fos, bufferSize = 1024 * 1024)
                    }
                } ?: error("Unable to open payload.bin stream.")
            }

            onStatus("Parsing CrAU manifest...")
            val info = parsePayloadFile(stagedFile, displayName)
            Pair(stagedFile, info)
        }
    }

    private fun parsePayloadFile(file: File, displayName: String): PayloadInfo {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(24)
            raf.readFully(header)
            val magic = String(header, 0, 4, Charsets.US_ASCII)
            require(magic == "CrAU") { "Invalid payload magic ($magic). Expected CrAU." }

            val dis = DataInputStream(header.inputStream(4, 20))
            val version = dis.readLong()
            val manifestSize = dis.readLong()
            val metadataSigSize = dis.readInt()

            val manifestBytes = ByteArray(manifestSize.toInt())
            raf.readFully(manifestBytes)
            val dataOffsetBase = 24L + manifestSize + metadataSigSize

            var blockSize = 4096
            val partitions = mutableListOf<PayloadPartition>()
            val reader = ProtoReader(manifestBytes)
            while (reader.hasMore()) {
                val (field, wire) = reader.readTag() ?: break
                when (field) {
                    3 -> if (wire == 0) blockSize = reader.readVarint().toInt() else reader.skip(wire)
                    13 -> if (wire == 2) {
                        partitions.add(parsePartitionUpdate(reader.readBytes()))
                    } else reader.skip(wire)
                    else -> reader.skip(wire)
                }
            }

            return PayloadInfo(
                magic = magic,
                formatVersion = version,
                manifestSize = manifestSize,
                metadataSignatureSize = metadataSigSize,
                sourceFileName = displayName,
                totalSizeBytes = file.length(),
                blockSize = blockSize,
                dataOffsetBase = dataOffsetBase,
                partitions = partitions.sortedBy { it.name }
            )
        }
    }

    private fun parsePartitionUpdate(bytes: ByteArray): PayloadPartition {
        var name = "unknown"
        var sizeBytes = 0L
        val ops = mutableListOf<PayloadInstallOp>()
        val r = ProtoReader(bytes)
        while (r.hasMore()) {
            val (field, wire) = r.readTag() ?: break
            when (field) {
                1 -> if (wire == 2) name = String(r.readBytes(), Charsets.UTF_8) else r.skip(wire)
                7 -> if (wire == 2) {
                    val infoReader = ProtoReader(r.readBytes())
                    while (infoReader.hasMore()) {
                        val (ifield, iwire) = infoReader.readTag() ?: break
                        if (ifield == 1 && iwire == 0) sizeBytes = infoReader.readVarint()
                        else infoReader.skip(iwire)
                    }
                } else r.skip(wire)
                8 -> if (wire == 2) ops.add(parseInstallOp(r.readBytes())) else r.skip(wire)
                else -> r.skip(wire)
            }
        }
        return PayloadPartition(name, sizeBytes, ops)
    }

    private fun parseInstallOp(bytes: ByteArray): PayloadInstallOp {
        var type = 0
        var dataOffset = 0L
        var dataLength = 0L
        val dstExtents = mutableListOf<PayloadExtent>()
        val r = ProtoReader(bytes)
        while (r.hasMore()) {
            val (field, wire) = r.readTag() ?: break
            when (field) {
                1 -> if (wire == 0) type = r.readVarint().toInt() else r.skip(wire)
                2 -> if (wire == 0) dataOffset = r.readVarint() else r.skip(wire)
                3 -> if (wire == 0) dataLength = r.readVarint() else r.skip(wire)
                6 -> if (wire == 2) {
                    var start = 0L
                    var num = 0L
                    val er = ProtoReader(r.readBytes())
                    while (er.hasMore()) {
                        val (ef, ew) = er.readTag() ?: break
                        when (ef) {
                            1 -> if (ew == 0) start = er.readVarint() else er.skip(ew)
                            2 -> if (ew == 0) num = er.readVarint() else er.skip(ew)
                            else -> er.skip(ew)
                        }
                    }
                    dstExtents.add(PayloadExtent(start, num))
                } else r.skip(wire)
                else -> r.skip(wire)
            }
        }
        return PayloadInstallOp(type, dataOffset, dataLength, dstExtents)
    }

    suspend fun extractPartitions(
        context: Context,
        payloadFile: File,
        info: PayloadInfo,
        selectedNames: Set<String>,
        onProgress: (Float, String) -> Unit
    ): Result<ExtractResult> = withContext(Dispatchers.IO) {
        runCatching {
            val targets = info.partitions.filter { selectedNames.contains(it.name) }
            require(targets.isNotEmpty()) { "Select at least one partition to extract." }

            var totalBytes = 0L
            RandomAccessFile(payloadFile, "r").use { raf ->
                targets.forEachIndexed { idx, part ->
                    val targetName = "${part.name}.img"
                    onProgress(idx.toFloat() / targets.size, "Extracting $targetName (${idx + 1}/${targets.size})...")
                    val tempOut = File(context.cacheDir, targetName)
                    FileOutputStream(tempOut).use { fos ->
                        extractSinglePartitionToStream(raf, info, part, fos)
                    }
                    val written = saveFileToDownloads(context, tempOut, targetName)
                    totalBytes += written
                    tempOut.delete()
                }
            }
            onProgress(1f, "Extracted ${targets.size} .img file(s) to Download/BindasPayloads/")
            ExtractResult("Download/BindasPayloads/", targets.size, totalBytes)
        }
    }

    private fun extractSinglePartitionToStream(
        raf: RandomAccessFile,
        info: PayloadInfo,
        part: PayloadPartition,
        out: OutputStream
    ) {
        val zeroBuf = ByteArray(info.blockSize)
        val sortedOps = part.operations.sortedBy { it.dstExtents.firstOrNull()?.startBlock ?: 0L }
        for (op in sortedOps) {
            when (op.type) {
                6 -> { // ZERO
                    for (ext in op.dstExtents) {
                        repeat(ext.numBlocks.toInt()) { out.write(zeroBuf) }
                    }
                }
                0 -> { // REPLACE (raw uncompressed)
                    raf.seek(info.dataOffsetBase + op.dataOffset)
                    val buf = ByteArray(minOf(op.dataLength, 1024L * 1024L).toInt())
                    var rem = op.dataLength
                    while (rem > 0) {
                        val r = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        rem -= r
                    }
                }
                1 -> { // REPLACE_BZ (bzip2)
                    val raw = ByteArray(op.dataLength.toInt())
                    raf.seek(info.dataOffsetBase + op.dataOffset)
                    raf.readFully(raw)
                    BZip2CompressorInputStream(ByteArrayInputStream(raw)).use { it.copyTo(out) }
                }
                8 -> { // REPLACE_XZ (xz)
                    val raw = ByteArray(op.dataLength.toInt())
                    raf.seek(info.dataOffsetBase + op.dataOffset)
                    raf.readFully(raw)
                    XZCompressorInputStream(ByteArrayInputStream(raw)).use { it.copyTo(out) }
                }
                else -> {
                    // Unsupported/differential op fallback: pad zeros if extent present
                    for (ext in op.dstExtents) {
                        repeat(ext.numBlocks.toInt()) { out.write(zeroBuf) }
                    }
                }
            }
        }
    }

    private fun saveFileToDownloads(context: Context, source: File, fileName: String): Long {
        val canDirect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true

        if (canDirect) {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "BindasPayloads"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            source.inputStream().use { inp ->
                FileOutputStream(outFile).use { out -> inp.copyTo(out, 1024 * 1024) }
            }
            return outFile.length()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/BindasPayloads")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val outUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore could not create Download/BindasPayloads/$fileName")
            context.contentResolver.openOutputStream(outUri)?.use { os ->
                source.inputStream().use { inp -> inp.copyTo(os, 1024 * 1024) }
            } ?: error("Could not open MediaStore stream for $fileName")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(outUri, values, null, null)
            return source.length()
        }
        return source.length()
    }
}
