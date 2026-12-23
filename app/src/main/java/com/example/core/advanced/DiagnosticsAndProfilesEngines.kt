package com.example.core.advanced

import com.example.core.games.GameType
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PoModParser
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.XmlModParser
import com.example.core.parsers.YamlModParser
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.ModFileEntity
import com.example.data.local.TranslationEntryEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

// =====================================================================
// 4 (Doc1). RUNTIME LOCALIZATION DIAGNOSTICS (IMPORTED GAME LOGS)
// =====================================================================

enum class RuntimeIssueKind(val labelAr: String) {
    MISSING_TRANSLATION_KEY("مفتاح ترجمة مفقود وقت التشغيل"),
    EMPTY_STRING_RENDERED("نص فارغ ظهر في الواجهة"),
    ENGLISH_FALLBACK_DETECTED("بقاء النص بالإنجليزية"),
    LUA_RUNTIME_EXCEPTION("استثناء Lua مرتبط بالترجمة/الواجهة"),
    FONT_GLYPH_WARNING("تحذير خط/محارف أثناء التشغيل")
}

data class RuntimeLogFinding(
    val lineNumber: Int,
    val kind: RuntimeIssueKind,
    val detectedKeyOrSymbol: String,
    val linkedModFile: String,
    val rawLogLine: String,
    val suggestedFixAr: String
)

data class RuntimeDiagnosticsReport(
    val logLinesScanned: Int,
    val findings: List<RuntimeLogFinding>,
    val missingKeysCount: Int,
    val emptyStringsCount: Int,
    val englishRemainingCount: Int,
    val luaExceptionsCount: Int,
    val platformLimitationNoteAr: String,
    val summaryAr: String
)

object RuntimeLogDiagnosticsEngine {
    private val MISSING_KEY_PATTERNS = listOf(
        Regex("""Translation\s+key\s+not\s+found[:\s"']+([A-Za-z0-9_.\-]+)""", RegexOption.IGNORE_CASE),
        Regex("""Missing\s+translation\s+for[:\s"']+([A-Za-z0-9_.\-]+)""", RegexOption.IGNORE_CASE),
        Regex("""getText\(["']([^"']+)["']\).{0,30}(?:nil|null|missing|not found)""", RegexOption.IGNORE_CASE)
    )
    private val EMPTY_KEY_PATTERN = Regex("""(?:empty\s+translation|empty\s+string|blank\s+text).{0,40}["']?([A-Za-z0-9_.\-]+)["']?""", RegexOption.IGNORE_CASE)
    private val LUA_STACK_FILE = Regex("""([A-Za-z0-9_./\\-]+\.(?:lua|txt))(?::(\d+))?""", RegexOption.IGNORE_CASE)

    fun analyzeLogText(
        logContent: String,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        workspaceDir: File? = null
    ): RuntimeDiagnosticsReport {
        val lines = logContent.lines()
        val findings = mutableListOf<RuntimeLogFinding>()
        val modFileNames = files.map { it.relativePath }
        val entriesByKey = entries.mapNotNull { e -> e.keyName?.let { it to e } }.toMap()

        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.isBlank()) return@forEachIndexed
            val lineNo = idx + 1

            // 1. Missing translation key patterns
            for (pat in MISSING_KEY_PATTERNS) {
                val m = pat.find(trimmed)
                if (m != null) {
                    val key = m.groupValues[1]
                    val linked = entriesByKey[key]?.filePath
                        ?: findMatchingModFile(trimmed, modFileNames)
                        ?: "Translate/EN/UI_EN.txt"
                    findings.add(
                        RuntimeLogFinding(
                            lineNumber = lineNo,
                            kind = RuntimeIssueKind.MISSING_TRANSLATION_KEY,
                            detectedKeyOrSymbol = key,
                            linkedModFile = linked,
                            rawLogLine = trimmed.take(180),
                            suggestedFixAr = "أضف المفتاح '$key' إلى جدول Translate/EN وجدول AR، أو شغّل مصلح مفاتيح getText."
                        )
                    )
                    return@forEachIndexed
                }
            }

            // 2. Empty string rendered
            val emp = EMPTY_KEY_PATTERN.find(trimmed)
            if (emp != null) {
                val key = emp.groupValues[1]
                val linked = entriesByKey[key]?.filePath ?: findMatchingModFile(trimmed, modFileNames) ?: "ملف لغة غير محدد"
                findings.add(
                    RuntimeLogFinding(
                        lineNumber = lineNo,
                        kind = RuntimeIssueKind.EMPTY_STRING_RENDERED,
                        detectedKeyOrSymbol = key,
                        linkedModFile = linked,
                        rawLogLine = trimmed.take(180),
                        suggestedFixAr = "املأ قيمة غير فارغة للمفتاح '$key' في $linked."
                    )
                )
                return@forEachIndexed
            }

            // 3. Lua exception referencing mod file or getText/Translate
            if ((trimmed.contains("STACK TRACE", true) || trimmed.contains("attempted index", true) ||
                    trimmed.contains("ERROR:", true) || trimmed.contains("Exception", true)) &&
                (trimmed.contains(".lua", true) || trimmed.contains("getText", true) || trimmed.contains("Translate", true))
            ) {
                val linked = findMatchingModFile(trimmed, modFileNames) ?: "ملف Lua داخل المود"
                findings.add(
                    RuntimeLogFinding(
                        lineNumber = lineNo,
                        kind = RuntimeIssueKind.LUA_RUNTIME_EXCEPTION,
                        detectedKeyOrSymbol = linked.substringAfterLast('/'),
                        linkedModFile = linked,
                        rawLogLine = trimmed.take(180),
                        suggestedFixAr = "افحص الصياغة والأقواس وترميز UTF-8 بدون BOM في $linked."
                    )
                )
            } else if (trimmed.contains("missing glyph", true) || trimmed.contains("charset", true) || trimmed.contains("????")) {
                val linked = findMatchingModFile(trimmed, modFileNames) ?: "ملف لغة / خط"
                findings.add(
                    RuntimeLogFinding(
                        lineNumber = lineNo,
                        kind = RuntimeIssueKind.FONT_GLYPH_WARNING,
                        detectedKeyOrSymbol = "Glyph/UTF-8",
                        linkedModFile = linked,
                        rawLogLine = trimmed.take(180),
                        suggestedFixAr = "تحقق من أن language.txt يحدد UTF-8 وأن الخط يدعم العربية (0600..06FF)."
                    )
                )
            }
        }

        // Cross-check workspace/entries for keys remaining English in Arabic project
        val untranslatedEn = entries.filter {
            it.status != TranslationStatus.SKIPPED.name &&
                it.translatedText.isBlank() &&
                it.sourceText.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' }
        }
        untranslatedEn.take(20).forEach { e ->
            findings.add(
                RuntimeLogFinding(
                    lineNumber = 0,
                    kind = RuntimeIssueKind.ENGLISH_FALLBACK_DETECTED,
                    detectedKeyOrSymbol = e.keyName ?: e.sourceText.take(32),
                    linkedModFile = e.filePath,
                    rawLogLine = "مصدر لم يُترجم: \"${e.sourceText.take(80)}\"",
                    suggestedFixAr = "ترجم هذا النص في ${e.filePath} حتى لا يعرض بالإنجليزية أثناء اللعب."
                )
            )
        }

        val missingCnt = findings.count { it.kind == RuntimeIssueKind.MISSING_TRANSLATION_KEY }
        val emptyCnt = findings.count { it.kind == RuntimeIssueKind.EMPTY_STRING_RENDERED }
        val enCnt = findings.count { it.kind == RuntimeIssueKind.ENGLISH_FALLBACK_DETECTED }
        val luaCnt = findings.count { it.kind == RuntimeIssueKind.LUA_RUNTIME_EXCEPTION }

        return RuntimeDiagnosticsReport(
            logLinesScanned = lines.size,
            findings = findings,
            missingKeysCount = missingCnt,
            emptyStringsCount = emptyCnt,
            englishRemainingCount = enCnt,
            luaExceptionsCount = luaCnt,
            platformLimitationNoteAr = "توضيح تقني صريح: نظام Android يعزل التطبيقات ولا يسمح بقراءة ذاكرة اللعبة مباشرة أثناء تشغيلها؛ لذلك يعتمد هذا الفاحص على تحليل ملفات السجل المستوردة (مثل console.txt) وربطها بملفات المود.",
            summaryAr = "فُحص ${lines.size} سطر سجل: مفاتيح مفقودة=$missingCnt · نصوص فارغة=$emptyCnt · أخطاء Lua=$luaCnt · إنجليزية متبقية=$enCnt"
        )
    }

    private fun findMatchingModFile(line: String, modFileNames: List<String>): String? {
        val normLine = line.replace('\\', '/')
        val m = LUA_STACK_FILE.find(normLine)
        if (m != null) {
            val fname = m.groupValues[1].substringAfterLast('/')
            modFileNames.firstOrNull { it.endsWith(fname, true) }?.let { return it }
            return m.groupValues[1]
        }
        return modFileNames.firstOrNull { p -> normLine.contains(p.substringAfterLast('/'), ignoreCase = true) }
    }
}

// =====================================================================
// 8 (Doc1). GAME-SPECIFIC RULE PROFILES
// =====================================================================

data class GameRuleProfile(
    val id: String,
    val gameType: GameType,
    val gameNameAr: String,
    val fileTypesAr: String,
    val languagePathsAr: String,
    val loadingMechanismAr: String,
    val extractionRulesAr: String,
    val generationRulesAr: String,
    val saveRulesAr: String,
    val testingProcedureAr: String
)

object GameRuleProfileRegistry {
    private val customProfiles = mutableListOf<GameRuleProfile>()

    val builtInProfiles: List<GameRuleProfile> = listOf(
        GameRuleProfile(
            id = "pz_b41_b42",
            gameType = GameType.PROJECT_ZOMBOID,
            gameNameAr = "Project Zomboid (Build 41 / 42)",
            fileTypesAr = ".lua, Translate/*.txt, media/scripts/*.txt, .json, .xml, .ini",
            languagePathsAr = "Build 41: media/lua/shared/Translate/<LANG>/ | Build 42: 42/media/lua/shared/Translate/<LANG>/",
            loadingMechanismAr = "يقرأ المحرك language.txt وجداول Lua (مثل UI_AR = { ... }) مع الرجوع إلى EN لأي مفتاح ناقص.",
            extractionRulesAr = "استخراج نصوص الجداول _EN فقط، وتحويل نصوص واجهات Lua عند الطلب إلى getText(...) مع حماية دوال Lua.",
            generationRulesAr = "إنشاء مجلد AR (أو ARB حسب الاختيار) + language.txt (text=Arabic, charset=UTF-8) وتحويل أسماء الجداول إلى *_AR.",
            saveRulesAr = "UTF-8 صافي بدون BOM مع الحفاظ على ترتيب المفاتيح والتعليقات الأصلية وإعادة ضغط ZIP والتحقق من CRC32.",
            testingProcedureAr = "تفعيل المود في Zomdroid/PZ، اختيار اللغة العربية، وفحص القوائم ثم استيراد console.txt هنا عند وجود أي خطأ."
        ),
        GameRuleProfile(
            id = "unity_loc",
            gameType = GameType.UNITY_LOC_MOD,
            gameNameAr = "Unity Localization (BepInEx / MelonLoader)",
            fileTypesAr = ".json, .csv, .yaml, .po, .xml",
            languagePathsAr = "Localization/, lang/en.json -> lang/ar.json أو استبدال القيم مع الإبقاء على المفاتيح.",
            loadingMechanismAr = "تحميل ملفات JSON/CSV وفق رمز اللغة (ar / ar-SA) أو عبر إضافات تعريب مثل XUnity.",
            extractionRulesAr = "استخراج قيم النصوص من JSON/YAML/PO/CSV دون المساس بأسماء الحقول أو معرفات الأصول.",
            generationRulesAr = "توليد/تحديث ملف اللغة العربية بترميز UTF-8 القياسي مع الإبقاء على هيكل الكائنات.",
            saveRulesAr = "التحقق من صحة JSON/CSV/YAML قبل الكتابة وحفظ نسخة احتياطية لكل ملف.",
            testingProcedureAr = "نسخ حزمة المود إلى مجلد BepInEx/MelonLoader، تشغيل اللعبة، وفحص BepInEx/LogOutput.log هنا."
        ),
        GameRuleProfile(
            id = "unreal_loc",
            gameType = GameType.GENERIC_JSON_INI_MOD,
            gameNameAr = "Unreal Engine (.po / .ini / .json المستخرجة)",
            fileTypesAr = ".po, .pot, .ini, .json, .xml",
            languagePathsAr = "Content/Localization/<Target>/en/*.po -> ar/*.po أو ملفات INI/JSON المستخرجة.",
            loadingMechanismAr = "تجميع ملفات PO/Archive بصيغة UTF-8 مع مطابقة msgid / namespace.",
            extractionRulesAr = "استخراج حقول msgstr / مفاتيح INI مع حماية المتغيرات مثل {0} و {PlayerName}.",
            generationRulesAr = "كتابة msgstr العربية مع الحفاظ على ترويسات Gettext وCRLF/LF الأصلية.",
            saveRulesAr = "التحقق من سلامة PO وJSON وINI دون إتلاف الأصول الثنائية (.uasset / .locres).",
            testingProcedureAr = "إعادة حزم ملفات التعريب في مجلد المود ثم فحص سجل التشغيل عند وجود مفاتيح غير محملة."
        )
    )

    fun registerProfile(profile: GameRuleProfile) {
        customProfiles.removeAll { it.id == profile.id }
        customProfiles.add(0, profile)
    }

    fun allProfiles(): List<GameRuleProfile> = customProfiles + builtInProfiles

    fun profileFor(gameType: GameType): GameRuleProfile =
        allProfiles().firstOrNull { it.gameType == gameType } ?: builtInProfiles.last()
}

// =====================================================================
// 11 (Doc1). TRANSLATION EVIDENCE CHECKER (3-STATE REAL EVIDENCE)
// =====================================================================

enum class EvidenceVerdict(val labelAr: String) {
    PASSED("اجتاز الفحص"),
    NEEDS_REVIEW("يحتاج إلى مراجعة"),
    FAILED("فشل الفحص")
}

data class EvidenceCheckItem(
    val id: String,
    val titleAr: String,
    val verdict: EvidenceVerdict,
    val detailAr: String,
    val affectedCount: Int
)

data class TranslationEvidenceReport(
    val overallVerdict: EvidenceVerdict,
    val checks: List<EvidenceCheckItem>,
    val passedCount: Int,
    val reviewCount: Int,
    val failedCount: Int,
    val summaryAr: String
)

object TranslationEvidenceCheckerEngine {
    private val LATIN_WORD = Regex("""[A-Za-z]{3,}""")

    fun evaluate(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        resolvedArabicCode: String = "AR"
    ): TranslationEvidenceReport {
        val items = mutableListOf<EvidenceCheckItem>()
        val active = entries.filter { it.status != TranslationStatus.SKIPPED.name }

        // 1. Remaining untranslated English strings
        val remainingEn = active.count {
            it.translatedText.isBlank() && LATIN_WORD.containsMatchIn(it.sourceText)
        }
        items.add(
            EvidenceCheckItem(
                id = "remaining_en",
                titleAr = "النصوص الإنجليزية المتبقية القابلة للترجمة",
                verdict = when {
                    remainingEn == 0 -> EvidenceVerdict.PASSED
                    remainingEn <= 3 -> EvidenceVerdict.NEEDS_REVIEW
                    else -> EvidenceVerdict.FAILED
                },
                detailAr = if (remainingEn == 0) "لا توجد نصوص إنجليزية منسية." else "يوجد $remainingEn نصاً قابلاً للترجمة ما زال فارغاً.",
                affectedCount = remainingEn
            )
        )

        // 2. Empty / rejected / failed translations
        val emptyOrFailed = active.count { it.status == TranslationStatus.FAILED.name || it.status == TranslationStatus.REJECTED.name || it.translatedText.isBlank() }
        items.add(
            EvidenceCheckItem(
                id = "empty_failed",
                titleAr = "الترجمات الفارغة أو الفاشلة",
                verdict = when {
                    emptyOrFailed == 0 -> EvidenceVerdict.PASSED
                    active.all { it.translatedText.isBlank() } -> EvidenceVerdict.FAILED
                    else -> EvidenceVerdict.NEEDS_REVIEW
                },
                detailAr = "عدد السجلات الفارغة أو الفاشلة: $emptyOrFailed من ${active.size}.",
                affectedCount = emptyOrFailed
            )
        )

        // 3. Altered or missing placeholders
        val phBroken = active.count { it.translatedText.isNotBlank() && PlaceholderProtector.hasMismatch(it.sourceText, it.translatedText) }
        items.add(
            EvidenceCheckItem(
                id = "placeholders",
                titleAr = "سلامة المتغيرات البرمجية (%s / <LINE> / {0})",
                verdict = if (phBroken == 0) EvidenceVerdict.PASSED else EvidenceVerdict.FAILED,
                detailAr = if (phBroken == 0) "جميع المتغيرات محفوظة بدقة." else "$phBroken نصاً تغيّر فيه متغير أو وسم.",
                affectedCount = phBroken
            )
        )

        // 4. Missing getText keys
        val auditFiles = files.mapNotNull { fe ->
            val kind = FileAnalyzer.classifyFile(fe.relativePath)
            if (kind == FileKind.LUA || kind == FileKind.TRANSLATE) {
                val f = File(workspaceDir, fe.relativePath)
                if (f.exists()) fe.relativePath to f else null
            } else null
        }
        val locAudit = FileAnalyzer.auditLocalization(auditFiles)
        val missingKeys = locAudit.missingReferences.size
        items.add(
            EvidenceCheckItem(
                id = "missing_keys",
                titleAr = "المفاتيح المفقودة بين Lua و Translate",
                verdict = when {
                    missingKeys == 0 -> EvidenceVerdict.PASSED
                    else -> EvidenceVerdict.NEEDS_REVIEW
                },
                detailAr = if (missingKeys == 0) "جميع مراجع getText متطابقة." else "يوجد $missingKeys مرجع getText بلا تعريف في Translate/EN.",
                affectedCount = missingKeys
            )
        )

        // 5. File syntax integrity
        var syntaxErrs = 0
        for (fe in files) {
            val kind = FileAnalyzer.classifyFile(fe.relativePath)
            if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) continue
            val f = File(workspaceDir, fe.relativePath)
            if (!f.exists() || !f.isFile) continue
            val txt = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            val ok = when (kind) {
                FileKind.LUA, FileKind.TRANSLATE -> LuaParser.validateSyntax(txt).isSuccess
                FileKind.JSON -> JsonModParser.validateSyntax(txt).isSuccess
                FileKind.XML -> XmlModParser.validateSyntax(txt).isSuccess
                FileKind.YAML -> YamlModParser.validateSyntax(txt).isSuccess
                FileKind.PO -> PoModParser.validateSyntax(txt).isSuccess
                else -> true
            }
            if (!ok) syntaxErrs++
        }
        items.add(
            EvidenceCheckItem(
                id = "syntax_structure",
                titleAr = "سلامة بنية وصياغة الملفات",
                verdict = if (syntaxErrs == 0) EvidenceVerdict.PASSED else EvidenceVerdict.FAILED,
                detailAr = if (syntaxErrs == 0) "جميع الملفات سليمة الصياغة ($resolvedArabicCode)." else "فشل تحليل الصياغة في $syntaxErrs ملفاً.",
                affectedCount = syntaxErrs
            )
        )

        // 6. Terminology inconsistency
        val termInconsistencies = active
            .filter { it.translatedText.isNotBlank() }
            .groupBy { it.sourceText.trim().lowercase(Locale.ROOT) }
            .count { (_, grp) -> grp.map { it.translatedText.trim() }.distinct().size > 1 }
        items.add(
            EvidenceCheckItem(
                id = "terminology_consistency",
                titleAr = "اتساق المصطلحات عبر ملفات المود",
                verdict = if (termInconsistencies == 0) EvidenceVerdict.PASSED else EvidenceVerdict.NEEDS_REVIEW,
                detailAr = if (termInconsistencies == 0) "المصطلحات متسقة عبر جميع الملفات." else "يوجد $termInconsistencies مصطلحاً بترجمات متفاوتة بين الملفات.",
                affectedCount = termInconsistencies
            )
        )

        // 7. Corrupt glyphs / original-vs-translation suspicious divergence
        val corruptOrWeird = active.count {
            it.translatedText.contains('\uFFFD') || Regex("""\?{3,}""").containsMatchIn(it.translatedText)
        }
        items.add(
            EvidenceCheckItem(
                id = "corrupt_glyphs",
                titleAr = "اختلال الحروف أو ظهور ???",
                verdict = if (corruptOrWeird == 0) EvidenceVerdict.PASSED else EvidenceVerdict.FAILED,
                detailAr = if (corruptOrWeird == 0) "خالية تماماً من علامات التلف." else "$corruptOrWeird نصاً يحتوي ??? أو U+FFFD.",
                affectedCount = corruptOrWeird
            )
        )

        val failCnt = items.count { it.verdict == EvidenceVerdict.FAILED }
        val revCnt = items.count { it.verdict == EvidenceVerdict.NEEDS_REVIEW }
        val passCnt = items.count { it.verdict == EvidenceVerdict.PASSED }
        val overall = when {
            failCnt > 0 -> EvidenceVerdict.FAILED
            revCnt > 0 -> EvidenceVerdict.NEEDS_REVIEW
            else -> EvidenceVerdict.PASSED
        }
        return TranslationEvidenceReport(
            overallVerdict = overall,
            checks = items,
            passedCount = passCnt,
            reviewCount = revCnt,
            failedCount = failCnt,
            summaryAr = "الحكم المبني على الأدلة: ${overall.labelAr} (نجح $passCnt · مراجعة $revCnt · فشل $failCnt)"
        )
    }
}

// =====================================================================
// 13 (Doc1). TERMINOLOGY CONSISTENCY MONITOR
// =====================================================================

data class TerminologyTermCluster(
    val sourceNormalized: String,
    val displaySource: String,
    val uiRole: UiElementRole,
    val translationsWithCounts: Map<String, Int>,
    val preferredTranslation: String,
    val hasDivergence: Boolean,
    val matchingEntryIds: List<Long>
)

object TerminologyConsistencyMonitor {
    fun buildClusters(
        entries: List<TranslationEntryEntity>,
        contexts: Map<Long, ReconstructedSourceContext>
    ): List<TerminologyTermCluster> {
        // Group strictly by (normalizedSource, uiRoleGroup) so conflicting UI roles aren't blindly merged!
        return entries
            .filter { it.translatedText.isNotBlank() && it.status != TranslationStatus.SKIPPED.name }
            .groupBy { e ->
                val role = contexts[e.id]?.uiRole ?: ContextAndConstraintEngine.classifyUiRole(e)
                "${e.sourceText.trim().lowercase(Locale.ROOT)}||${role.name}"
            }
            .mapNotNull { (_, grp) ->
                if (grp.isEmpty()) return@mapNotNull null
                val first = grp.first()
                val role = contexts[first.id]?.uiRole ?: ContextAndConstraintEngine.classifyUiRole(first)
                val variants = grp.groupingBy { it.translatedText.trim() }.eachCount()
                val preferred = grp.firstOrNull { it.status == TranslationStatus.APPROVED.name }?.translatedText?.trim()
                    ?: variants.maxByOrNull { it.value }?.key.orEmpty()
                TerminologyTermCluster(
                    sourceNormalized = first.sourceText.trim().lowercase(Locale.ROOT),
                    displaySource = first.sourceText.trim(),
                    uiRole = role,
                    translationsWithCounts = variants,
                    preferredTranslation = preferred,
                    hasDivergence = variants.size > 1,
                    matchingEntryIds = grp.map { it.id }
                )
            }
            .sortedWith(compareByDescending<TerminologyTermCluster> { it.hasDivergence }.thenByDescending { it.matchingEntryIds.size })
    }
}

// =====================================================================
// 7, 10, 11, 12, 16, 17 (Doc2). HIDDEN/UNKNOWN FORMAT, EXTERNAL DEPS, INTEGRITY GUARD, LICENSES, RESOURCE PROFILER
// =====================================================================

data class FormatFingerprintItem(
    val filePath: String,
    val extension: String,
    val detectedSignatureType: String,
    val isBinary: Boolean,
    val extensionMismatch: Boolean,
    val recommendedAnalyzerAr: String,
    val embeddedStringsCount: Int,
    val embeddedPreview: List<String>
)

data class ExternalDependencyReport(
    val requiredModIds: List<String>,
    val missingAssetPaths: List<String>,
    val externalLuaLibs: List<String>,
    val summaryAr: String
)

data class IntegritySnapshotItem(
    val filePath: String,
    val sha256Short: String,
    val crc32: Long,
    val sizeBytes: Long,
    val statusNoteAr: String
)

data class IntegrityGuardReport(
    val snapshotCount: Int,
    val duplicateKeyFilesCount: Int,
    val missingGetTextCount: Int,
    val backupAvailable: Boolean,
    val snapshots: List<IntegritySnapshotItem>,
    val summaryAr: String
)

data class LicenseFindingItem(
    val filePath: String,
    val categoryAr: String,
    val detectedLicense: String,
    val redistributionWarningAr: String,
    val requiresReview: Boolean
)

data class ResourceProfileSnapshot(
    val usedHeapMb: Double,
    val maxHeapMb: Double,
    val freeHeapMb: Double,
    val tempCacheFilesCount: Int,
    val tempCacheSizeBytes: Long,
    val largestFileBytes: Long,
    val lowMemoryRisk: Boolean,
    val recommendationAr: String
)

object SecurityAndResourceEngines {
    private val ASSET_REF_REGEX = Regex("""["']((?:media/)?[A-Za-z0-9_./-]+\.(?:png|jpg|ogg|wav|fnt|ttf|otf|fbx|x|txt))["']""", RegexOption.IGNORE_CASE)
    private val ASCII_PRINTABLE_RUN = Regex("""[A-Za-z][A-Za-z0-9 _.,:!?\-]{4,50}""")

    fun scanUnknownFormatsAndHiddenResources(
        workspaceDir: File,
        files: List<ModFileEntity>
    ): List<FormatFingerprintItem> {
        val results = mutableListOf<FormatFingerprintItem>()
        for (fe in files) {
            val rel = fe.relativePath
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue
            val head = ByteArray(minOf(4096, f.length().toInt().coerceAtLeast(0)))
            if (head.isNotEmpty()) {
                f.inputStream().use { it.read(head) }
            }
            val sigType = detectMagicSignature(head, rel)
            val isBin = sigType.first
            val ext = rel.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val declaredKind = FileAnalyzer.classifyFile(rel)
            val mismatch = (isBin && declaredKind != FileKind.BINARY) || (!isBin && declaredKind == FileKind.BINARY && !rel.endsWith(".fnt", true))

            val embedded = mutableListOf<String>()
            if (isBin && (sigType.second.contains("Unknown", true) || rel.endsWith(".bin", true) || rel.endsWith(".dat", true))) {
                val ascii = String(head, StandardCharsets.ISO_8859_1)
                ASCII_PRINTABLE_RUN.findAll(ascii).take(6).forEach { m ->
                    embedded.add(m.value.trim())
                }
            }
            val analyzerRec = when {
                mismatch -> "تحذير: الامتداد .$ext يضلل المحتوى الحقيقي (${sigType.second})؛ يُحظر التعديل النصي."
                isBin -> "أصل ثنائي محمي (${sigType.second})؛ القراءة فقط."
                declaredKind != FileKind.UNSUPPORTED_TEXT -> "محلل ${declaredKind.labelAr}"
                else -> "ملف نصي غير معرّف الصيغة — مقروء فقط دون تعديل."
            }
            results.add(
                FormatFingerprintItem(
                    filePath = rel,
                    extension = ext,
                    detectedSignatureType = sigType.second,
                    isBinary = isBin,
                    extensionMismatch = mismatch,
                    recommendedAnalyzerAr = analyzerRec,
                    embeddedStringsCount = embedded.size,
                    embeddedPreview = embedded
                )
            )
        }
        return results
    }

    private fun detectMagicSignature(bytes: ByteArray, path: String): Pair<Boolean, String> {
        if (bytes.isEmpty()) return false to "Empty File"
        if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
            return true to "PNG Image (89 50 4E 47)"
        }
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 0x03.toByte()) {
            return true to "ZIP Container (PK 03 04)"
        }
        if (bytes.size >= 4 && bytes[0] == 0x4F.toByte() && bytes[1] == 0x67.toByte() && bytes[2] == 0x67.toByte()) {
            return true to "OGG Vorbis Audio"
        }
        if (bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) {
            return true to "RIFF/WAV Container"
        }
        if (bytes.size >= 4 && bytes[0] == 0x1B.toByte() && bytes[1] == 0x4C.toByte() && bytes[2] == 0x75.toByte() && bytes[3] == 0x61.toByte()) {
            return true to "Compiled Lua Bytecode (LUAC)"
        }
        if (bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x01.toByte() && bytes[2] == 0x00.toByte()) {
            return true to "TrueType Font (TTF)"
        }
        if (bytes.size >= 15 && String(bytes.copyOfRange(0, 15), StandardCharsets.US_ASCII) == "SQLite format 3") {
            return true to "SQLite Database"
        }
        val nullBytes = bytes.count { it == 0.toByte() }
        val nonText = bytes.count { b ->
            val v = b.toInt() and 0xFF
            v < 0x09 || (v in 0x0E..0x1F)
        }
        if (nullBytes > 0 || nonText > bytes.size / 10) {
            return true to "Unknown Binary (${path.substringAfterLast('.', "bin")})"
        }
        return false to "UTF-8 / Text Stream"
    }

    fun scanExternalDependencies(workspaceDir: File, files: List<ModFileEntity>): ExternalDependencyReport {
        val modMeta = ModInfoExtractor.extractFromWorkspace(workspaceDir, files.map { it.relativePath })
        val existingLower = files.map { it.relativePath.replace('\\', '/').lowercase(Locale.ROOT) }.toSet()
        val missingAssets = mutableListOf<String>()
        val extLibs = mutableListOf<String>()

        for (fe in files) {
            val f = File(workspaceDir, fe.relativePath)
            if (!f.exists() || fe.sizeBytes > 2L * 1024L * 1024L) continue
            val kind = FileAnalyzer.classifyFile(fe.relativePath)
            if (kind != FileKind.LUA && !fe.relativePath.contains("scripts/", true)) continue
            val text = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrDefault("")
            ASSET_REF_REGEX.findAll(text).forEach { m ->
                val ref = m.groupValues[1].replace('\\', '/').lowercase(Locale.ROOT)
                val found = ref in existingLower || existingLower.any { it.endsWith("/$ref") || it.endsWith("/media/$ref") }
                if (!found && (ref.startsWith("media/") || ref.endsWith(".png") || ref.endsWith(".ogg"))) {
                    missingAssets.add("${fe.relativePath} -> $ref")
                }
            }
            if (kind == FileKind.LUA) {
                Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""").findAll(text).forEach { rm ->
                    val r = rm.groupValues[1]
                    if (r.contains("/") || r.contains(".")) extLibs.add(r)
                }
            }
        }
        val missDist = missingAssets.distinct()
        return ExternalDependencyReport(
            requiredModIds = modMeta.requiredMods,
            missingAssetPaths = missDist,
            externalLuaLibs = extLibs.distinct(),
            summaryAr = "تبعيات المود: ${modMeta.requiredMods.size} · موارد مفقودة: ${missDist.size} · مكتبات مستدعاة: ${extLibs.distinct().size}"
        )
    }

    fun inspectIntegrity(workspaceDir: File, files: List<ModFileEntity>): IntegrityGuardReport {
        val snapshots = files.take(120).mapNotNull { fe ->
            val f = File(workspaceDir, fe.relativePath)
            if (!f.exists() || !f.isFile) return@mapNotNull null
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            f.inputStream().use { inp ->
                while (true) {
                    val r = inp.read(buf)
                    if (r <= 0) break
                    digest.update(buf, 0, r)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }.take(12)
            IntegritySnapshotItem(
                filePath = fe.relativePath,
                sha256Short = sha,
                crc32 = fe.crc32,
                sizeBytes = f.length(),
                statusNoteAr = if (fe.duplicateKeysCsv.isBlank()) "بصمة سليمة" else "مفاتيح مكررة: ${fe.duplicateKeysCsv}"
            )
        }
        val bkpDir = File(workspaceDir.parentFile ?: workspaceDir, "backups")
        val hasBkp = bkpDir.exists() && (bkpDir.listFiles()?.isNotEmpty() == true)
        val dupFiles = files.count { it.duplicateKeysCsv.isNotBlank() }
        val auditFiles = files.mapNotNull { fe ->
            val k = FileAnalyzer.classifyFile(fe.relativePath)
            if (k == FileKind.LUA || k == FileKind.TRANSLATE) File(workspaceDir, fe.relativePath).takeIf { it.exists() }?.let { fe.relativePath to it } else null
        }
        val missingGet = FileAnalyzer.auditLocalization(auditFiles).missingReferences.size
        return IntegrityGuardReport(
            snapshotCount = snapshots.size,
            duplicateKeyFilesCount = dupFiles,
            missingGetTextCount = missingGet,
            backupAvailable = hasBkp,
            snapshots = snapshots,
            summaryAr = "بصمات SHA-256: ${snapshots.size} · ملفات بمفاتيح مكررة: $dupFiles · مفاتيح مفقودة: $missingGet"
        )
    }

    fun analyzeLicenses(workspaceDir: File, files: List<ModFileEntity>): List<LicenseFindingItem> {
        val findings = mutableListOf<LicenseFindingItem>()
        for (fe in files) {
            val rel = fe.relativePath
            val low = rel.lowercase(Locale.ROOT)
            val f = File(workspaceDir, rel)
            if (!f.exists() || !f.isFile) continue
            when {
                low.contains("license") || low.contains("copying") || low.endsWith("readme.txt") || low.endsWith("readme.md") -> {
                    val txt = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrDefault("")
                    val (lic, warn, review) = when {
                        txt.contains("All Rights Reserved", true) -> Triple("All Rights Reserved", "يمنع إعادة التوزيع المعدّل دون إذن المؤلف.", true)
                        txt.contains("NC", true) && txt.contains("Creative Commons", true) -> Triple("CC BY-NC", "توزيع غير تجاري فقط مع وجوب الإسناد للمؤلف.", true)
                        txt.contains("GPL", true) -> Triple("GNU GPL", "يتطلب ترخيص المشتقات بنص GPL وإرفاق المصدر.", true)
                        txt.contains("MIT License", true) -> Triple("MIT License", "يسمح بالتعديل وإعادة التوزيع مع إبقاء إشعار الحقوق.", false)
                        txt.contains("Apache License", true) -> Triple("Apache 2.0", "يسمح بالتعديل وإعادة التوزيع مع حفظ الإشعار.", false)
                        else -> Triple("ملف ترخيص / توضيح مخصص", "اقرأ شروط المؤلف قبل نشر حزمة المود المعدلة.", true)
                    }
                    findings.add(LicenseFindingItem(rel, "ملف ترخيص/توثيق", lic, warn, review))
                }
                low.endsWith(".ttf") || low.endsWith(".otf") || low.endsWith(".fnt") -> {
                    findings.add(
                        LicenseFindingItem(
                            filePath = rel,
                            categoryAr = "خط مدمج",
                            detectedLicense = "يتطلب التحقق من رخصة الخط",
                            redistributionWarningAr = "بعض الخطوط تمنع إعادة التوزيع في الحزم المرفوعة؛ لا يعاد توزيعها إلا إذا كان الترخيص يسمح.",
                            requiresReview = true
                        )
                    )
                }
            }
        }
        return findings
    }

    fun profileResources(cacheDir: File, files: List<ModFileEntity>): ResourceProfileSnapshot {
        val rt = Runtime.getRuntime()
        val maxMb = rt.maxMemory().toDouble() / (1024.0 * 1024.0)
        val totalMb = rt.totalMemory().toDouble() / (1024.0 * 1024.0)
        val freeHeap = rt.freeMemory().toDouble() / (1024.0 * 1024.0)
        val usedMb = (totalMb - freeHeap).coerceAtLeast(0.0)
        val remainingMb = (maxMb - usedMb).coerceAtLeast(0.0)

        var tempCount = 0
        var tempBytes = 0L
        cacheDir.listFiles()?.forEach { child ->
            if (child.isFile && child.name.startsWith("import_")) {
                tempCount++
                tempBytes += child.length()
            } else if (child.isDirectory && child.name == "exports") {
                child.listFiles()?.forEach { exp ->
                    if (exp.isFile) {
                        tempCount++
                        tempBytes += exp.length()
                    }
                }
            }
        }

        val largest = files.maxOfOrNull { it.sizeBytes } ?: 0L
        val lowMem = maxMb > 0.0 && (usedMb / maxMb) > 0.80
        val rec = if (lowMem) {
            "ضغط مرتفع على الذاكرة (%.0f%%)؛ نظّف الملفات المؤقتة وعالج الملفات على دفعات.".format(Locale.US, (usedMb / maxMb) * 100.0)
        } else {
            "استهلاك طبيعي (%.1f / %.0f MB) · حجم الملفات المؤقتة: %.2f MB".format(Locale.US, usedMb, maxMb, tempBytes / (1024.0 * 1024.0))
        }
        return ResourceProfileSnapshot(usedMb, maxMb, remainingMb, tempCount, tempBytes, largest, lowMem, rec)
    }

    fun cleanTempCacheFiles(cacheDir: File): Int {
        var deleted = 0
        cacheDir.listFiles()?.forEach { child ->
            if (child.isFile && (child.name.startsWith("import_") || child.name.endsWith("_demo.zip", true))) {
                if (child.delete()) deleted++
            }
        }
        return deleted
    }
}
