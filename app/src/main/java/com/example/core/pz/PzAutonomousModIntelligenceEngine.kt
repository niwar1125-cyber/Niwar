package com.example.core.pz

import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslateTxtParser
import com.example.data.local.ModFileEntity
import com.example.data.local.TranslationEntryEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class PzFileDomainRole(val labelAr: String) {
    DIALOGUE_AND_RADIO("الحوارات والراديو والوسائط"),
    CHARACTERS_AND_NPCS("الشخصيات والسمات والـ NPC"),
    LOCATIONS_AND_MAPS("المواقع والخرائط والمخابئ"),
    SETTINGS_AND_UI("الإعدادات والقوائم وSandbox"),
    ITEMS_AND_RECIPES("العناصر والوصفات والمركبات"),
    LUA_CODE("أكواد Lua البرمجية"),
    DATA_CONFIG("ملفات JSON / XML / التكوين"),
    BINARY_OR_MEDIA("وسائط وموارد ثابتة")
}

enum class PzEntityKind(val labelAr: String) {
    CHARACTER("شخصية / NPC"),
    LOCATION("مكان / منطقة"),
    ITEM("عنصر / أداة"),
    DIALOGUE("حوار / إذاعة"),
    EVENT("حدث برمجي Event"),
    SETTING("إعداد Sandbox / UI"),
    TERM("مصطلح موحد")
}

data class PzDomainEntity(
    val id: String,
    val kind: PzEntityKind,
    val name: String,
    val definedInFile: String,
    val canonicalArabic: String = "",
    val metadata: String = ""
)

data class PzEntityRelation(
    val fromEntityId: String,
    val toEntityId: String,
    val relationType: String, // e.g. SPEAKS_IN, TRANSLATED_BY, TRIGGERS_UI, REFERENCES_LOCATION
    val sourceFile: String,
    val targetFile: String,
    val evidenceSnippet: String
)

data class PzCrossFileDatabase(
    val entities: List<PzDomainEntity>,
    val relations: List<PzEntityRelation>,
    val charactersCount: Int,
    val locationsCount: Int,
    val itemsCount: Int,
    val dialoguesCount: Int,
    val eventsCount: Int,
    val settingsCount: Int,
    val termsCount: Int,
    val crossFileLinksCount: Int,
    val summaryAr: String
) {
    fun contextHintForEntry(entry: TranslationEntryEntity): String {
        val textLower = "${entry.sourceText} ${entry.keyName.orEmpty()}".lowercase(Locale.ROOT)
        val related = entities.filter { ent ->
            ent.definedInFile == entry.filePath ||
                (ent.name.length >= 4 && textLower.contains(ent.name.lowercase(Locale.ROOT)))
        }.take(4)
        if (related.isEmpty()) return ""
        val relLinks = relations.filter { rel ->
            rel.sourceFile == entry.filePath || rel.targetFile == entry.filePath ||
                related.any { it.id == rel.fromEntityId || it.id == rel.toEntityId }
        }.take(3)
        return buildString {
            append("كيانات مرتبطة: ")
            append(related.joinToString("، ") { "${it.name}[${it.kind.labelAr}]" })
            if (relLinks.isNotEmpty()) {
                append(" | علاقات: ")
                append(relLinks.joinToString("؛ ") { "${it.sourceFile.substringAfterLast('/')}→${it.targetFile.substringAfterLast('/')}(${it.relationType})" })
            }
        }
    }
}

data class PzLanguageLoaderVerification(
    val resolvedCode: String,
    val loaderVerified: Boolean,
    val hasValidLanguageTxt: Boolean,
    val hasMatchingEnSourceRoot: Boolean,
    val hasB42SeparateTranslateRoot: Boolean,
    val syntaxValidArFiles: Int,
    val issuesAr: List<String>,
    val summaryAr: String
)

data class PzModIntelligenceReport(
    val modName: String,
    val modId: String,
    val pzVersion: PzVersionScope,
    val programmingLanguages: List<String>,
    val fileRolesByPath: Map<String, PzFileDomainRole>,
    val dialogueFiles: List<String>,
    val characterFiles: List<String>,
    val locationFiles: List<String>,
    val settingsUiFiles: List<String>,
    val itemRecipeFiles: List<String>,
    val luaFiles: List<String>,
    val translatableStringsCount: Int,
    val nonTranslatableProtectedCount: Int,
    val languageProfile: PzLanguageProfile,
    val loaderVerification: PzLanguageLoaderVerification,
    val crossFileDb: PzCrossFileDatabase,
    val ragEvidenceSummaryAr: String,
    val summaryAr: String
)

/**
 * Autonomous Mod Intelligence Engine specialized exclusively in Project Zomboid (B41 & B42):
 * 1. Scans full mod folder/file structure and identifies B41 vs B42 vs Hybrid layout.
 * 2. Classifies dialogue, characters/NPCs, maps/locations, sandbox/UI, items/scripts, and Lua code.
 * 3. Reconstructs an internal Cross-File Relationship Database linking characters, places,
 *    items, events, settings, and dialogues across distinct files.
 * 4. Verifies genuine in-game AR / ARB loading prerequisites (language.txt UTF-8, paths, getText coverage).
 */
object PzAutonomousModIntelligenceEngine {

    private val CHARACTER_DEF_REGEX = Regex(
        """(?:TraitFactory\.addTrait|ProfessionFactory\.addProfession|addSurvivor|createSurvivor|SurvivorFactory\.\w+)\s*\(\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val SCRIPT_ITEM_REGEX = Regex("""^\s*(?:item|entity|craftRecipe|recipe|vehicle)\s+([A-Za-z0-9_.\-]+)""", RegexOption.MULTILINE)
    private val LUA_EVENT_REGEX = Regex("""Events\.(On[A-Za-z0-9_]+|Every[A-Za-z0-9_]+)\s*\.\s*Add\s*\(\s*([A-Za-z0-9_.:]+)?""")
    private val SANDBOX_OPT_REGEX = Regex("""^\s*option\s+([A-Za-z0-9_.]+)\s*\{""", RegexOption.MULTILINE)
    private val KNOWN_PZ_LOCATIONS = listOf(
        "Knox Country", "Muldraugh", "West Point", "Rosewood", "Riverside",
        "Louisville", "March Ridge", "Echo Creek", "Brandenburg", "Irvington"
    )

    fun classifyPzFileRole(path: String, sampleContent: String = ""): PzFileDomainRole {
        val p = path.replace('\\', '/').lowercase(Locale.ROOT)
        val kind = FileAnalyzer.classifyFile(path)
        if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) {
            return PzFileDomainRole.BINARY_OR_MEDIA
        }
        return when {
            p.contains("recorded_media") || p.contains("dynamicradio") || p.contains("dialogue") ||
                p.contains("speech") || p.contains("radiodata") -> PzFileDomainRole.DIALOGUE_AND_RADIO
            p.contains("npc") || p.contains("survivor") || p.contains("trait") || p.contains("profession") ||
                p.contains("character") || sampleContent.contains("TraitFactory") || sampleContent.contains("ProfessionFactory") ->
                PzFileDomainRole.CHARACTERS_AND_NPCS
            p.contains("/maps/") || p.endsWith("map.info") || p.contains("spawnregions") ||
                p.contains("stash_") || p.contains("worldobjects") -> PzFileDomainRole.LOCATIONS_AND_MAPS
            p.contains("sandbox") || p.contains("ui_") || p.contains("ig_ui") || p.contains("tooltip") ||
                p.contains("contextmenu") || p.contains("moodles") || p.contains("modoptions") -> PzFileDomainRole.SETTINGS_AND_UI
            p.contains("/scripts/") || p.contains("itemname") || p.contains("recipes_") ||
                p.contains("craftrecipe") || p.contains("entity_") || p.contains("fluid_") || p.contains("vehicles") ->
                PzFileDomainRole.ITEMS_AND_RECIPES
            p.endsWith(".lua") -> PzFileDomainRole.LUA_CODE
            p.endsWith(".json") || p.endsWith(".xml") || p.endsWith(".ini") || p.endsWith(".cfg") || p.endsWith(".properties") ->
                PzFileDomainRole.DATA_CONFIG
            else -> PzFileDomainRole.SETTINGS_AND_UI
        }
    }

    fun analyzeMod(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        arabicCodeMode: PzArabicCodeMode = PzArabicCodeMode.AUTO
    ): PzModIntelligenceReport {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val relPaths = files.map { it.relativePath.replace('\\', '/') }
        val modInfo = ModInfoExtractor.extractFromWorkspace(originalRoot, relPaths)
        val modInfoRaw = relPaths.firstOrNull { it.substringAfterLast('/').equals("mod.info", ignoreCase = true) }
            ?.let { runCatching { File(originalRoot, it).readText(StandardCharsets.UTF_8) }.getOrDefault("") }
            .orEmpty()

        val pzVersion = PzKnowledgeRagEngine.inferVersionFromPathsAndContent(relPaths, modInfoRaw)
        val langProfile = PzLanguageDetector.analyze(relPaths, originalRoot, arabicCodeMode)

        val rolesMap = linkedMapOf<String, PzFileDomainRole>()
        val fileTexts = HashMap<String, String>()
        val progLangs = linkedSetOf<String>()

        for (mf in files) {
            val rel = mf.relativePath.replace('\\', '/')
            val f = File(originalRoot, rel)
            val txt = if (f.exists() && f.isFile && f.length() <= 512 * 1024L &&
                FileAnalyzer.classifyFile(rel) != FileKind.BINARY
            ) {
                runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull().orEmpty()
            } else ""
            if (txt.isNotEmpty()) fileTexts[rel] = txt
            rolesMap[rel] = classifyPzFileRole(rel, txt)

            when (f.extension.lowercase(Locale.ROOT)) {
                "lua" -> progLangs.add("Lua (Kahlua 5.1)")
                "json" -> progLangs.add("JSON")
                "xml" -> progLangs.add("XML")
                "txt" -> if (TranslateTxtParser.isTranslatePath(rel)) progLangs.add("PZ Translate Table") else if (rel.contains("scripts", true)) progLangs.add("PZ Script")
                "ini", "cfg", "properties" -> progLangs.add("Config INI/Properties")
            }
        }

        val crossDb = buildCrossFileDatabase(relPaths, fileTexts, entries)
        val loaderCheck = verifyArabicLoader(originalRoot, relPaths, langProfile, entries, pzVersion)

        val sampleLua = fileTexts.entries.firstOrNull { it.key.endsWith(".lua", true) }
        val ragProbe = PzKnowledgeRagEngine.retrieve(
            filePath = sampleLua?.key ?: relPaths.firstOrNull().orEmpty(),
            snippetOrQuery = sampleLua?.value?.take(600) ?: modInfoRaw,
            targetVersion = pzVersion
        )

        val dialogueFiles = rolesMap.filterValues { it == PzFileDomainRole.DIALOGUE_AND_RADIO }.keys.sorted()
        val characterFiles = rolesMap.filterValues { it == PzFileDomainRole.CHARACTERS_AND_NPCS }.keys.sorted()
        val locationFiles = rolesMap.filterValues { it == PzFileDomainRole.LOCATIONS_AND_MAPS }.keys.sorted()
        val settingsFiles = rolesMap.filterValues { it == PzFileDomainRole.SETTINGS_AND_UI }.keys.sorted()
        val itemFiles = rolesMap.filterValues { it == PzFileDomainRole.ITEMS_AND_RECIPES }.keys.sorted()
        val luaFiles = rolesMap.filterValues { it == PzFileDomainRole.LUA_CODE }.keys.sorted()

        val protectedCount = files.count { FileAnalyzer.classifyFile(it.relativePath) == FileKind.BINARY } +
            entries.count { it.status == "SKIPPED" }

        val summary = buildString {
            append("Project Zomboid (${pzVersion.labelAr}) · ")
            append("ملفات: ${files.size} · نصوص: ${entries.size} · ")
            append("كيانات مترابطة: ${crossDb.entities.size} (${crossDb.crossFileLinksCount} علاقة بين الملفات) · ")
            append(if (loaderCheck.loaderVerified) "نظام ${loaderCheck.resolvedCode} مهيأ" else "يحتاج تهيئة ${loaderCheck.resolvedCode}")
        }

        return PzModIntelligenceReport(
            modName = modInfo.modName.ifBlank { "Project Zomboid Mod" },
            modId = modInfo.modId,
            pzVersion = pzVersion,
            programmingLanguages = progLangs.toList().ifEmpty { listOf("Project Zomboid Assets") },
            fileRolesByPath = rolesMap,
            dialogueFiles = dialogueFiles,
            characterFiles = characterFiles,
            locationFiles = locationFiles,
            settingsUiFiles = settingsFiles,
            itemRecipeFiles = itemFiles,
            luaFiles = luaFiles,
            translatableStringsCount = entries.size,
            nonTranslatableProtectedCount = protectedCount,
            languageProfile = langProfile,
            loaderVerification = loaderCheck,
            crossFileDb = crossDb,
            ragEvidenceSummaryAr = ragProbe.antiHallucinationNoticeAr,
            summaryAr = summary
        )
    }

    fun buildCrossFileDatabase(
        relPaths: List<String>,
        fileTexts: Map<String, String>,
        entries: List<TranslationEntryEntity>
    ): PzCrossFileDatabase {
        val entities = linkedMapOf<String, PzDomainEntity>()
        val relations = mutableListOf<PzEntityRelation>()

        fun addEntity(kind: PzEntityKind, name: String, file: String, arabic: String = "", meta: String = ""): PzDomainEntity {
            val clean = name.trim()
            val id = "${kind.name}:${clean.lowercase(Locale.ROOT)}"
            return entities.getOrPut(id) {
                PzDomainEntity(id = id, kind = kind, name = clean, definedInFile = file, canonicalArabic = arabic, metadata = meta)
            }
        }

        // 1. Extract characters/traits/professions, script items, Lua events, Sandbox options, and map locations
        for ((path, text) in fileTexts) {
            if (path.endsWith(".lua", ignoreCase = true)) {
                CHARACTER_DEF_REGEX.findAll(text).forEach { m ->
                    val charOrTrait = m.groupValues[1]
                    addEntity(PzEntityKind.CHARACTER, charOrTrait, path, meta = "Lua Character/Trait/NPC")
                }
                LUA_EVENT_REGEX.findAll(text).forEach { m ->
                    val ev = "Events.${m.groupValues[1]}"
                    val handler = m.groupValues[2].ifBlank { "anonymous" }
                    addEntity(PzEntityKind.EVENT, ev, path, meta = "Handler: $handler")
                }
                val isNpcLua = path.contains("npc", ignoreCase = true) || path.contains("survivor", ignoreCase = true)
                if (isNpcLua) {
                    Regex("""\b(?:npc|survivor|characterName|name)\s*=\s*["']([A-Za-z][A-Za-z0-9 _'-]{2,32})["']""", RegexOption.IGNORE_CASE)
                        .findAll(text).forEach { m ->
                            addEntity(PzEntityKind.CHARACTER, m.groupValues[1], path, meta = "Lua NPC Character")
                        }
                }
                LuaParser.scanGetTextCalls(text, path).forEach { call ->
                    val uiEnt = addEntity(PzEntityKind.TERM, call.key, path, meta = "Lua getText reference")
                    // Link Events inside same Lua file to this UI key
                    entities.values.filter { it.kind == PzEntityKind.EVENT && it.definedInFile == path }.forEach { ev ->
                        relations.add(
                            PzEntityRelation(ev.id, uiEnt.id, "TRIGGERS_TEXT", path, path, "getText(\"${call.key}\")")
                        )
                    }
                    // Link Lua getText("Key") across files to matching Translate entries
                    entries.filter { it.keyName == call.key && it.filePath != path }.forEach { targetEntry ->
                        val targetEnt = addEntity(
                            PzEntityKind.DIALOGUE,
                            call.key,
                            targetEntry.filePath,
                            arabic = targetEntry.translatedText,
                            meta = "Translate Entry for getText"
                        )
                        relations.add(
                            PzEntityRelation(uiEnt.id, targetEnt.id, "LUA_TO_TRANSLATE_KEY", path, targetEntry.filePath, "getText(\"${call.key}\")")
                        )
                    }
                }
            }

            if (path.contains("scripts", ignoreCase = true) && path.endsWith(".txt", ignoreCase = true)) {
                SCRIPT_ITEM_REGEX.findAll(text).forEach { m ->
                    val itemName = m.groupValues[1]
                    addEntity(PzEntityKind.ITEM, itemName, path, meta = "PZ Script Definition")
                }
            }

            if (path.endsWith("sandbox-options.txt", ignoreCase = true)) {
                SANDBOX_OPT_REGEX.findAll(text).forEach { m ->
                    addEntity(PzEntityKind.SETTING, m.groupValues[1], path, meta = "Sandbox Option")
                }
            }

            if (path.endsWith("map.info", ignoreCase = true) || path.contains("/maps/", ignoreCase = true)) {
                val mapName = path.substringAfter("/maps/", "").substringBefore('/').ifBlank { "CustomZone" }
                addEntity(PzEntityKind.LOCATION, mapName, path, meta = "Map Directory")
            }

            for (loc in KNOWN_PZ_LOCATIONS) {
                if (text.contains(loc, ignoreCase = true)) {
                    addEntity(PzEntityKind.LOCATION, loc, path, meta = "PZ Vanilla/Mod Location Mention")
                }
            }
        }

        // 2. Link translation entries (dialogues, characters, items, settings, locations) to code/script definitions across files!
        val snapshotEntities = entities.values.toList()
        for (entry in entries) {
            val pathLower = entry.filePath.lowercase(Locale.ROOT)
            val key = entry.keyName.orEmpty()
            val keyClean = key.substringAfter("ItemName_Base.").substringAfter("ItemName_")
                .substringAfter("UI_trait_").substringAfter("UI_prof_")
                .substringAfter("Sandbox_").substringBefore("_tooltip")

            if (pathLower.contains("recorded_media") || pathLower.contains("dynamicradio") ||
                pathLower.contains("dialogue") || pathLower.contains("speech") || entry.sourceText.length >= 45
            ) {
                val dlg = addEntity(
                    PzEntityKind.DIALOGUE,
                    key.ifBlank { entry.sourceText.take(32) },
                    entry.filePath,
                    arabic = entry.translatedText,
                    meta = "Dialogue/Media line"
                )
                // Cross-file character or location link!
                for (ent in snapshotEntities) {
                    if (ent.definedInFile != entry.filePath && ent.name.length >= 3 &&
                        (entry.sourceText.contains(ent.name, ignoreCase = true) || key.contains(ent.name, ignoreCase = true))
                    ) {
                        val relType = when (ent.kind) {
                            PzEntityKind.CHARACTER -> "SPEAKER_OR_CHARACTER_LINK"
                            PzEntityKind.LOCATION -> "LOCATION_MENTION_LINK"
                            PzEntityKind.ITEM -> "ITEM_CONTEXT_LINK"
                            else -> "CROSS_FILE_REF"
                        }
                        relations.add(
                            PzEntityRelation(ent.id, dlg.id, relType, ent.definedInFile, entry.filePath, entry.sourceText.take(60))
                        )
                    }
                }
            }

            // Link Item definitions <-> ItemName / Tooltip
            if (key.isNotBlank()) {
                val matchedItems = snapshotEntities.filter {
                    it.kind == PzEntityKind.ITEM &&
                        (it.name.equals(keyClean, true) || key.endsWith(it.name, true))
                }
                for (itemEnt in matchedItems) {
                    val trEnt = addEntity(PzEntityKind.TERM, key, entry.filePath, arabic = entry.translatedText)
                    if (itemEnt.definedInFile != entry.filePath) {
                        relations.add(
                            PzEntityRelation(itemEnt.id, trEnt.id, "TRANSLATED_BY", itemEnt.definedInFile, entry.filePath, "$key = \"${entry.sourceText}\"")
                        )
                    }
                }

                // Link Sandbox option <-> Sandbox_*_AR.txt
                val matchedOpts = snapshotEntities.filter {
                    it.kind == PzEntityKind.SETTING &&
                        key.contains(it.name.replace('.', '_'), ignoreCase = true)
                }
                for (opt in matchedOpts) {
                    val trEnt = addEntity(PzEntityKind.SETTING, key, entry.filePath, arabic = entry.translatedText)
                    if (opt.definedInFile != entry.filePath) {
                        relations.add(
                            PzEntityRelation(opt.id, trEnt.id, "OPTION_LABEL_LINK", opt.definedInFile, entry.filePath, key)
                        )
                    }
                }
            }
        }

        val distinctRelations = relations.distinctBy { "${it.fromEntityId}->${it.toEntityId}:${it.targetFile}" }
        val finalEntities = entities.values.toList()
        val cChar = finalEntities.count { it.kind == PzEntityKind.CHARACTER }
        val cLoc = finalEntities.count { it.kind == PzEntityKind.LOCATION }
        val cItem = finalEntities.count { it.kind == PzEntityKind.ITEM }
        val cDlg = finalEntities.count { it.kind == PzEntityKind.DIALOGUE }
        val cEv = finalEntities.count { it.kind == PzEntityKind.EVENT }
        val cSet = finalEntities.count { it.kind == PzEntityKind.SETTING }
        val cTerm = finalEntities.count { it.kind == PzEntityKind.TERM }
        val crossCount = distinctRelations.count { it.sourceFile != it.targetFile }

        return PzCrossFileDatabase(
            entities = finalEntities,
            relations = distinctRelations,
            charactersCount = cChar,
            locationsCount = cLoc,
            itemsCount = cItem,
            dialoguesCount = cDlg,
            eventsCount = cEv,
            settingsCount = cSet,
            termsCount = cTerm,
            crossFileLinksCount = crossCount,
            summaryAr = "خريطة الكيانات: شخصيات=$cChar، أماكن=$cLoc، عناصر=$cItem، حوارات=$cDlg، أحداث=$cEv، إعدادات=$cSet ($crossCount رابطاً عابراً للملفات)."
        )
    }

    /**
     * Never assume creating Translate/AR guarantees the game reads it:
     * validates language.txt UTF-8 charset, EN->AR root mirroring, B42 42/ root coverage,
     * and Lua table syntax validity.
     */
    fun verifyArabicLoader(
        workspaceRoot: File,
        relPaths: List<String>,
        profile: PzLanguageProfile,
        entries: List<TranslationEntryEntity>,
        pzVersion: PzVersionScope
    ): PzLanguageLoaderVerification {
        val code = profile.resolvedArabicCode
        val issues = mutableListOf<String>()
        var hasValidLangTxt = false
        var validSyntaxArCount = 0

        for (root in profile.translateRoots) {
            val ltPath = "${root.translateBasePath}/$code/language.txt"
            val ltFile = File(workspaceRoot, ltPath)
            if (ltFile.exists()) {
                val txt = runCatching { FileAnalyzer.decodeModTextWithFallback(ltFile.readBytes()) }.getOrDefault("")
                if (PzLanguageDetector.isValidLanguageTxt(txt)) {
                    hasValidLangTxt = true
                } else {
                    issues.add("ملف $ltPath موجود لكنه لا يحتوي charset = UTF-8 صراحةً.")
                }
            } else {
                issues.add("ملف $ltPath مفقود حالياً (يجب توليده لضمان قراءة اللعبة للعربية).")
            }
        }

        val arFiles = relPaths.filter {
            val norm = it.replace('\\', '/')
            norm.contains("/Translate/$code/", ignoreCase = true) && norm.endsWith("_$code.txt", ignoreCase = true)
        }
        for (arPath in arFiles) {
            val f = File(workspaceRoot, arPath)
            if (!f.exists()) continue
            val content = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            val hasTableHeader = Regex("""[A-Za-z0-9_]+\s*=\s*\{""").containsMatchIn(content)
            val openBraces = content.count { it == '{' }
            val closeBraces = content.count { it == '}' }
            if (hasTableHeader && openBraces == closeBraces && openBraces > 0) {
                validSyntaxArCount++
            } else {
                issues.add("بنية جدول Lua في $arPath غير متوازنة (أقواس أو رأس جدول مفقود).")
            }
        }

        val hasB42SeparateRoot = profile.translateRoots.any {
            it.translateBasePath.startsWith("42/", ignoreCase = true) ||
                it.translateBasePath.startsWith("42.0/", ignoreCase = true)
        }
        if (pzVersion == PzVersionScope.B42 && !hasB42SeparateRoot && profile.translateRoots.isNotEmpty()) {
            issues.add("تنبيه B42: المود مصنف Build 42 لكن جذر Translate خارج مجلد 42/ — تحقق من مسار التحميل.")
        }

        val translatedExists = entries.any { it.translatedText.isNotBlank() }
        val verified = profile.hasEnglishSource && (arFiles.isNotEmpty() || translatedExists) && hasValidLangTxt && issues.none { it.contains("غير متوازنة") }
        val summary = if (verified) {
            "التحقق الفعلي من محمل $code: جاهز للقراءة داخل اللعبة (language.txt UTF-8 + $validSyntaxArCount ملف سليم)."
        } else {
            "محمل $code غير مكتمل بعد: ${issues.firstOrNull() ?: "يلزم تصدير ملفات $code مع language.txt"}."
        }
        return PzLanguageLoaderVerification(
            resolvedCode = code,
            loaderVerified = verified,
            hasValidLanguageTxt = hasValidLangTxt,
            hasMatchingEnSourceRoot = profile.hasEnglishSource,
            hasB42SeparateTranslateRoot = hasB42SeparateRoot,
            syntaxValidArFiles = validSyntaxArCount,
            issuesAr = issues,
            summaryAr = summary
        )
    }
}
