package com.example.core.advanced

import android.graphics.Paint
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslateTxtParser
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.ArabicStyleMode
import java.io.File
import java.util.Locale

// =====================================================================
// 1. MOD LOAD ORDER INTELLIGENCE
// =====================================================================

data class LoadOrderConflictItem(
    val path: String,
    val reasonAr: String,
    val severity: String
)

data class ModLoadOrderReport(
    val detectedMods: List<String>,
    val loadSequence: List<String>,
    val shadowedFiles: List<LoadOrderConflictItem>,
    val translationConflicts: List<LoadOrderConflictItem>,
    val unusedByGameFiles: List<String>,
    val overrideReasonsAr: List<String>,
    val summaryAr: String
)

object ModLoadOrderEngine {
    fun analyze(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>
    ): ModLoadOrderReport {
        val normPaths = files.map { it.relativePath.replace('\\', '/') }
        val modInfos = mutableListOf<Pair<String, com.example.core.parsers.ModInfoMetadata>>()
        for (rel in normPaths.filter { it.substringAfterLast('/').equals("mod.info", true) }) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val root = rel.substringBeforeLast('/', "")
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            val meta = ModInfoExtractor.parseModInfoText(text)
            modInfos.add(root to meta)
        }

        val pzLang = PzLanguageDetector.analyze(normPaths, workspaceDir)
        val detectedMods = modInfos.map { (root, m) ->
            val idLabel = m.modId.ifBlank { root.ifBlank { "root" } }
            val reqs = if (m.requiredMods.isNotEmpty()) " -> requires: ${m.requiredMods.joinToString(", ")}" else ""
            "$idLabel ($root)$reqs"
        }.ifEmpty { listOf("جذر مود مفرد (بدون mod.info)") }

        // Topological sort of sub-mods + required dependencies
        val sequence = buildList {
            modInfos.flatMap { it.second.requiredMods }.distinct().forEach { dep -> add("خارجي: $dep") }
            modInfos.sortedBy { it.first.length }.forEach { (root, meta) ->
                add("${meta.modId.ifBlank { meta.modName.ifBlank { "Mod" } }} [${root.ifBlank { "/" }}]")
            }
        }.ifEmpty { listOf("1. ملفات اللعبة الأساسية (Vanilla)", "2. المود الحالي") }

        val shadowed = mutableListOf<LoadOrderConflictItem>()
        val transConflicts = mutableListOf<LoadOrderConflictItem>()
        val overrideReasons = mutableListOf<String>()

        // Detect Build 41 vs Build 42 dual layout shadowing
        val b42Paths = normPaths.filter { it.contains("42/media/", ignoreCase = true) }
        val b41Paths = normPaths.filter { !it.contains("42/media/", ignoreCase = true) && it.contains("media/", ignoreCase = true) }
        if (b42Paths.isNotEmpty() && b41Paths.isNotEmpty()) {
            val b41Set = b41Paths.map { it.substringAfter("media/").lowercase(Locale.ROOT) }.toSet()
            for (p in b42Paths) {
                val tail = p.substringAfter("media/").lowercase(Locale.ROOT)
                if (tail in b41Set) {
                    shadowed.add(
                        LoadOrderConflictItem(
                            path = p,
                            reasonAr = "وجود نسختين في Build 41 و Build 42 قد يجعل اللعبة تحمل أحد المسارين وتتجاهل الآخر.",
                            severity = "WARNING"
                        )
                    )
                }
            }
        }

        // Detect AR vs ARB vs EN override causes
        for (root in pzLang.translateRoots) {
            if (root.existingArFilesCount > 0 && root.existingArbFilesCount > 0) {
                transConflicts.add(
                    LoadOrderConflictItem(
                        path = root.translateBasePath,
                        reasonAr = "وجود مجلدي AR و ARB معاً يشتت تحميل اللغة العربية حسب إصدار Zomboid.",
                        severity = "ERROR"
                    )
                )
                overrideReasons.add("وجود AR و ARB معاً في ${root.translateBasePath}.")
            }
            if (!root.hasArLanguageTxt && !root.hasArbLanguageTxt) {
                overrideReasons.add("غياب language.txt داخل ${root.translateBasePath}/${pzLang.resolvedArabicCode} قد يمنع ظهور اللغة العربية.")
            }
        }

        // Detect EN-suffixed table inside Arabic folder or conflicting keys across Translate files
        val translateKeyOwners = linkedMapOf<String, MutableList<String>>()
        for (rel in normPaths.filter { TranslateTxtParser.isTranslatePath(it) }) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            if (TranslateTxtParser.isArabicTranslatePath(rel) && Regex("""\b[A-Za-z_][A-Za-z0-9_]*_EN\s*=\s*\{""").containsMatchIn(text)) {
                transConflicts.add(
                    LoadOrderConflictItem(
                        path = rel,
                        reasonAr = "ملف داخل مجلد عربي يعلن جدول _EN؛ سيعيد استبدال النصوص الإنجليزية فوق العربية!",
                        severity = "ERROR"
                    )
                )
                overrideReasons.add("$rel يحتوي جدول *_EN داخل مجلد اللغة العربية، ما يعيد الكتابة فوق العربية.")
            }
            val (keys, dups) = TranslateTxtParser.parseKeysWithDuplicates(text)
            if (dups.isNotEmpty()) {
                transConflicts.add(
                    LoadOrderConflictItem(
                        path = rel,
                        reasonAr = "مفاتيح مكررة داخل نفس الملف (${dups.take(4).joinToString()})؛ القيمة الأخيرة فقط تبقى نشطة.",
                        severity = "WARNING"
                    )
                )
            }
            keys.forEach { k ->
                translateKeyOwners.getOrPut(k) { mutableListOf() }.add(rel)
            }
        }

        // Check cross-file same-language key overrides
        translateKeyOwners.filter { it.value.size > 1 }.entries.take(15).forEach { (key, owners) ->
            val enOwners = owners.filter { TranslateTxtParser.isEnglishTranslatePath(it) }
            val arOwners = owners.filter { TranslateTxtParser.isArabicTranslatePath(it) }
            if (enOwners.size > 1 || arOwners.size > 1) {
                shadowed.add(
                    LoadOrderConflictItem(
                        path = owners.joinToString(" ⇢ "),
                        reasonAr = "المفتاح '$key' معرّف في أكثر من ملف لغة؛ الترتيب الأبجدي يحدد من يستبدل الآخر.",
                        severity = "WARNING"
                    )
                )
            }
        }

        // Dead / unused files outside standard PZ / Mod loading roots
        val unused = normPaths.filter { p ->
            val low = p.lowercase(Locale.ROOT)
            val isMeta = low.endsWith("mod.info") || low.endsWith(".png") || low.endsWith(".jpg") ||
                low.startsWith("media/") || low.contains("/media/") || low.endsWith("license") ||
                low.endsWith(".md") || low.endsWith(".txt") && low.contains("readme")
            val isBackups = low.startsWith("backups/") || low.contains(".bak")
            !isMeta || isBackups
        }

        // Entries untranslated in Translate folders
        val missingAr = entries.count { it.kind == FileKind.TRANSLATE.name && it.translatedText.isBlank() }
        if (missingAr > 0) {
            overrideReasons.add("يوجد $missingAr نصاً في ملفات اللغة لم يُترجم بعد فسترجع اللعبة إلى الإنجليزية افتراضياً (Fallback).")
        }

        val summary = buildString {
            append("المودات/الوحدات: ${detectedMods.size}")
            append(" · تداخل ملفات: ${shadowed.size}")
            append(" · تعارضات ترجمة: ${transConflicts.size}")
            append(" · غير مستخدمة: ${unused.size}")
        }
        return ModLoadOrderReport(
            detectedMods = detectedMods,
            loadSequence = sequence,
            shadowedFiles = shadowed,
            translationConflicts = transConflicts,
            unusedByGameFiles = unused,
            overrideReasonsAr = overrideReasons.ifEmpty { listOf("ترتيب التحميل ومسارات الترجمة سليمة ولا توجد أسباب تحجب العربية.") },
            summaryAr = summary
        )
    }
}

// =====================================================================
// 2. MOD UPDATE INTELLIGENCE + SEMANTIC CHANGE + VERSION COMPATIBILITY
// =====================================================================

enum class UpdateChangeKind(val labelAr: String) {
    NEW_STRING("نص جديد"),
    SEMANTIC_FLIP("تغير جوهري بالمعنى (يجب إعادة ترجمته)"),
    MINOR_TEXT_CHANGE("تعديل لفظي طفيف"),
    DELETED_STRING("نص محذوف"),
    UNCHANGED("ثابت (احتفاظ بالترجمة)")
}

data class ModUpdateDiffItem(
    val memoryKey: String,
    val filePath: String,
    val keyName: String?,
    val changeKind: UpdateChangeKind,
    val oldSourceText: String,
    val newSourceText: String,
    val preservedTranslation: String,
    val reasonAr: String
)

data class SemanticComparisonResult(
    val meaningFlipped: Boolean,
    val polarityChanged: Boolean,
    val imperativeOrWarningShift: Boolean,
    val reasonAr: String
)

data class VersionCompatibilityReport(
    val oldModVersion: String,
    val newModVersion: String,
    val oldGameLayout: String,
    val newGameLayout: String,
    val layoutChanged: Boolean,
    val changedKeysCount: Int,
    val incompatibleFiles: List<String>,
    val preExportWarningsAr: List<String>,
    val compatible: Boolean
)

data class ModUpdateIntelligenceReport(
    val oldModName: String,
    val newModName: String,
    val newCount: Int,
    val changedMinorCount: Int,
    val semanticFlipCount: Int,
    val deletedCount: Int,
    val unchangedPreservedCount: Int,
    val preservedTranslationsMap: Map<String, String>,
    val retranslateKeys: Set<String>,
    val items: List<ModUpdateDiffItem>,
    val compatibilityReport: VersionCompatibilityReport,
    val summaryAr: String
)

object SemanticChangeDetector {
    private val NEGATION_WORDS = Regex("""\b(no|not|never|none|cannot|can't|don't|doesn't|didn't|won't|wouldn't|shouldn't|mustn't|unable|impossible|disable|disabled|forbidden|locked|off)\b|لا\s+|ليس|غير\s+|ممنوع|لا يمكن|معطّل|مغلق""", RegexOption.IGNORE_CASE)
    private val POSITIVE_WORDS = Regex("""\b(can|able|possible|enable|enabled|allowed|unlocked|open|on|allow|ready)\b|يمكن|مسموح|مفعّل|مفتوح|متاح""", RegexOption.IGNORE_CASE)
    private val WARNING_WORDS = Regex("""\b(warning|danger|caution|error|fatal|critical|do not|stop|beware)\b|تحذير|خطر|تنبيه|إيقاف""", RegexOption.IGNORE_CASE)

    fun compare(oldText: String, newText: String): SemanticComparisonResult {
        val oldClean = oldText.trim()
        val newClean = newText.trim()
        if (oldClean == newClean) {
            return SemanticComparisonResult(false, false, false, "متطابق لفظياً ودلالياً.")
        }
        val oldNeg = NEGATION_WORDS.containsMatchIn(oldClean)
        val newNeg = NEGATION_WORDS.containsMatchIn(newClean)
        val oldPos = POSITIVE_WORDS.containsMatchIn(oldClean)
        val newPos = POSITIVE_WORDS.containsMatchIn(newClean)
        val polarityChanged = (oldNeg != newNeg) || (oldNeg && newPos && !newNeg) || (newNeg && oldPos && !oldNeg)

        val oldWarn = WARNING_WORDS.containsMatchIn(oldClean)
        val newWarn = WARNING_WORDS.containsMatchIn(newClean)
        val warnShift = oldWarn != newWarn

        val oldPh = PlaceholderProtector.extractTokens(oldClean)
        val newPh = PlaceholderProtector.extractTokens(newClean)
        val phChanged = oldPh != newPh

        val flipped = polarityChanged || warnShift || phChanged
        val reason = buildList {
            if (polarityChanged) add("انقلاب النفي والإثبات")
            if (warnShift) add("تبدّل نبرة التحذير/الأمر")
            if (phChanged) add("تغير المتغيرات %s / العلامات")
        }.joinToString(" و ").ifBlank { "تعديل صياغة النص" }

        return SemanticComparisonResult(flipped, polarityChanged, warnShift, reason)
    }
}

object ModUpdateAndDiffEngine {
    fun compareProjects(
        oldProject: ModProjectEntity,
        oldFiles: List<ModFileEntity>,
        oldEntries: List<TranslationEntryEntity>,
        newProject: ModProjectEntity,
        newFiles: List<ModFileEntity>,
        newEntries: List<TranslationEntryEntity>
    ): ModUpdateIntelligenceReport {
        val oldByMemKey = oldEntries.associateBy { it.memoryKey }
        val oldByKeyName = oldEntries.mapNotNull { e -> e.keyName?.takeIf(String::isNotBlank)?.let { it to e } }.toMap()
        val newByMemKey = newEntries.associateBy { it.memoryKey }

        val items = mutableListOf<ModUpdateDiffItem>()
        val preservedMap = linkedMapOf<String, String>()
        val retranslateKeys = linkedSetOf<String>()
        var newCnt = 0
        var minorCnt = 0
        var semanticCnt = 0
        var unchangedCnt = 0

        for (ne in newEntries) {
            val prev = oldByMemKey[ne.memoryKey] ?: ne.keyName?.let { oldByKeyName[it] }
            if (prev == null) {
                newCnt++
                retranslateKeys.add(ne.memoryKey)
                items.add(
                    ModUpdateDiffItem(
                        memoryKey = ne.memoryKey,
                        filePath = ne.filePath,
                        keyName = ne.keyName,
                        changeKind = UpdateChangeKind.NEW_STRING,
                        oldSourceText = "",
                        newSourceText = ne.sourceText,
                        preservedTranslation = "",
                        reasonAr = "أضيف حديثاً في الإصدار الجديد ويحتاج ترجمة."
                    )
                )
            } else if (prev.sourceText.trim() == ne.sourceText.trim()) {
                unchangedCnt++
                if (prev.translatedText.isNotBlank()) {
                    preservedMap[ne.memoryKey] = prev.translatedText
                } else {
                    retranslateKeys.add(ne.memoryKey)
                }
                items.add(
                    ModUpdateDiffItem(
                        memoryKey = ne.memoryKey,
                        filePath = ne.filePath,
                        keyName = ne.keyName,
                        changeKind = UpdateChangeKind.UNCHANGED,
                        oldSourceText = prev.sourceText,
                        newSourceText = ne.sourceText,
                        preservedTranslation = prev.translatedText,
                        reasonAr = if (prev.translatedText.isNotBlank()) "لم يتغير؛ حُفظت الترجمة السابقة." else "لم يتغير ولم يكن مترجماً."
                    )
                )
            } else {
                val sem = SemanticChangeDetector.compare(prev.sourceText, ne.sourceText)
                if (sem.meaningFlipped) {
                    semanticCnt++
                    retranslateKeys.add(ne.memoryKey)
                    items.add(
                        ModUpdateDiffItem(
                            memoryKey = ne.memoryKey,
                            filePath = ne.filePath,
                            keyName = ne.keyName,
                            changeKind = UpdateChangeKind.SEMANTIC_FLIP,
                            oldSourceText = prev.sourceText,
                            newSourceText = ne.sourceText,
                            preservedTranslation = "",
                            reasonAr = "تغيّر دلالي: ${sem.reasonAr} — رُفضت الترجمة القديمة تلقائياً."
                        )
                    )
                } else {
                    minorCnt++
                    retranslateKeys.add(ne.memoryKey)
                    items.add(
                        ModUpdateDiffItem(
                            memoryKey = ne.memoryKey,
                            filePath = ne.filePath,
                            keyName = ne.keyName,
                            changeKind = UpdateChangeKind.MINOR_TEXT_CHANGE,
                            oldSourceText = prev.sourceText,
                            newSourceText = ne.sourceText,
                            preservedTranslation = prev.translatedText,
                            reasonAr = "تعديل جزئي؛ يُنصح بإعادة ترجمة هذا السطر فقط."
                        )
                    )
                }
            }
        }

        var delCnt = 0
        for (oe in oldEntries) {
            if (oe.memoryKey !in newByMemKey && (oe.keyName == null || newEntries.none { it.keyName == oe.keyName })) {
                delCnt++
                items.add(
                    ModUpdateDiffItem(
                        memoryKey = oe.memoryKey,
                        filePath = oe.filePath,
                        keyName = oe.keyName,
                        changeKind = UpdateChangeKind.DELETED_STRING,
                        oldSourceText = oe.sourceText,
                        newSourceText = "",
                        preservedTranslation = oe.translatedText,
                        reasonAr = "حُذف من الإصدار الجديد."
                    )
                )
            }
        }

        // Game Version Compatibility check between versions
        val oldLayout = if (oldFiles.any { it.relativePath.contains("42/media", true) }) "PZ Build 42" else "PZ Build 41 / قياسي"
        val newLayout = if (newFiles.any { it.relativePath.contains("42/media", true) }) "PZ Build 42" else "PZ Build 41 / قياسي"
        val incompatible = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (oldLayout != newLayout) {
            warnings.add("تبدل هيكل اللعبة من $oldLayout إلى $newLayout؛ راجع مجلد 42/media قبل التصدير.")
        }
        val oldPathSet = oldFiles.map { it.relativePath }.toSet()
        newFiles.filter { it.kind == FileKind.TRANSLATE.name && it.relativePath !in oldPathSet }.forEach {
            incompatible.add("ملف لغة جديد في التحديث: ${it.relativePath}")
        }
        if (semanticCnt > 0) {
            warnings.add("تم رصد $semanticCnt نصاً انقلب معناه؛ يجب إعادة ترجمته قبل الاعتماد.")
        }

        val compat = VersionCompatibilityReport(
            oldModVersion = oldProject.modVersion.ifBlank { "1.0" },
            newModVersion = newProject.modVersion.ifBlank { "2.0" },
            oldGameLayout = oldLayout,
            newGameLayout = newLayout,
            layoutChanged = oldLayout != newLayout,
            changedKeysCount = newCnt + minorCnt + semanticCnt + delCnt,
            incompatibleFiles = incompatible,
            preExportWarningsAr = warnings,
            compatible = warnings.isEmpty() && semanticCnt == 0
        )

        val summary = "جديد: $newCnt · تغير دلالي: $semanticCnt · تغير طفيف: $minorCnt · محذوف: $delCnt · محفوظ من القديم: ${preservedMap.size}"
        return ModUpdateIntelligenceReport(
            oldModName = oldProject.archiveName,
            newModName = newProject.archiveName,
            newCount = newCnt,
            changedMinorCount = minorCnt,
            semanticFlipCount = semanticCnt,
            deletedCount = delCnt,
            unchangedPreservedCount = preservedMap.size,
            preservedTranslationsMap = preservedMap,
            retranslateKeys = retranslateKeys,
            items = items,
            compatibilityReport = compat,
            summaryAr = summary
        )
    }
}

// =====================================================================
// 3. SOURCE CONTEXT RECONSTRUCTION + GAME UI ANALYZER + CONSTRAINTS + DUPLICATES + TONE
// =====================================================================

enum class UiElementRole(val labelAr: String, val maxRecommendedChars: Int) {
    BUTTON("زر إجراء", 24),
    MENU("عنصر قائمة", 34),
    DIALOGUE("حوار شخصية", 140),
    POPUP("نافذة منبثقة / تأكيد", 110),
    TITLE("عنوان نافذة", 42),
    ITEM_NAME("اسم عنصر / أداة", 45),
    DESCRIPTION("وصف / تلميح", 180),
    WARNING("رسالة تحذير / خطأ", 120),
    GENERAL("نص عام", 90)
}

data class ReconstructedSourceContext(
    val entryId: Long,
    val filePath: String,
    val enclosingSectionOrFunction: String,
    val surroundingLines: List<String>,
    val uiRole: UiElementRole,
    val semanticHintForEngine: String,
    val maxWidthRiskRatio: Double,
    val conciseSuggestionAr: String
)

data class DuplicateCluster(
    val normalizedSource: String,
    val occurrenceCount: Int,
    val filePaths: List<String>,
    val uiRoles: List<UiElementRole>,
    val hasConflictingContexts: Boolean,
    val canSafelyReuseSingleTranslation: Boolean,
    val reusableTranslation: String,
    val explanationAr: String
)

data class ToneAnalysisReport(
    val dominantToneAr: String,
    val styleMode: ArabicStyleMode,
    val inconsistentEntries: List<Pair<Long, String>>,
    val suggestionsAr: List<String>,
    val summaryAr: String
)

object ContextAndConstraintEngine {
    private val FUNC_REGEX = Regex("""\bfunction\s+([A-Za-z_][A-Za-z0-9_.:]*)""")
    private val SECTION_REGEX = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*\{""")
    private val COLLOQUIAL_MARKERS = Regex("""(?:^|[\s،.!؟:"'()])(عشان|كدا|ده|دي|عايز|إزيك|بتاع|مفيش|الواد|شوية|حاجة)(?=$|[\s،.!؟:"'()])""")

    fun classifyUiRole(entry: TranslationEntryEntity, rawSection: String = ""): UiElementRole {
        val k = entry.keyName.orEmpty().lowercase(Locale.ROOT)
        val p = entry.filePath.lowercase(Locale.ROOT)
        val s = entry.sourceText.trim()
        val sl = s.lowercase(Locale.ROOT)
        val sec = rawSection.lowercase(Locale.ROOT)
        return when {
            k.contains("warn") || k.contains("error") || k.contains("alert") ||
                Regex("""^(warning|caution|error|cannot|failed)\b""").containsMatchIn(sl) -> UiElementRole.WARNING
            k.contains("popup") || k.contains("modal") || k.contains("confirm") || k.contains("dialog") ||
                sec.contains("modal") || (sl.endsWith("?") && s.length > 18) -> UiElementRole.POPUP
            k.contains("title") || k.contains("header") || sec.contains("title") -> UiElementRole.TITLE
            k.contains("tooltip") || k.contains("desc") || p.contains("tooltip") || s.length > 70 -> UiElementRole.DESCRIPTION
            k.startsWith("displayname_") || k.startsWith("itemname_") || p.contains("item") -> UiElementRole.ITEM_NAME
            k.contains("say") || k.contains("radio") || sec.contains("say") || s.startsWith("\"") -> UiElementRole.DIALOGUE
            k.contains("btn") || k.contains("button") || sec.contains("addbutton") ||
                (s.split(' ').size <= 2 && s.length <= 18) -> UiElementRole.BUTTON
            k.startsWith("contextmenu_") || k.startsWith("ui_") || sec.contains("contextmenu") -> UiElementRole.MENU
            else -> UiElementRole.GENERAL
        }
    }

    fun reconstructContextForProject(
        workspaceDir: File,
        entries: List<TranslationEntryEntity>,
        paint: Paint? = runCatching { Paint().apply { textSize = 15f } }.getOrNull()
    ): Map<Long, ReconstructedSourceContext> {
        val fileTextCache = HashMap<String, String>()
        val result = LinkedHashMap<Long, ReconstructedSourceContext>(entries.size)

        for (e in entries) {
            val text = fileTextCache.getOrPut(e.filePath) {
                val f = File(workspaceDir, e.filePath)
                if (f.exists() && f.length() <= 2L * 1024L * 1024L) {
                    runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
                } else ""
            }
            var enclosing = e.keyName ?: "Global"
            val surrounding = mutableListOf<String>()
            if (text.isNotEmpty() && e.startOffset in 0..text.length) {
                val before = text.substring(0, e.startOffset)
                val lineIdx = before.count { it == '\n' }
                val lines = text.lines()
                val startL = maxOf(0, lineIdx - 2)
                val endL = minOf(lines.lastIndex, lineIdx + 2)
                for (ln in startL..endL) {
                    surrounding.add("${ln + 1}: ${lines[ln].trim().take(90)}")
                }
                val lastFn = FUNC_REGEX.findAll(before).lastOrNull()?.groupValues?.getOrNull(1)
                val lastSec = before.lineSequence().mapNotNull { SECTION_REGEX.find(it)?.groupValues?.getOrNull(1) }.lastOrNull()
                enclosing = lastFn ?: lastSec ?: enclosing
            }

            val role = classifyUiRole(e, enclosing)
            val srcW = paint?.measureText(e.sourceText)?.coerceAtLeast(1f) ?: e.sourceText.length.coerceAtLeast(1).toFloat()
            val dstW = if (e.translatedText.isNotBlank()) {
                paint?.measureText(e.translatedText) ?: e.translatedText.length.toFloat()
            } else 0f
            val ratio = if (dstW > 0f) (dstW / srcW).toDouble() else 0.0

            val concise = if (e.translatedText.isNotBlank() && e.translatedText.length > role.maxRecommendedChars && role in setOf(UiElementRole.BUTTON, UiElementRole.MENU, UiElementRole.TITLE)) {
                suggestConciseTranslation(e.translatedText, role.maxRecommendedChars)
            } else ""

            val hint = buildString {
                append("[").append(role.labelAr).append("]")
                if (enclosing.isNotBlank() && enclosing != "Global") append(" في ").append(enclosing)
                if (e.sourceText.equals("Open", true)) {
                    append(if (role == UiElementRole.BUTTON || enclosing.contains("door", true)) " (فعل فتح باب/أمر)" else " (فتح/متاح)")
                }
            }

            result[e.id] = ReconstructedSourceContext(
                entryId = e.id,
                filePath = e.filePath,
                enclosingSectionOrFunction = enclosing,
                surroundingLines = surrounding,
                uiRole = role,
                semanticHintForEngine = hint,
                maxWidthRiskRatio = ratio,
                conciseSuggestionAr = concise
            )
        }
        return result
    }

    fun suggestConciseTranslation(arabic: String, maxChars: Int): String {
        val compact = arabic
            .replace("القيام بـ ", "")
            .replace("قم بـ ", "")
            .replace("من أجل ", "لـ")
            .replace("الخاصة بك", "")
            .replace("  ", " ")
            .trim()
        return if (compact.length <= maxChars) compact else compact
    }

    fun detectDuplicateClusters(
        entries: List<TranslationEntryEntity>,
        contexts: Map<Long, ReconstructedSourceContext>
    ): List<DuplicateCluster> {
        return entries
            .groupBy { it.sourceText.trim().lowercase(Locale.ROOT) }
            .filter { it.key.isNotBlank() && it.value.size > 1 }
            .map { (norm, list) ->
                val files = list.map { it.filePath }.distinct()
                val roles = list.map { contexts[it.id]?.uiRole ?: classifyUiRole(it) }.distinct()
                val conflictCtx = roles.size > 1 && (UiElementRole.BUTTON in roles && UiElementRole.DESCRIPTION in roles || UiElementRole.ITEM_NAME in roles && UiElementRole.BUTTON in roles)
                val preferred = list.firstOrNull { it.translatedText.isNotBlank() }?.translatedText.orEmpty()
                val reason = if (conflictCtx) {
                    "تظهر في سياقات مختلفة (${roles.joinToString { it.labelAr }})؛ يُمنع التوحيد الأعمى لتفادي فساد المعنى."
                } else {
                    "متطابقة السياق في ${files.size} ملفات (${roles.joinToString { it.labelAr }})؛ يمكن إعادة استخدام الترجمة بأمان."
                }
                DuplicateCluster(
                    normalizedSource = list.first().sourceText.trim(),
                    occurrenceCount = list.size,
                    filePaths = files,
                    uiRoles = roles,
                    hasConflictingContexts = conflictCtx,
                    canSafelyReuseSingleTranslation = !conflictCtx && preferred.isNotBlank(),
                    reusableTranslation = preferred,
                    explanationAr = reason
                )
            }
            .sortedByDescending { it.occurrenceCount }
    }

    fun analyzeToneConsistency(
        entries: List<TranslationEntryEntity>,
        contexts: Map<Long, ReconstructedSourceContext>,
        styleMode: ArabicStyleMode
    ): ToneAnalysisReport {
        val translated = entries.filter { it.translatedText.isNotBlank() }
        val inconsistent = mutableListOf<Pair<Long, String>>()
        val suggestions = mutableListOf<String>()

        for (e in translated) {
            if (styleMode != ArabicStyleMode.COLLOQUIAL_OPTIONAL && COLLOQUIAL_MARKERS.containsMatchIn(e.translatedText)) {
                inconsistent.add(e.id to "تحتوي مفردات عامية خلاف النمط الافتراضي الفصيح.")
            }
            val role = contexts[e.id]?.uiRole ?: UiElementRole.GENERAL
            if (role == UiElementRole.BUTTON && e.translatedText.length > UiElementRole.BUTTON.maxRecommendedChars) {
                inconsistent.add(e.id to "نص زر طويل (${e.translatedText.length} حرفاً) قد ينقص أو يسبب انحراف أسلوب القوائم.")
            }
        }
        if (inconsistent.isNotEmpty()) {
            suggestions.add("راجع ${inconsistent.size} عبارة لتحسين توحيد الفصحى أو اختصار نصوص الأزرار دون حذف المعنى.")
        } else {
            suggestions.add("النبرة اللغوية موحدة وتلتزم بأسلوب ${styleMode.labelAr}.")
        }
        return ToneAnalysisReport(
            dominantToneAr = styleMode.labelAr,
            styleMode = styleMode,
            inconsistentEntries = inconsistent.take(50),
            suggestionsAr = suggestions,
            summaryAr = "تم فحص ${translated.size} نصاً على نمط ${styleMode.labelAr}: ${inconsistent.size} ملاحظات نبرة/طول."
        )
    }
}
