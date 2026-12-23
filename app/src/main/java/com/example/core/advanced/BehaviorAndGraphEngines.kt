package com.example.core.advanced

import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.TranslationStatus
import com.example.data.local.ModFileEntity
import com.example.data.local.TranslationEntryEntity
import java.io.File
import java.util.Locale

// =====================================================================
// 1. MOD BEHAVIOR DISCOVERY ENGINE & 2. CODE DEPENDENCY GRAPH
// =====================================================================

enum class DependencyEdgeType(val labelAr: String) {
    LUA_REQUIRE("استدعاء require"),
    GETTEXT_KEY("مفتاح ترجمة getText"),
    DATA_REFERENCE("ربط JSON / بيانات"),
    SCRIPT_LINK("ارتباط Script / أداة"),
    SHARED_GLOBAL("جدول/متغير عام مشترك")
}

data class DependencyEdge(
    val fromFile: String,
    val toTarget: String,
    val edgeType: DependencyEdgeType,
    val detailAr: String
)

data class HighImpactFileAlert(
    val filePath: String,
    val dependentFilesCount: Int,
    val dependentFiles: List<String>,
    val warningAr: String
)

data class ModBehaviorAndDependencyReport(
    val entryPointFiles: List<String>,
    val coreFiles: List<String>,
    val eventHooksSummary: List<String>,
    val edges: List<DependencyEdge>,
    val highImpactAlerts: List<HighImpactFileAlert>,
    val behaviorExplanationAr: String,
    val summaryAr: String
)

object BehaviorAndDependencyEngine {
    private val REQUIRE_REGEX = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")
    private val EVENT_REGEX = Regex("""\bEvents\.([A-Za-z0-9_]+)\.Add\s*\(""")
    private val GLOBAL_TABLE_DEF = Regex("""^(?:local\s+)?([A-Z][A-Za-z0-9_]{2,})\s*=\s*\{""", RegexOption.MULTILINE)
    private val JSON_FILE_REF = Regex("""["']([^"'\n]+\.json)["']""", RegexOption.IGNORE_CASE)

    fun analyze(
        workspaceDir: File,
        files: List<ModFileEntity>
    ): ModBehaviorAndDependencyReport {
        val normPaths = files.map { it.relativePath.replace('\\', '/') }
        val entryPoints = mutableListOf<String>()
        val coreFiles = mutableListOf<String>()
        val eventHooks = mutableListOf<String>()
        val edges = mutableListOf<DependencyEdge>()

        val luaModuleToPath = LinkedHashMap<String, String>()
        val jsonFiles = normPaths.filter { it.endsWith(".json", true) }.toSet()
        val translateFiles = normPaths.filter { TranslateTxtParser.isTranslatePath(it) }
        val translateKeyToFiles = LinkedHashMap<String, MutableList<String>>()
        val globalTableOwners = LinkedHashMap<String, MutableList<String>>()

        for (rel in normPaths) {
            if (rel.endsWith(".lua", true)) {
                val stripped = rel.substringAfter("/lua/shared/", rel)
                    .substringAfter("/lua/client/", rel)
                    .substringAfter("/lua/server/", rel)
                    .removeSuffix(".lua")
                luaModuleToPath[stripped] = rel
            }
            if (rel.substringAfterLast('/').equals("mod.info", true)) {
                entryPoints.add(rel)
            }
        }

        // Index Translate keys -> owner files
        for (rel in translateFiles) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            val (keys, _) = TranslateTxtParser.parseKeysWithDuplicates(text)
            keys.forEach { k ->
                translateKeyToFiles.getOrPut(k) { mutableListOf() }.add(rel)
            }
        }

        // Scan Lua & script files
        for (rel in normPaths) {
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile || f.length() > 3L * 1024L * 1024L) continue
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind != FileKind.LUA && !rel.contains("media/scripts/", true)) continue

            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            if (kind == FileKind.LUA) {
                val evs = EVENT_REGEX.findAll(text).map { it.groupValues[1] }.toList()
                if (evs.isNotEmpty()) {
                    if (rel !in entryPoints) entryPoints.add(rel)
                    evs.distinct().take(4).forEach { ev -> eventHooks.add("$rel ⇢ Events.$ev") }
                }
                if (text.contains("ISPanel") || text.contains("ISCollapsableWindow") || text.contains("OnFillInventoryObjectContextMenu")) {
                    if (rel !in coreFiles) coreFiles.add(rel)
                }

                REQUIRE_REGEX.findAll(text).forEach { m ->
                    val mod = m.groupValues[1].replace('\\', '/')
                    val resolved = luaModuleToPath[mod] ?: luaModuleToPath.entries.firstOrNull { it.key.endsWith("/$mod") }?.value ?: mod
                    edges.add(DependencyEdge(rel, resolved, DependencyEdgeType.LUA_REQUIRE, "require(\"$mod\")"))
                }

                GLOBAL_TABLE_DEF.findAll(text).forEach { m ->
                    val tbl = m.groupValues[1]
                    globalTableOwners.getOrPut(tbl) { mutableListOf() }.add(rel)
                }

                JSON_FILE_REF.findAll(text).forEach { m ->
                    val refJson = m.groupValues[1].replace('\\', '/')
                    val matched = jsonFiles.firstOrNull { it.endsWith(refJson, true) } ?: refJson
                    edges.add(DependencyEdge(rel, matched, DependencyEdgeType.DATA_REFERENCE, "مرجع JSON: $refJson"))
                }

                LuaParser.scanGetTextCalls(text, rel).forEach { gt ->
                    val targets = translateKeyToFiles[gt.key].orEmpty()
                    if (targets.isEmpty()) {
                        edges.add(DependencyEdge(rel, "Translate/EN (مفقود: ${gt.key})", DependencyEdgeType.GETTEXT_KEY, "getText(\"${gt.key}\")"))
                    } else {
                        targets.forEach { targetPath ->
                            edges.add(DependencyEdge(rel, targetPath, DependencyEdgeType.GETTEXT_KEY, "getText(\"${gt.key}\")"))
                        }
                    }
                }
            } else {
                if (rel !in coreFiles) coreFiles.add(rel)
            }
        }

        // Shared globals across files
        globalTableOwners.filter { it.value.size > 1 }.forEach { (tbl, owners) ->
            val head = owners.first()
            owners.drop(1).forEach { other ->
                edges.add(DependencyEdge(other, head, DependencyEdgeType.SHARED_GLOBAL, "جدول مشترك: $tbl"))
            }
        }

        // Compute incoming reverse-dependencies (high impact targets)
        val reverseMap = linkedMapOf<String, MutableSet<String>>()
        for (edge in edges) {
            if (edge.toTarget != edge.fromFile) {
                reverseMap.getOrPut(edge.toTarget) { linkedSetOf() }.add(edge.fromFile)
            }
        }
        val alerts = reverseMap.entries
            .filter { it.value.size >= 2 || (it.key in coreFiles && it.value.isNotEmpty()) }
            .map { (target, deps) ->
                HighImpactFileAlert(
                    filePath = target,
                    dependentFilesCount = deps.size,
                    dependentFiles = deps.toList().sorted(),
                    warningAr = "تعديل '$target' يؤثر مباشرة على ${deps.size} ملفات مرتبطة به."
                )
            }
            .sortedByDescending { it.dependentFilesCount }

        val explanation = buildString {
            appendLine("نقاط الدخول المكتشفة (${entryPoints.size}): ${entryPoints.take(4).joinToString(", ").ifBlank { "لا يوجد" }}")
            appendLine("أحداث اللعبة المربوطة: ${eventHooks.take(5).joinToString(" · ").ifBlank { "لا توجد أحداث Lua مسجلة" }}")
            appendLine("ملفات الواجهة والمنطق الأساسية: ${coreFiles.take(4).joinToString(", ").ifBlank { "غير محدد" }}")
            append("إجمالي الروابط البرمجية واللغوية: ${edges.size} علاقة عبر ${normPaths.size} ملفاً.")
        }

        return ModBehaviorAndDependencyReport(
            entryPointFiles = entryPoints.distinct(),
            coreFiles = coreFiles.distinct(),
            eventHooksSummary = eventHooks.distinct(),
            edges = edges.distinctBy { "${it.fromFile}->${it.toTarget}:${it.edgeType}" },
            highImpactAlerts = alerts,
            behaviorExplanationAr = explanation,
            summaryAr = "نقاط دخول: ${entryPoints.size} · علاقات اعتماد: ${edges.size} · تنبيهات تأثير: ${alerts.size}"
        )
    }

    fun getImpactedFiles(report: ModBehaviorAndDependencyReport, targetFile: String): List<String> =
        report.edges.filter { it.toTarget == targetFile }.map { it.fromFile }.distinct().sorted()
}

// =====================================================================
// 3. DYNAMIC STRING DISCOVERY ENGINE
// =====================================================================

data class DynamicStringDiscoveryItem(
    val filePath: String,
    val lineNumber: Int,
    val rawExpression: String,
    val staticLiteralParts: List<String>,
    val protectedVariableParts: List<String>,
    val compositionPattern: String,
    val translatableSafeHintAr: String
)

object DynamicStringDiscoveryEngine {
    private val STRING_FORMAT_CALL = Regex("""string\.format\s*\(\s*(["'])([^"']+)\1\s*,\s*([^)]+)\)""")
    private val LUA_CONCAT_LINE = Regex("""([^\n;]*["'][^"'\n]+["']\s*\.\.[^\n;]+|[^\n;]*\.\.\s*["'][^"'\n]+["'][^\n;]*)""")
    private val TEMPLATE_INTERP = Regex("""\$\{([^}]+)\}""")

    fun scanWorkspace(workspaceDir: File, files: List<ModFileEntity>): List<DynamicStringDiscoveryItem> {
        val results = mutableListOf<DynamicStringDiscoveryItem>()
        for (fEntity in files) {
            val rel = fEntity.relativePath
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind != FileKind.LUA && kind != FileKind.JSON && kind != FileKind.XML) continue
            val file = File(workspaceDir, rel)
            if (!file.exists() || file.length() > 2L * 1024L * 1024L) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(file.readBytes()) }.getOrDefault("")
            if (text.isBlank()) continue

            if (kind == FileKind.LUA) {
                val lines = text.lines()
                lines.forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("--")) return@forEachIndexed
                    val sf = STRING_FORMAT_CALL.find(trimmed)
                    if (sf != null) {
                        val fmt = sf.groupValues[2]
                        val args = sf.groupValues[3].split(',').map { it.trim() }
                        if (TranslatabilityRules.looksTranslatable(fmt)) {
                            results.add(
                                DynamicStringDiscoveryItem(
                                    filePath = rel,
                                    lineNumber = idx + 1,
                                    rawExpression = sf.value.take(120),
                                    staticLiteralParts = listOf(fmt),
                                    protectedVariableParts = args,
                                    compositionPattern = "string.format(\"$fmt\", ${args.joinToString(", ")})",
                                    translatableSafeHintAr = "ترجم نص القالب الثابت فقط واحفظ محددات %s/%d والمتغيرات كما هي."
                                )
                            )
                        }
                    } else if (trimmed.contains("..") && LUA_CONCAT_LINE.containsMatchIn(trimmed)) {
                        val tokens = LuaParser.tokenizeStrings(trimmed)
                        val staticLiterals = tokens.map { it.value }.filter { TranslatabilityRules.looksTranslatable(it) }
                        if (staticLiterals.isNotEmpty()) {
                            val parts = trimmed.split("..").map { it.trim() }
                            val vars = parts.filter { p -> !p.startsWith("\"") && !p.startsWith("'") }
                            results.add(
                                DynamicStringDiscoveryItem(
                                    filePath = rel,
                                    lineNumber = idx + 1,
                                    rawExpression = trimmed.take(120),
                                    staticLiteralParts = staticLiterals,
                                    protectedVariableParts = vars,
                                    compositionPattern = parts.joinToString(" .. ") { p ->
                                        if (p.startsWith("\"") || p.startsWith("'")) "[TEXT]" else "[VAR:$p]"
                                    },
                                    translatableSafeHintAr = "نص مركّب عبر (..): تُترجم السلاسل الثابتة وتُحمى المتغيرات (${vars.joinToString(", ")}) دون تغيير ترتيب الدمج."
                                )
                            )
                        }
                    }
                }
            } else {
                // JSON / XML with ${var} interpolation
                TEMPLATE_INTERP.findAll(text).take(15).forEach { m ->
                    val ln = text.substring(0, m.range.first).count { it == '\n' } + 1
                    results.add(
                        DynamicStringDiscoveryItem(
                            filePath = rel,
                            lineNumber = ln,
                            rawExpression = m.value,
                            staticLiteralParts = emptyList(),
                            protectedVariableParts = listOf(m.value),
                            compositionPattern = m.value,
                            translatableSafeHintAr = "متغير قالب مضمّن (${m.value}) يجب الحفاظ عليه حرفياً."
                        )
                    )
                }
            }
        }
        return results
    }
}

// =====================================================================
// 4. MIXED LANGUAGE CODE ANALYZER
// =====================================================================

enum class EmbeddedLanguageType(val labelAr: String) {
    EMBEDDED_JSON("JSON مضمّن"),
    EMBEDDED_HTML("HTML / وسوم تلوين مضمنة"),
    EMBEDDED_JS("JavaScript مضمّن"),
    EMBEDDED_XML("XML مضمّن"),
    LUA_EMBEDDED_UI("Lua مع نصوص واجهة مضمنة")
}

data class MixedLanguageSegment(
    val filePath: String,
    val language: EmbeddedLanguageType,
    val startOffset: Int,
    val endOffset: Int,
    val preview: String,
    val noteAr: String
)

object MixedLanguageCodeAnalyzer {
    private val HTML_BLOCK_OR_TAG = Regex("""<(?:br|b|i|u|p|div|span|font|RGB:[^>]+|LINE|INDENT|SIZE:[^>]*)>""", RegexOption.IGNORE_CASE)
    private val JS_SCRIPT_BLOCK = Regex("""<script\b[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    private val EMBEDDED_JSON_LITERAL = Regex("""["'](\s*\{[^{}\n]*"[^"\n]+"\s*:\s*[^}\n]+\}\s*)["']""")
    private val EMBEDDED_XML_TAG = Regex("""<([A-Za-z_][A-Za-z0-9_:-]*)>[^<\n]{2,120}</\1>""")

    fun scanWorkspace(workspaceDir: File, files: List<ModFileEntity>): List<MixedLanguageSegment> {
        val segments = mutableListOf<MixedLanguageSegment>()
        for (fEntity in files) {
            val rel = fEntity.relativePath
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) continue
            val f = File(workspaceDir, rel)
            if (!f.exists() || f.length() > 2L * 1024L * 1024L) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            if (text.isBlank()) continue

            JS_SCRIPT_BLOCK.findAll(text).take(10).forEach { m ->
                segments.add(
                    MixedLanguageSegment(
                        filePath = rel,
                        language = EmbeddedLanguageType.EMBEDDED_JS,
                        startOffset = m.range.first,
                        endOffset = m.range.last + 1,
                        preview = m.value.take(70),
                        noteAr = "نطاق JavaScript محمي داخل الوسوم؛ يُمنع تعديله كترجمة عادية."
                    )
                )
            }
            EMBEDDED_JSON_LITERAL.findAll(text).take(10).forEach { m ->
                segments.add(
                    MixedLanguageSegment(
                        filePath = rel,
                        language = EmbeddedLanguageType.EMBEDDED_JSON,
                        startOffset = m.range.first,
                        endOffset = m.range.last + 1,
                        preview = m.groupValues[1].take(70),
                        noteAr = "سلسلة JSON مضمنة داخل $kind؛ تُعزل المفاتيح عن القيم."
                    )
                )
            }
            HTML_BLOCK_OR_TAG.findAll(text).take(12).forEach { m ->
                segments.add(
                    MixedLanguageSegment(
                        filePath = rel,
                        language = EmbeddedLanguageType.EMBEDDED_HTML,
                        startOffset = m.range.first,
                        endOffset = m.range.last + 1,
                        preview = m.value,
                        noteAr = "وسم تنسيق HTML/PZ مضمّن محمي من الترجمة."
                    )
                )
            }
            if (kind != FileKind.XML) {
                EMBEDDED_XML_TAG.findAll(text).take(8).forEach { m ->
                    segments.add(
                        MixedLanguageSegment(
                            filePath = rel,
                            language = EmbeddedLanguageType.EMBEDDED_XML,
                            startOffset = m.range.first,
                            endOffset = m.range.last + 1,
                            preview = m.value.take(70),
                            noteAr = "مقطع XML مضمّن في ملف غير XML؛ عُزلت الوسوم عن المحتوى."
                        )
                    )
                }
            }
        }
        return segments
    }
}

// =====================================================================
// 5. CROSS-FILE CONFLICT RESOLVER (NEVER AUTO-APPLIES RISKY FIX WITHOUT APPROVAL)
// =====================================================================

enum class CrossFileConflictKind(val labelAr: String) {
    DUPLICATE_TRANSLATE_KEY("مفتاح ترجمة مكرر عبر الملفات"),
    DIVERGENT_TRANSLATION("اختلاف ترجمة لنفس النص بين ملفات"),
    AR_ARB_COLLISION("تعارض مجلدي AR و ARB معاً"),
    GLOBAL_LUA_COLLISION("إعادة تعريف جدول Lua عام")
}

data class CrossFileConflictItem(
    val id: String,
    val kind: CrossFileConflictKind,
    val symbolOrKey: String,
    val involvedFiles: List<String>,
    val causeAr: String,
    val proposedSafeResolutionAr: String,
    val isHighRisk: Boolean,
    val canApplySafely: Boolean,
    val approvedTranslation: String = ""
)

object CrossFileConflictResolverEngine {
    private val GLOBAL_TABLE_DEF = Regex("""^([A-Z][A-Za-z0-9_]{2,})\s*=\s*\{""", RegexOption.MULTILINE)

    fun analyze(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>
    ): List<CrossFileConflictItem> {
        val conflicts = mutableListOf<CrossFileConflictItem>()
        val normPaths = files.map { it.relativePath.replace('\\', '/') }

        // 1. AR / ARB dual folder conflict
        val pzLang = PzLanguageDetector.analyze(normPaths, workspaceDir)
        for (root in pzLang.translateRoots) {
            if (root.existingArFilesCount > 0 && root.existingArbFilesCount > 0) {
                conflicts.add(
                    CrossFileConflictItem(
                        id = "AR_ARB:${root.translateBasePath}",
                        kind = CrossFileConflictKind.AR_ARB_COLLISION,
                        symbolOrKey = root.translateBasePath,
                        involvedFiles = listOf("${root.translateBasePath}/AR", "${root.translateBasePath}/ARB"),
                        causeAr = "وجود مجلدي AR و ARB في نفس المود قد يسبب قراءة لغة واحدة وتجاهل الأخرى.",
                        proposedSafeResolutionAr = "تحديد المعيار الوحيد في الإعدادات (AR للنسخ الحديثة أو ARB للقديمة) مع أرشفة الآخر بعد موافقتك.",
                        isHighRisk = true,
                        canApplySafely = false
                    )
                )
            }
        }

        // 2. Duplicate Translate keys across multiple files of the same language
        val keyOwners = linkedMapOf<String, MutableList<String>>()
        for (rel in normPaths.filter { TranslateTxtParser.isEnglishTranslatePath(it) }) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            val (keys, _) = TranslateTxtParser.parseKeysWithDuplicates(text)
            keys.forEach { k -> keyOwners.getOrPut(k) { mutableListOf() }.add(rel) }
        }
        keyOwners.filter { it.value.size > 1 }.entries.take(20).forEach { (key, owners) ->
            conflicts.add(
                CrossFileConflictItem(
                    id = "DUP_KEY:$key",
                    kind = CrossFileConflictKind.DUPLICATE_TRANSLATE_KEY,
                    symbolOrKey = key,
                    involvedFiles = owners.distinct(),
                    causeAr = "المفتاح '$key' مُعرّف في ${owners.distinct().size} ملفات إنجليزية مختلفة.",
                    proposedSafeResolutionAr = "مراجعة الملف الأحدث يدوياً دون حذف المفتاح من الآخر إلا بموافقتك الصريحة.",
                    isHighRisk = true,
                    canApplySafely = false
                )
            )
        }

        // 3. Global Lua table collision across Lua files
        val luaGlobalOwners = linkedMapOf<String, MutableList<String>>()
        for (rel in normPaths.filter { it.endsWith(".lua", true) && !TranslateTxtParser.isTranslatePath(it) }) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            GLOBAL_TABLE_DEF.findAll(text).forEach { m ->
                luaGlobalOwners.getOrPut(m.groupValues[1]) { mutableListOf() }.add(rel)
            }
        }
        luaGlobalOwners.filter { it.value.distinct().size > 1 }.entries.take(10).forEach { (tbl, owners) ->
            conflicts.add(
                CrossFileConflictItem(
                    id = "LUA_TBL:$tbl",
                    kind = CrossFileConflictKind.GLOBAL_LUA_COLLISION,
                    symbolOrKey = tbl,
                    involvedFiles = owners.distinct(),
                    causeAr = "إعادة تعيين الجدول العام '$tbl' في أكثر من ملف Lua؛ لم تُلمس الأكواد.",
                    proposedSafeResolutionAr = "تحقق في المود من أولوية require؛ لا يجوز تعديل أسماء الجداول العامة تلقائياً.",
                    isHighRisk = true,
                    canApplySafely = false
                )
            )
        }

        // 4. Divergent Arabic translations for the same source across different files (safe to harmonize with approval)
        entries.filter { it.translatedText.isNotBlank() && it.status != TranslationStatus.SKIPPED.name }
            .groupBy { it.sourceText.trim() }
            .filter { it.value.map { e -> e.translatedText.trim() }.distinct().size > 1 }
            .entries.take(25).forEach { (src, group) ->
                val variants = group.groupingBy { it.translatedText.trim() }.eachCount()
                val approved = group.firstOrNull { it.status == TranslationStatus.APPROVED.name }?.translatedText?.trim()
                    ?: variants.maxByOrNull { it.value }?.key.orEmpty()
                conflicts.add(
                    CrossFileConflictItem(
                        id = "DIV:${src.hashCode()}",
                        kind = CrossFileConflictKind.DIVERGENT_TRANSLATION,
                        symbolOrKey = src,
                        involvedFiles = group.map { it.filePath }.distinct(),
                        causeAr = "ترجمتان أو أكثر لنفس النص: ${variants.keys.take(3).joinToString(" | ")}",
                        proposedSafeResolutionAr = "توحيد الترجمة على \"$approved\" عند تطابق السياق بعد تأكيدك.",
                        isHighRisk = false,
                        canApplySafely = approved.isNotBlank(),
                        approvedTranslation = approved
                    )
                )
            }

        return conflicts
    }
}
