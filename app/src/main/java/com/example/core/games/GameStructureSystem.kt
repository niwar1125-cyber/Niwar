package com.example.core.games

import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslateTxtParser
import java.io.File

enum class GameType(
    val displayNameAr: String,
    val displayNameEn: String,
    val defaultTargetCode: String
) {
    PROJECT_ZOMBOID(
        displayNameAr = "Project Zomboid (Build 41 / 42)",
        displayNameEn = "Project Zomboid",
        defaultTargetCode = "AR"
    ),
    UNITY_LOC_MOD(
        displayNameAr = "مود Unity / JSON Localization",
        displayNameEn = "Unity Localization Mod",
        defaultTargetCode = "ar"
    ),
    GENERIC_JSON_INI_MOD(
        displayNameAr = "مود ألعاب قياسي (JSON / XML / INI / CSV)",
        displayNameEn = "Generic Mod Pack",
        defaultTargetCode = "ar"
    )
}

data class GameStructureAnalysis(
    val gameType: GameType,
    val gameDisplayName: String,
    val modName: String,
    val modRootPath: String,
    val isBuild42: Boolean,
    val sourceLangDetected: String,
    val suggestedTargetLang: String,
    val languageFiles: List<String>,
    val luaLoaderFiles: List<String>,
    val safeEditableFiles: List<String>,
    val protectedBinaryOrMediaFiles: List<String>,
    val getTextReferenceCount: Int,
    val summaryAr: String
)

interface GameStructureAnalyzer {
    val gameType: GameType
    fun matches(relativePaths: List<String>, workspaceDir: File?): Int
    fun analyze(relativePaths: List<String>, workspaceDir: File): GameStructureAnalysis
}

class ProjectZomboidStructureAnalyzer : GameStructureAnalyzer {
    override val gameType: GameType = GameType.PROJECT_ZOMBOID

    override fun matches(relativePaths: List<String>, workspaceDir: File?): Int {
        var score = 0
        val norm = relativePaths.map { it.replace('\\', '/') }
        if (norm.any { it.substringAfterLast('/').equals("mod.info", ignoreCase = true) }) score += 50
        if (norm.any { TranslateTxtParser.isTranslatePath(it) }) score += 45
        if (norm.any { it.contains("media/lua/", ignoreCase = true) || it.contains("media/scripts/", ignoreCase = true) }) score += 40
        if (norm.any { it.endsWith(".lua", ignoreCase = true) }) score += 15
        return score
    }

    override fun analyze(relativePaths: List<String>, workspaceDir: File): GameStructureAnalysis {
        val norm = relativePaths.map { it.replace('\\', '/') }
        val modInfo = ModInfoExtractor.extractFromWorkspace(workspaceDir, norm)
        val pzLang = PzLanguageDetector.analyze(norm, workspaceDir)
        val modInfoFile = norm.firstOrNull { it.substringAfterLast('/').equals("mod.info", ignoreCase = true) }
        val modRoot = modInfoFile?.substringBeforeLast('/', "")?.ifBlank { "/" } ?: "/"

        val langFiles = norm.filter { TranslateTxtParser.isTranslatePath(it) }.sorted()
        val luaFiles = norm.filter { it.endsWith(".lua", ignoreCase = true) }.sorted()
        val safeEditable = norm.filter {
            val k = FileAnalyzer.classifyFile(it)
            k != FileKind.BINARY && k != FileKind.UNSUPPORTED_TEXT
        }.sorted()
        val protectedMedia = norm.filter {
            val k = FileAnalyzer.classifyFile(it)
            k == FileKind.BINARY || k == FileKind.UNSUPPORTED_TEXT
        }.sorted()

        var getTextCount = 0
        for (luaPath in luaFiles) {
            val file = File(workspaceDir, luaPath)
            if (!file.exists()) continue
            val content = runCatching { FileAnalyzer.decodeModTextWithFallback(file.readBytes()) }.getOrNull() ?: continue
            getTextCount += LuaParser.scanGetTextCalls(content, luaPath).size
        }

        val buildLabel = if (pzLang.isBuild42Layout) "Build 42 / مختلط" else "Build 41"
        val summary = buildString {
            append("اللعبة: Project Zomboid ($buildLabel)")
            append(" · ملفات اللغة: ${langFiles.size}")
            append(" · ملفات Lua: ${luaFiles.size}")
            append(" · مراجع getText: $getTextCount")
            append(" · المعيار المقترح: ${pzLang.resolvedArabicCode}")
        }

        return GameStructureAnalysis(
            gameType = GameType.PROJECT_ZOMBOID,
            gameDisplayName = gameType.displayNameAr,
            modName = modInfo.modName.ifBlank { workspaceDir.parentFile?.name ?: "PZ Mod" },
            modRootPath = modRoot,
            isBuild42 = pzLang.isBuild42Layout,
            sourceLangDetected = if (pzLang.hasEnglishSource) "en" else "en",
            suggestedTargetLang = "ar",
            languageFiles = langFiles,
            luaLoaderFiles = luaFiles,
            safeEditableFiles = safeEditable,
            protectedBinaryOrMediaFiles = protectedMedia,
            getTextReferenceCount = getTextCount,
            summaryAr = summary
        )
    }
}

class UnityLocalizationModAnalyzer : GameStructureAnalyzer {
    override val gameType: GameType = GameType.UNITY_LOC_MOD

    override fun matches(relativePaths: List<String>, workspaceDir: File?): Int {
        var score = 0
        val norm = relativePaths.map { it.replace('\\', '/') }
        if (norm.any { it.contains("BepInEx", ignoreCase = true) || it.contains("MelonLoader", ignoreCase = true) }) score += 55
        if (norm.any { it.contains("Localization", ignoreCase = true) || it.contains("/lang/", ignoreCase = true) }) score += 35
        if (norm.any { it.endsWith(".json", ignoreCase = true) || it.endsWith(".csv", ignoreCase = true) }) score += 15
        return score
    }

    override fun analyze(relativePaths: List<String>, workspaceDir: File): GameStructureAnalysis {
        val norm = relativePaths.map { it.replace('\\', '/') }
        val langFiles = norm.filter {
            it.contains("lang", ignoreCase = true) ||
                it.contains("loc", ignoreCase = true) ||
                it.endsWith(".json", ignoreCase = true) ||
                it.endsWith(".csv", ignoreCase = true)
        }.sorted()
        val safeEditable = norm.filter {
            val k = FileAnalyzer.classifyFile(it)
            k != FileKind.BINARY && k != FileKind.UNSUPPORTED_TEXT
        }.sorted()
        val protectedMedia = norm.filter { it !in safeEditable }.sorted()
        return GameStructureAnalysis(
            gameType = GameType.UNITY_LOC_MOD,
            gameDisplayName = gameType.displayNameAr,
            modName = norm.firstOrNull { it.endsWith("manifest.json", ignoreCase = true) }?.substringBeforeLast('/', "/") ?: "Unity Mod",
            modRootPath = "/",
            isBuild42 = false,
            sourceLangDetected = "en",
            suggestedTargetLang = "ar",
            languageFiles = langFiles,
            luaLoaderFiles = emptyList(),
            safeEditableFiles = safeEditable,
            protectedBinaryOrMediaFiles = protectedMedia,
            getTextReferenceCount = 0,
            summaryAr = "اللعبة/المحرك: Unity Localization · ملفات لغة: ${langFiles.size} · آمنة للتعديل: ${safeEditable.size}"
        )
    }
}

class GenericModStructureAnalyzer : GameStructureAnalyzer {
    override val gameType: GameType = GameType.GENERIC_JSON_INI_MOD

    override fun matches(relativePaths: List<String>, workspaceDir: File?): Int = 10

    override fun analyze(relativePaths: List<String>, workspaceDir: File): GameStructureAnalysis {
        val norm = relativePaths.map { it.replace('\\', '/') }
        val safeEditable = norm.filter {
            val k = FileAnalyzer.classifyFile(it)
            k != FileKind.BINARY && k != FileKind.UNSUPPORTED_TEXT
        }.sorted()
        val langFiles = safeEditable.filter {
            val k = FileAnalyzer.classifyFile(it)
            k == FileKind.JSON || k == FileKind.XML || k == FileKind.INI || k == FileKind.CSV ||
                k == FileKind.PROPERTIES || k == FileKind.YAML || k == FileKind.PO
        }
        val protectedMedia = norm.filter { it !in safeEditable }.sorted()
        return GameStructureAnalysis(
            gameType = GameType.GENERIC_JSON_INI_MOD,
            gameDisplayName = gameType.displayNameAr,
            modName = "Mod Pack",
            modRootPath = "/",
            isBuild42 = false,
            sourceLangDetected = "en",
            suggestedTargetLang = "ar",
            languageFiles = langFiles,
            luaLoaderFiles = emptyList(),
            safeEditableFiles = safeEditable,
            protectedBinaryOrMediaFiles = protectedMedia,
            getTextReferenceCount = 0,
            summaryAr = "بنية مود قياسية (JSON/XML/YAML/PO/INI/CSV) · ملفات نصية: ${safeEditable.size}"
        )
    }
}

object GameStructureRegistry {
    private val analyzers = mutableListOf<GameStructureAnalyzer>(
        ProjectZomboidStructureAnalyzer(),
        UnityLocalizationModAnalyzer(),
        GenericModStructureAnalyzer()
    )

    fun registerAnalyzer(analyzer: GameStructureAnalyzer) {
        analyzers.removeAll { it.gameType == analyzer.gameType && it::class == analyzer::class }
        analyzers.add(0, analyzer)
    }

    fun registeredAnalyzers(): List<GameStructureAnalyzer> = analyzers.toList()

    fun detect(relativePaths: List<String>, workspaceDir: File): GameStructureAnalysis {
        val chosen = analyzers.maxByOrNull { it.matches(relativePaths, workspaceDir) }
            ?: analyzers.last()
        return chosen.analyze(relativePaths, workspaceDir)
    }
}
