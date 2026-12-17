package com.bindas.flasher.archive

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

data class ArchiveManifest(
    val displayName: String,
    val seekableFile: File,
    val scripts: Map<String, String>,
    val imageEntries: List<String>,
    val hasPayloadBin: Boolean
)

class RomArchiveStreamer(private val context: Context) {

    fun inspectArchive(zipUri: Uri): Result<ArchiveManifest> = runCatching {
        val displayName = resolveDisplayName(zipUri)
        val file = resolveSeekableFile(zipUri)
        ZipFile(file).use { zip ->
            val entries = zip.entries().toList()
            val scripts = entries
                .filter { it.name.endsWith(".bat", true) || it.name.endsWith(".sh", true) }
                .associate { entry ->
                    entry.name to zip.getInputStream(entry).bufferedReader().readText()
                }
            val images = entries
                .filter { it.name.endsWith(".img", true) }
                .map { it.name }
            val hasPayload = entries.any { it.name.endsWith("payload.bin", true) }

            ArchiveManifest(
                displayName = displayName,
                seekableFile = file,
                scripts = scripts,
                imageEntries = images,
                hasPayloadBin = hasPayload
            )
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "rom_archive.zip"
        }
        return uri.lastPathSegment?.substringAfterLast("/") ?: "rom_archive.zip"
    }

    private fun resolveSeekableFile(uri: Uri): File {
        if (uri.scheme == "file" && uri.path != null) {
            return File(uri.path!!)
        }
        val target = File(context.cacheDir, "staged_rom.zip")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, bufferSize = 1024 * 1024)
            }
        } ?: error("Cannot read selected file. Please pick a local ZIP archive.")
        return target
    }
}
