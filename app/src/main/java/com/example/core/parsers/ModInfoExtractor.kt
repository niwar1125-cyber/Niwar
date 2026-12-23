package com.example.core.parsers

import java.io.File

data class ModInfoMetadata(
    val modName: String = "",
    val modId: String = "",
    val modVersion: String = "",
    val pzVersion: String = "",
    val description: String = "",
    val requiredMods: List<String> = emptyList()
)

object ModInfoExtractor {

    fun extractFromWorkspace(workspaceDir: File, relativePaths: List<String>): ModInfoMetadata {
        val modInfoCandidates = relativePaths
            .filter { it.substringAfterLast('/').equals("mod.info", ignoreCase = true) }
            .sortedBy { it.count { ch -> ch == '/' } }

        val targetPath = modInfoCandidates.firstOrNull() ?: return ModInfoMetadata()
        val file = File(workspaceDir, targetPath)
        if (!file.exists()) return ModInfoMetadata()

        val text = runCatching { FileAnalyzer.decodeModTextWithFallback(file.readBytes()) }.getOrNull()
            ?: return ModInfoMetadata()

        return parseModInfoText(text)
    }

    fun parseModInfoText(text: String): ModInfoMetadata {
        var name = ""
        var id = ""
        var modVersion = ""
        var pzVersion = ""
        var description = ""
        val reqs = linkedSetOf<String>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx).trim().lowercase()
            val value = line.substring(eqIdx + 1).trim()
            when (key) {
                "name" -> if (name.isEmpty()) name = value
                "id" -> if (id.isEmpty()) id = value
                "modversion", "version" -> if (modVersion.isEmpty()) modVersion = value
                "versionmin", "pzversion" -> if (pzVersion.isEmpty()) pzVersion = value
                "description" -> if (description.isEmpty()) description = value
                "require" -> value.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { reqs.add(it) }
            }
        }
        return ModInfoMetadata(
            modName = name,
            modId = id,
            modVersion = modVersion,
            pzVersion = pzVersion,
            description = description,
            requiredMods = reqs.toList()
        )
    }
}
