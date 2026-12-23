package com.example.core.universal

import android.graphics.BitmapFactory
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslateTxtParser
import java.io.File
import java.nio.charset.StandardCharsets

// ---- 1. Encoding Intelligence ----

data class FileEncodingDiagnostic(
    val relativePath: String,
    val detectedCharset: String,
    val hasUtf8Bom: Boolean,
    val hasReplacementChars: Boolean,
    val hasMojibakeQuestionRuns: Boolean
)

data class EncodingIntelligenceOutput(
    val scannedTextFiles: Int,
    val bomFilesCount: Int,
    val nonUtf8Count: Int,
    val replacementOrQmarkFilesCount: Int,
    val diagnostics: List<FileEncodingDiagnostic>
)

object EncodingIntelligenceEngine {
    private val QMARK_RUN = Regex("""\?{3,}""")

    fun execute(
        workspaceDir: File,
        relativePaths: List<String>,
        bus: EngineMessageBus
    ): Pair<EncodingIntelligenceOutput, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        val logs = mutableListOf<String>()
        val errors = mutableListOf<EngineError>()
        val diags = mutableListOf<FileEncodingDiagnostic>()

        var bomCount = 0
        var nonUtf8Count = 0
        var corruptCount = 0

        for (rel in relativePaths) {
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) continue
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue
            val bytes = f.readBytes()
            val hasBom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            val hasUtf16Bom = (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())

            val strict = runCatching { FileAnalyzer.decodeUtf8Strict(bytes) }
            val charsetName = when {
                hasUtf16Bom -> "UTF-16"
                hasBom -> "UTF-8-BOM"
                strict.isSuccess -> "UTF-8"
                else -> "Windows-1256/Fallback"
            }
            val text = strict.getOrElse { FileAnalyzer.decodeModTextWithFallback(bytes) }
            val hasRepl = text.contains('\uFFFD')
            val hasQmarks = QMARK_RUN.containsMatchIn(text)

            if (hasBom) {
                bomCount++
                errors.add(EngineError(EngineStageId.ENCODING_INTELLIGENCE, rel, "UTF8_BOM", "وجود علامة UTF-8 BOM في $rel"))
            }
            if (strict.isFailure) {
                nonUtf8Count++
                errors.add(EngineError(EngineStageId.ENCODING_INTELLIGENCE, rel, "NON_UTF8", "ترميز غير UTF-8 في $rel ($charsetName)"))
            }
            if (hasRepl || hasQmarks) {
                corruptCount++
                errors.add(EngineError(EngineStageId.ENCODING_INTELLIGENCE, rel, "CORRUPT_GLYPHS", "رُصدت ??? أو U+FFFD في $rel", isCritical = true))
            }

            diags.add(
                FileEncodingDiagnostic(
                    relativePath = rel,
                    detectedCharset = charsetName,
                    hasUtf8Bom = hasBom,
                    hasReplacementChars = hasRepl,
                    hasMojibakeQuestionRuns = hasQmarks
                )
            )
        }

        val out = EncodingIntelligenceOutput(
            scannedTextFiles = diags.size,
            bomFilesCount = bomCount,
            nonUtf8Count = nonUtf8Count,
            replacementOrQmarkFilesCount = corruptCount,
            diagnostics = diags
        )
        logs.add("تم فحص ${diags.size} ملف نصي: BOM=$bomCount، غير UTF-8=$nonUtf8Count، تالفة=$corruptCount")
        bus.publish(
            from = EngineStageId.ENCODING_INTELLIGENCE,
            topic = "ENCODING_DIAGNOSTIC",
            payloadSummary = "ملفات: ${diags.size}, BOM=$bomCount, غير UTF-8=$nonUtf8Count, تالفة=$corruptCount",
            metrics = mapOf("bom" to "$bomCount", "nonUtf8" to "$nonUtf8Count", "corrupt" to "$corruptCount")
        )

        val status = when {
            corruptCount > 0 || nonUtf8Count > 0 -> EngineExecStatus.WARNING
            bomCount > 0 -> EngineExecStatus.WARNING
            else -> EngineExecStatus.SUCCESS
        }
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.ENCODING_INTELLIGENCE,
            status = status,
            inputSummaryAr = "${relativePaths.size} مساراً في مساحة العمل",
            outputSummaryAr = "UTF-8 سليمة: ${diags.size - nonUtf8Count - bomCount}/${diags.size}",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("scanned" to "${diags.size}", "bom" to "$bomCount", "nonUtf8" to "$nonUtf8Count"),
            logs = logs,
            errors = errors
        )
        return out to rec
    }
}

// ---- 2. Localization Framework Detection ----

enum class DetectedLocalizationFramework(val labelAr: String) {
    PZ_TRANSLATE_AR("Project Zomboid Translate (AR)"),
    PZ_TRANSLATE_ARB("Project Zomboid Translate (ARB - Legacy)"),
    GETTEXT_PO("Gettext (.po / .pot)"),
    JAVA_PROPERTIES("Java ResourceBundle (.properties)"),
    YAML_I18N("YAML Localization (.yml / .yaml)"),
    UNITY_JSON("Unity / JSON Localization"),
    XML_STRING_RESOURCES("XML String Resources"),
    MIXED_OR_GENERIC("نصوص عامة مختلطة")
}

data class FrameworkDetectionOutput(
    val primaryFramework: DetectedLocalizationFramework,
    val detectedFrameworks: Set<DetectedLocalizationFramework>,
    val resolvedPzArabicCode: String,
    val requiresLegacyArabicShaping: Boolean,
    val isBuild42: Boolean
)

object LocalizationFrameworkDetector {
    fun execute(
        workspaceDir: File,
        relativePaths: List<String>,
        arabicMode: PzArabicCodeMode,
        bus: EngineMessageBus
    ): Pair<FrameworkDetectionOutput, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        val found = linkedSetOf<DetectedLocalizationFramework>()
        val pzProfile = PzLanguageDetector.analyze(relativePaths, workspaceDir, arabicMode)

        if (pzProfile.translateRoots.isNotEmpty() || relativePaths.any { TranslateTxtParser.isTranslatePath(it) }) {
            if (pzProfile.resolvedArabicCode == "ARB") found.add(DetectedLocalizationFramework.PZ_TRANSLATE_ARB)
            else found.add(DetectedLocalizationFramework.PZ_TRANSLATE_AR)
        }
        if (relativePaths.any { it.endsWith(".po", true) || it.endsWith(".pot", true) }) {
            found.add(DetectedLocalizationFramework.GETTEXT_PO)
        }
        if (relativePaths.any { it.endsWith(".properties", true) }) {
            found.add(DetectedLocalizationFramework.JAVA_PROPERTIES)
        }
        if (relativePaths.any { it.endsWith(".yml", true) || it.endsWith(".yaml", true) }) {
            found.add(DetectedLocalizationFramework.YAML_I18N)
        }
        if (relativePaths.any { it.endsWith(".json", true) }) {
            found.add(DetectedLocalizationFramework.UNITY_JSON)
        }
        if (relativePaths.any { it.endsWith(".xml", true) }) {
            found.add(DetectedLocalizationFramework.XML_STRING_RESOURCES)
        }
        if (found.isEmpty()) found.add(DetectedLocalizationFramework.MIXED_OR_GENERIC)

        val primary = found.first()
        // Modern Zomdroid/PZ Build 41-42, Unity, YAML, PO, JSON, Properties render logical UTF-8 Arabic cleanly via ICU/HarfBuzz
        val legacyShaping = false

        val out = FrameworkDetectionOutput(
            primaryFramework = primary,
            detectedFrameworks = found,
            resolvedPzArabicCode = pzProfile.resolvedArabicCode,
            requiresLegacyArabicShaping = legacyShaping,
            isBuild42 = pzProfile.isBuild42Layout
        )
        bus.publish(
            from = EngineStageId.FRAMEWORK_DETECTION,
            topic = "FRAMEWORK_DETECTED",
            payloadSummary = "${primary.labelAr} · رمز PZ: ${pzProfile.resolvedArabicCode} · تشكيل قسري: $legacyShaping",
            metrics = mapOf("framework" to primary.name, "pzCode" to pzProfile.resolvedArabicCode, "b42" to "${pzProfile.isBuild42Layout}")
        )
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.FRAMEWORK_DETECTION,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "${relativePaths.size} ملفاً",
            outputSummaryAr = "${primary.labelAr} (${found.size} أنظمة مرصودة)",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("primary" to primary.name, "pzArabicCode" to pzProfile.resolvedArabicCode),
            logs = listOf(pzProfile.detectionSummaryAr)
        )
        return out to rec
    }
}

// ---- 3. Reverse Engineering & Code Structure Engine ----

data class ReverseEngineeringOutput(
    val luaFilesAnalyzed: Int,
    val functionsFound: Int,
    val eventHooksFound: Int,
    val uiWidgetClassesFound: Int,
    val scriptBlocksFound: Int,
    val sampleSymbols: List<String>
)

object ReverseEngineeringEngine {
    private val FUNC_PATTERN = Regex("""\bfunction\s+([A-Za-z_][A-Za-z0-9_.:]*)""")
    private val EVENT_PATTERN = Regex("""\bEvents\.([A-Za-z0-9_]+)\.Add""")
    private val UI_CLASS_PATTERN = Regex("""(ISPanel|ISCollapsableWindow|ISTabPanel|ISRichTextPanel|ISContextMenu)""")
    private val SCRIPT_BLOCK_PATTERN = Regex("""\b(item|recipe|fixing|evolvedrecipe)\s+([A-Za-z0-9_]+)""")

    fun execute(
        workspaceDir: File,
        relativePaths: List<String>,
        bus: EngineMessageBus
    ): Pair<ReverseEngineeringOutput, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        var luaCount = 0
        var funcs = 0
        var events = 0
        var uiWidgets = 0
        var scriptBlocks = 0
        val samples = mutableListOf<String>()
        val errors = mutableListOf<EngineError>()

        for (rel in relativePaths) {
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind == FileKind.LUA) {
                luaCount++
                val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
                FUNC_PATTERN.findAll(text).forEach { m ->
                    funcs++
                    if (samples.size < 12) samples.add("fn ${m.groupValues[1]}")
                }
                EVENT_PATTERN.findAll(text).forEach { m ->
                    events++
                    if (samples.size < 16) samples.add("Events.${m.groupValues[1]}")
                }
                uiWidgets += UI_CLASS_PATTERN.findAll(text).count()
            } else if (rel.contains("media/scripts/", ignoreCase = true) && rel.endsWith(".txt", ignoreCase = true)) {
                val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
                SCRIPT_BLOCK_PATTERN.findAll(text).forEach { m ->
                    scriptBlocks++
                    if (samples.size < 20) samples.add("${m.groupValues[1]}:${m.groupValues[2]}")
                }
            }
        }

        val out = ReverseEngineeringOutput(luaCount, funcs, events, uiWidgets, scriptBlocks, samples)
        bus.publish(
            from = EngineStageId.REVERSE_ENGINEERING,
            topic = "AST_AND_SYMBOLS",
            payloadSummary = "Lua=$luaCount, دوال=$funcs, Events=$events, وصفات/أدوات=$scriptBlocks",
            metrics = mapOf("lua" to "$luaCount", "functions" to "$funcs", "events" to "$events")
        )
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.REVERSE_ENGINEERING,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "$luaCount ملف Lua + نصوص المود",
            outputSummaryAr = "$funcs دالة، $events حدث، $uiWidgets عنصر UI، $scriptBlocks كتلة Script",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("functions" to "$funcs", "events" to "$events", "scripts" to "$scriptBlocks"),
            logs = listOf("نماذج الرموز المكتشفة: ${samples.take(6).joinToString(", ").ifBlank { "لا يوجد" }}"),
            errors = errors
        )
        return out to rec
    }
}

// ---- 4. Mod Dependency Resolver & Dependency Intelligence ----

data class DependencyGraphOutput(
    val requiredModIds: List<String>,
    val luaRequireCalls: Int,
    val unresolvedLocalRequires: List<String>,
    val missingGetTextKeys: List<String>,
    val unusedTranslationKeysCount: Int
)

object ModDependencyResolver {
    private val REQUIRE_CALL = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")

    fun execute(
        workspaceDir: File,
        relativePaths: List<String>,
        bus: EngineMessageBus
    ): Pair<DependencyGraphOutput, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        val errors = mutableListOf<EngineError>()
        val logs = mutableListOf<String>()
        val modIdsReq = mutableListOf<String>()

        // Read mod.info require=
        for (rel in relativePaths.filter { it.substringAfterLast('/').equals("mod.info", true) }) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val content = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
            content.lineSequence().forEach { line ->
                val t = line.trim()
                if (t.startsWith("require=", true)) {
                    t.substringAfter('=').split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                        if (it !in modIdsReq) modIdsReq.add(it)
                    }
                }
            }
        }

        val normLuaModules = relativePaths
            .filter { it.endsWith(".lua", true) }
            .map { p ->
                val norm = p.replace('\\', '/')
                val afterLua = when {
                    norm.contains("/lua/shared/") -> norm.substringAfter("/lua/shared/")
                    norm.contains("/lua/client/") -> norm.substringAfter("/lua/client/")
                    norm.contains("/lua/server/") -> norm.substringAfter("/lua/server/")
                    else -> norm
                }
                afterLua.removeSuffix(".lua").removeSuffix(".LUA")
            }.toSet()

        var requireCallsCount = 0
        val unresolvedRequires = mutableListOf<String>()
        val auditFiles = mutableListOf<Pair<String, File>>()

        for (rel in relativePaths) {
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind == FileKind.LUA || kind == FileKind.TRANSLATE) {
                auditFiles.add(rel to f)
            }
            if (kind == FileKind.LUA) {
                val txt = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
                REQUIRE_CALL.findAll(txt).forEach { m ->
                    requireCallsCount++
                    val target = m.groupValues[1].trim().replace('\\', '/')
                    // Built-in PZ modules commonly start with ISUI/, TimedActions/, BuildingObjects/, Vehicles/
                    val isVanillaModule = target.startsWith("ISUI/") ||
                        target.startsWith("TimedActions/") ||
                        target.startsWith("BuildingObjects/") ||
                        target.startsWith("Reloading/") ||
                        target.startsWith("NPCs/") ||
                        target.startsWith("Map/")
                    if (!isVanillaModule && target !in normLuaModules &&
                        normLuaModules.none { it.endsWith("/$target") }
                    ) {
                        unresolvedRequires.add("$rel -> $target")
                    }
                }
            }
        }

        val locAudit = FileAnalyzer.auditLocalization(auditFiles)
        val missingKeys = locAudit.missingReferences.map { it.key }.distinct()
        if (missingKeys.isNotEmpty()) {
            errors.add(
                EngineError(
                    EngineStageId.MOD_DEPENDENCY_RESOLVER,
                    code = "MISSING_GETTEXT",
                    messageAr = "عدد ${missingKeys.size} مفتاح getText في Lua غير موجود في Translate/EN"
                )
            )
        }
        logs.add("تبعيات mod.info: ${modIdsReq.joinToString(", ").ifBlank { "لا يوجد" }}")
        logs.add("استدعاءات require: $requireCallsCount، مفاتيح getText المفقودة: ${missingKeys.size}")

        val out = DependencyGraphOutput(
            requiredModIds = modIdsReq,
            luaRequireCalls = requireCallsCount,
            unresolvedLocalRequires = unresolvedRequires,
            missingGetTextKeys = missingKeys,
            unusedTranslationKeysCount = locAudit.unusedKeys.size
        )
        bus.publish(
            from = EngineStageId.MOD_DEPENDENCY_RESOLVER,
            topic = "DEPENDENCY_GRAPH",
            payloadSummary = "mod.info deps=${modIdsReq.size}, require=$requireCallsCount, missing getText=${missingKeys.size}",
            metrics = mapOf("missingGetText" to "${missingKeys.size}", "unusedKeys" to "${locAudit.unusedKeys.size}")
        )
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.MOD_DEPENDENCY_RESOLVER,
            status = if (missingKeys.isNotEmpty()) EngineExecStatus.WARNING else EngineExecStatus.SUCCESS,
            inputSummaryAr = "ملفات mod.info + ${auditFiles.size} ملفاً برمجياً ولغوياً",
            outputSummaryAr = "تبعيات المود: ${modIdsReq.size} · getText مفقود: ${missingKeys.size}",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("modDeps" to "${modIdsReq.size}", "require" to "$requireCallsCount", "missingKeys" to "${missingKeys.size}"),
            logs = logs,
            errors = errors
        )
        return out to rec
    }
}

// ---- 5. Binary Asset Analyzer & OCR/Asset Visual Inspector ----

data class BinaryAndAssetReport(
    val binaryFilesCount: Int,
    val imageFilesInspected: Int,
    val fontFilesInspected: Int,
    val arabicFontCoverage: Boolean,
    val imageAssetNotes: List<String>
)

object BinaryAndAssetAnalyzer {
    private val CHAR_ID_REGEX = Regex("""\bchar\s+id=(\d+)""")

    fun execute(
        workspaceDir: File,
        relativePaths: List<String>,
        bus: EngineMessageBus
    ): Pair<BinaryAndAssetReport, Pair<EngineExecutionRecord, EngineExecutionRecord>> {
        val t0 = System.currentTimeMillis()
        val binaryFiles = relativePaths.filter { FileAnalyzer.classifyFile(it) == FileKind.BINARY }
        val binLogs = mutableListOf<String>()
        var pngCount = 0
        var audioCount = 0
        var fontCount = 0

        for (rel in binaryFiles) {
            val low = rel.lowercase()
            when {
                low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".dds") -> pngCount++
                low.endsWith(".ogg") || low.endsWith(".wav") || low.endsWith(".mp3") -> audioCount++
                low.endsWith(".ttf") || low.endsWith(".otf") || low.endsWith(".fnt") -> fontCount++
            }
        }
        binLogs.add("أصول ثنائية محمية من التعديل النصي: صور=$pngCount، صوت=$audioCount، خطوط=$fontCount")
        bus.publish(
            from = EngineStageId.BINARY_ASSET_ANALYZER,
            topic = "BINARY_INVENTORY",
            payloadSummary = "ملفات ثنائية محمية=${binaryFiles.size} (صور=$pngCount, صوت=$audioCount, خطوط=$fontCount)"
        )
        val binRec = EngineExecutionRecord(
            engineId = EngineStageId.BINARY_ASSET_ANALYZER,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "${relativePaths.size} ملفاً إجمالاً",
            outputSummaryAr = "${binaryFiles.size} ملف ثنائي محمي كلياً من أي كتابة نصية",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("binaries" to "${binaryFiles.size}", "images" to "$pngCount", "fonts" to "$fontCount"),
            logs = binLogs
        )

        // Real image header & .fnt Unicode glyph audit (honest: no fake OCR)
        val t1 = System.currentTimeMillis()
        val assetNotes = mutableListOf<String>()
        var inspectedImages = 0
        var inspectedFonts = 0
        var arabicFontFound = false

        for (rel in relativePaths) {
            val low = rel.lowercase()
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue

            if (low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                runCatching { BitmapFactory.decodeFile(f.absolutePath, opts) }
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    inspectedImages++
                    if (assetNotes.size < 10) {
                        assetNotes.add("صورة: $rel (${opts.outWidth}x${opts.outHeight} px)")
                    }
                }
            } else if (low.endsWith(".fnt")) {
                inspectedFonts++
                val content = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrDefault("")
                val hasAr = CHAR_ID_REGEX.findAll(content).any { m ->
                    val cp = m.groupValues[1].toIntOrNull() ?: 0
                    cp in 0x0600..0x06FF
                }
                if (hasAr) arabicFontFound = true
                assetNotes.add("خط .fnt: $rel — دعم العربية (0600..06FF): ${if (hasAr) "متوفر" else "غير متوفر"}")
            }
        }

        val ocrSummary = if (inspectedImages == 0 && inspectedFonts == 0) {
            "لا توجد صور UI أو ملفات .fnt مضمنة في هذا المود."
        } else {
            "فحص فعلي لـ $inspectedImages صورة (أبعاد البكسل) و $inspectedFonts ملف خط (.fnt)."
        }
        bus.publish(
            from = EngineStageId.OCR_ASSET_INSPECTOR,
            topic = "ASSET_VISUAL_INSPECTION",
            payloadSummary = ocrSummary
        )
        val ocrRec = EngineExecutionRecord(
            engineId = EngineStageId.OCR_ASSET_INSPECTOR,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "${binaryFiles.size} أصل وسائط/خطوط",
            outputSummaryAr = ocrSummary,
            durationMs = System.currentTimeMillis() - t1,
            metrics = mapOf("images" to "$inspectedImages", "fonts" to "$inspectedFonts", "arabicFnt" to "$arabicFontFound"),
            logs = assetNotes.ifEmpty { listOf("توضيح صريح: التعرف الضوئي OCR على النصوص المرسومة داخل الصور غير مدمج لتفادي تخمين نصوص مغلوطة؛ يعتمد المحرك على الأبعاد الحقيقية وجداول الخطوط.") }
        )

        val out = BinaryAndAssetReport(
            binaryFilesCount = binaryFiles.size,
            imageFilesInspected = inspectedImages,
            fontFilesInspected = inspectedFonts,
            arabicFontCoverage = arabicFontFound,
            imageAssetNotes = assetNotes
        )
        return out to (binRec to ocrRec)
    }
}

// ---- 6. Non-Translatable Filter & Deep String Discovery ----

data class DeepStringDiscoveryOutput(
    val totalDiscoveredEntries: Int,
    val filteredNonTranslatableCount: Int,
    val unextractedLuaUiCandidates: Int,
    val sampleUnextractedCandidates: List<String>
)

object DeepStringDiscoveryEngine {
    private val TECHNICAL_ONLY = Regex("""^[A-Za-z0-9_./:\-\\]+$""")

    fun runNonTranslatableAndDeepScan(
        workspaceDir: File,
        relativePaths: List<String>,
        extractedSources: List<String>,
        bus: EngineMessageBus
    ): Pair<DeepStringDiscoveryOutput, Pair<EngineExecutionRecord, EngineExecutionRecord>> {
        val t0 = System.currentTimeMillis()
        var nonTranslatable = 0
        for (s in extractedSources) {
            if (!TranslatabilityRules.looksTranslatable(s) || (s.contains('_') && TECHNICAL_ONLY.matches(s.trim()))) {
                nonTranslatable++
            }
        }
        bus.publish(
            from = EngineStageId.NON_TRANSLATABLE_FILTER,
            topic = "NON_TRANSLATABLE_FILTERED",
            payloadSummary = "نصوص صالحة للترجمة: ${extractedSources.size - nonTranslatable} · مستبعدة تقنياً: $nonTranslatable"
        )
        val filterRec = EngineExecutionRecord(
            engineId = EngineStageId.NON_TRANSLATABLE_FILTER,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "${extractedSources.size} نصاً مستخرجاً",
            outputSummaryAr = "تصفية $nonTranslatable معرّفاً تقنياً والحفاظ على ${extractedSources.size - nonTranslatable}",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("kept" to "${extractedSources.size - nonTranslatable}", "filtered" to "$nonTranslatable"),
            logs = listOf("القواعد المطبقة: استبعاد المسارات، المعرفات، الألوان RGB، وأسماء الأحداث.")
        )

        val t1 = System.currentTimeMillis()
        var hardcodedLuaCandidates = 0
        val samples = mutableListOf<String>()
        for (rel in relativePaths) {
            if (!rel.endsWith(".lua", true)) continue
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
            val tokens = runCatching { LuaParser.tokenizeStrings(text) }.getOrDefault(emptyList())
            for (tok in tokens) {
                val (eligible, _) = LuaParser.isTokenEligible(text, tok, rel)
                if (eligible && tok.value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                    !tok.value.any { it in '\u0600'..'\u06FF' }
                ) {
                    hardcodedLuaCandidates++
                    if (samples.size < 10) samples.add("$rel: \"${tok.value.take(40)}\"")
                }
            }
        }
        bus.publish(
            from = EngineStageId.DEEP_STRING_DISCOVERY,
            topic = "DEEP_STRINGS_DISCOVERED",
            payloadSummary = "إجمالي المستخرج=${extractedSources.size}, نصوص مضمنة داخل Lua=$hardcodedLuaCandidates"
        )
        val deepRec = EngineExecutionRecord(
            engineId = EngineStageId.DEEP_STRING_DISCOVERY,
            status = if (hardcodedLuaCandidates > 0) EngineExecStatus.WARNING else EngineExecStatus.SUCCESS,
            inputSummaryAr = "${relativePaths.size} ملفاً",
            outputSummaryAr = "نصوص مستخرجة: ${extractedSources.size} · مرشحة في Lua: $hardcodedLuaCandidates",
            durationMs = System.currentTimeMillis() - t1,
            metrics = mapOf("extracted" to "${extractedSources.size}", "luaHardcoded" to "$hardcodedLuaCandidates"),
            logs = samples.ifEmpty { listOf("لم تُكتشف نصوص واجهة إنجليزية مضمنة إضافية في Lua.") }
        )

        return DeepStringDiscoveryOutput(
            totalDiscoveredEntries = extractedSources.size,
            filteredNonTranslatableCount = nonTranslatable,
            unextractedLuaUiCandidates = hardcodedLuaCandidates,
            sampleUnextractedCandidates = samples
        ) to (filterRec to deepRec)
    }
}
