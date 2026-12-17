package com.bindas.flasher.archive

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

data class ArchiveManifest(
    val seekableFile: File,
    val scripts: Map<String, String>,
    val imageEntries: List<String>,
    val hasPayloadBin: Boolean
)

class RomArchiveStreamer(private val context: Context) {

    fun inspectArchive(zipUri: Uri): ArchiveManifest {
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

            return ArchiveManifest(
                seekableFile = file,
                scripts = scripts,
                imageEntries = images,
                hasPayloadBin = hasPayload
            )
        }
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
        }
        return target
    }
}
