package com.bindas.flasher.script

sealed class FlashStep {
    data class FlashPartition(
        val partition: String,
        val archiveEntryPath: String,
        val isCritical: Boolean
    ) : FlashStep()

    data class ErasePartition(val partition: String) : FlashStep()
    data class SetActiveSlot(val slot: String) : FlashStep()
    data class RebootTarget(val target: String) : FlashStep()
    data class RawCommand(val command: String, val isDestructive: Boolean) : FlashStep()
    object WipeUserdata : FlashStep()
}

object BatchScriptParser {
    private val criticalPrefixes = setOf(
        "xbl", "xbl_config", "abl", "tz", "hyp", "devcfg", "rpm", "aop", "boot", "init_boot", "vbmeta"
    )

    private val priorityOrder = listOf(
        "xbl", "xbl_config", "abl", "aop", "tz", "hyp", "devcfg", "rpm", "modem", "dsp",
        "bluetooth", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor",
        "boot", "init_boot", "vendor_boot", "recovery", "super", "system", "vendor", "product", "odm"
    )

    fun inferPartitionFromFileName(fileName: String): String {
        val base = fileName.substringAfterLast("/").substringBeforeLast(".").lowercase()
        val known = listOf(
            "init_boot", "vendor_boot", "vbmeta_system", "vbmeta_vendor",
            "boot", "recovery", "dtbo", "vbmeta", "super", "system_ext",
            "system_dlkm", "vendor_dlkm", "odm_dlkm", "system", "vendor",
            "product", "odm", "abl", "xbl_config", "xbl", "tz", "hyp",
            "aop", "modem", "dsp", "bluetooth", "preloader", "lk"
        )
        return known.firstOrNull { base == it || base.startsWith("${it}-") || base.startsWith("${it}_") } ?: base
    }

    fun generateFromImages(imageEntries: List<String>): List<FlashStep> {
        val sorted = imageEntries.sortedWith(compareBy { path ->
            val part = inferPartitionFromFileName(path)
            val idx = priorityOrder.indexOfFirst { part == it || part.startsWith("${it}_") }
            if (idx >= 0) idx else priorityOrder.size + 1
        })
        return sorted.map { entryPath ->
            val part = inferPartitionFromFileName(entryPath)
            FlashStep.FlashPartition(
                partition = part,
                archiveEntryPath = entryPath,
                isCritical = criticalPrefixes.any { part.startsWith(it) }
            )
        }
    }

    fun parse(scriptContent: String): List<FlashStep> {
        val steps = mutableListOf<FlashStep>()
        scriptContent.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                !line.startsWith("::") &&
                !line.startsWith("REM", ignoreCase = true) &&
                !line.startsWith("@echo", ignoreCase = true) &&
                !line.startsWith("echo", ignoreCase = true) &&
                !line.startsWith("pause", ignoreCase = true) &&
                !line.startsWith("if ", ignoreCase = true) &&
                !line.startsWith("set ", ignoreCase = true)
            }
            .forEach { raw ->
                val cleaned = raw
                    .replace("%~dp0", "", ignoreCase = true)
                    .replace("%*", "")
                    .replace("\\", "/")
                    .replace(Regex("""^(\./)?fastboot(\.exe)?\s+""", RegexOption.IGNORE_CASE), "")
                    .trim()

                val tokens = cleaned.split(Regex("""\s+"""))
                if (tokens.isEmpty()) return@forEach

                when {
                    tokens.contains("-w") && tokens.contains("update") -> {
                        steps.add(FlashStep.WipeUserdata)
                        steps.add(FlashStep.RawCommand("update:${tokens.last()}", isDestructive = true))
                    }
                    tokens[0] == "flash" && tokens.size >= 3 -> {
                        val part = tokens[1]
                        val path = tokens[2].trim('"')
                        steps.add(
                            FlashStep.FlashPartition(
                                partition = part,
                                archiveEntryPath = path,
                                isCritical = criticalPrefixes.any { part.startsWith(it) }
                            )
                        )
                    }
                    tokens[0] == "erase" && tokens.size >= 2 -> {
                        if (tokens[1] == "userdata") steps.add(FlashStep.WipeUserdata)
                        else steps.add(FlashStep.ErasePartition(tokens[1]))
                    }
                    tokens[0].startsWith("--set-active") -> {
                        val slot = tokens[0].substringAfter("=").ifEmpty { tokens.getOrElse(1) { "a" } }
                        steps.add(FlashStep.SetActiveSlot(slot))
                    }
                    tokens[0] == "reboot" -> {
                        steps.add(FlashStep.RebootTarget(tokens.getOrElse(1) { "system" }))
                    }
                    tokens[0] == "oem" || tokens[0] == "flashing" -> {
                        val cmd = tokens.joinToString(" ")
                        val destructive = cmd.contains("lock", true) || cmd.contains("unlock", true)
                        steps.add(FlashStep.RawCommand(cmd, destructive))
                    }
                }
            }
        return steps
    }
}
