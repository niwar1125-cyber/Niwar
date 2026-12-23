package com.example.core.ai

import com.example.core.advanced.ModLoadOrderReport
import com.example.core.api.EngineConfig
import com.example.core.code.ArabicLuaShaperRepairEngine
import com.example.core.code.CodeIssue
import com.example.core.code.CodeIssueType
import com.example.core.code.CodePatchResult
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.dev.DeveloperIntentReport
import com.example.core.files.ModFileBrowserEngine
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.PzModIntelligenceReport
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.ModFileEntity
import com.example.data.local.RepairOutcomeEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.TranslatorSettings
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

data class AiCoreToolDecision(
    val domainAr: String,
    val selectedToolAr: String,
    val reasonAr: String,
    val targetCount: Int
)

data class AiCoreDiagnosisPlan(
    val projectArchitectureAr: String,
    val targetArabicCode: String,
    val targetArabicReasonAr: String,
    val filesToTranslate: List<String>,
    val filesToRepair: List<String>,
    val filesProtected: List<String>,
    val protectedSymbols: List<String>,
    val toolDecisions: List<AiCoreToolDecision>,
    val priorityOrderSummaryAr: String,
    val excludedFailedStrategiesCount: Int,
    val textCategoryBreakdown: Map<TextContentCategory, Int>,
    val diagnosisSummaryAr: String,
    val selectedToolsSummaryAr: String
)

data class PreflightGuardResult(
    val passed: Boolean,
    val usableSpaceBytes: Long,
    val requiredSpaceBytes: Long,
    val backedUpFilesCount: Int,
    val messageAr: String
)

data class IsolationRepairBatchResult(
    val appliedPatches: List<CodePatchResult>,
    val recordedOutcomes: List<RepairOutcomeEntity>,
    val skippedByLearningCount: Int,
    val rolledBackFiles: List<String>,
    val isolatedFailureMessages: List<String>
)

data class FileVerificationRecord(
    val filePath: String,
    val kind: FileKind,
    val hadTranslatableStrings: Boolean,
    val wasRepaired: Boolean,
    val syntaxValid: Boolean,
    val keysIntact: Boolean,
    val arabicQualityClean: Boolean,
    val zipVerified: Boolean,
    val allEntriesTranslated: Boolean,
    val failureReasons: List<String>,
    val checksPassed: Int = 10,
    val checksTotal: Int = 10
) {
    val passed: Boolean
        get() = failureReasons.isEmpty() && syntaxValid && keysIntact && arabicQualityClean && zipVerified

    val qualityScore: Int
        get() = ((checksPassed.toFloat() / checksTotal.coerceAtLeast(1)) * 100f).toInt().coerceIn(0, 100)
}

data class WorkspaceVerificationSummary(
    val records: List<FileVerificationRecord>,
    val completedVerifiedFilesCount: Int,
    val remainingFilesCount: Int,
    val failedFilesCount: Int,
    val unchangedFilesCount: Int,
    val failedFilePaths: List<String>,
    val repairableEntryUids: List<String>,
    val hasRepairableCodeOrArabicDefects: Boolean,
    val detailedErrorReportAr: String,
    val perFileReportSummaryAr: String
)

/**
 * Central AI Core:
 * Diagnoses the full project tree, dynamically orders repair/translation stages,
 * prevents failed strategy repetition via RepairOutcome memory with per-file isolation & rollback,
 * enforces disk/backup preflight safety, and runs 10-point closed-loop file & ZIP verification.
 */
object CentralAiCore {

    private const val MIN_REQUIRED_BUFFER_BYTES = 64L * 1024L
    private const val MAX_REPAIR_ATTEMPTS_PER_ISSUE = 2

    private val CORRUPT_QMARK_RUN = Regex("""\?{3,}""")
    private val PRESENTATION_ARABIC = Regex("""[\uFE70-\uFEFF\u202A-\u202E\u2066-\u2069]""")

    fun classifyTextContent(
        sourceText: String,
        filePath: String,
        keyName: String? = null
    ): TextContentCategory {
        val lowPath = filePath.lowercase(Locale.ROOT)
        val lowKey = keyName.orEmpty().lowercase(Locale.ROOT)
        val trimmed = sourceText.trim()
        return when {
            lowPath.contains("sandbox") || lowKey.startsWith("sandbox_") || lowPath.contains("settings") ->
                TextContentCategory.SETTINGS
            lowPath.contains("dialogue") || lowPath.contains("radio") || lowPath.contains("recorded_media") ||
                lowKey.contains("dialogue") || lowKey.contains("speech") || lowKey.contains("character") ->
                TextContentCategory.DIALOGUE
            lowPath.contains("itemname") || lowPath.contains("recipes") || lowPath.contains("scripts") ||
                lowKey.startsWith("itemname_") || lowKey.startsWith("recipe_") ->
                TextContentCategory.ITEM_DESCRIPTION
            trimmed.length > 120 || trimmed.count { it == '\n' } >= 2 ->
                TextContentCategory.GENERAL
            else -> TextContentCategory.BUTTON
        }
    }

    /**
     * Sentence/newline-aware chunker that preserves atomic placeholders like [PH_0] or %1$s
     * when preparing extra-long narratives or logs.
     */
    fun chunkLongTextSafely(text: String, maxChunkChars: Int = 450): List<Pair<String, String>> {
        if (text.length <= maxChunkChars) return listOf(text to "")
        val parts = mutableListOf<Pair<String, String>>()
        val protectedSpans = Regex("""\[PH_\d+\]|%(?:\d+\$)?[sdif]|\{\d+\}""").findAll(text).map { it.range }.toList()
        var start = 0
        val n = text.length
        while (start < n) {
            if (n - start <= maxChunkChars) {
                parts.add(text.substring(start) to "")
                break
            }
            val hardLimit = minOf(n, start + maxChunkChars)
            val minPref = start + (maxChunkChars / 3)
            var splitIdx = -1

            for (i in hardLimit downTo minPref) {
                if (i < n && text[i - 1] == '\n' && protectedSpans.none { i in it }) {
                    splitIdx = i
                    break
                }
            }
            if (splitIdx < 0) {
                for (i in hardLimit downTo minPref) {
                    if (i > start + 1 && i < n && text[i].isWhitespace() &&
                        text[i - 1] in charArrayOf('.', '!', '?', '؟', ';') &&
                        protectedSpans.none { i in it }
                    ) {
                        splitIdx = i
                        break
                    }
                }
            }
            if (splitIdx < 0) {
                for (i in hardLimit downTo start + 1) {
                    if (i < n && text[i].isWhitespace() && protectedSpans.none { i in it }) {
                        splitIdx = i
                        break
                    }
                }
            }
            if (splitIdx <= start) {
                var cut = hardLimit
                val inside = protectedSpans.firstOrNull { cut in it }
                if (inside != null) cut = if (inside.first > start) inside.first else inside.last + 1
                splitIdx = cut.coerceIn(start + 1, n)
                parts.add(text.substring(start, splitIdx) to "")
                start = splitIdx
                continue
            }
            var wsEnd = splitIdx
            while (wsEnd < n && text[wsEnd].isWhitespace()) wsEnd++
            parts.add(text.substring(start, splitIdx) to text.substring(splitIdx, wsEnd))
            start = wsEnd
        }
        return parts
    }

    fun runPreflightBackupAndDiskCheck(
        workspaceDir: File,
        filesToMutate: List<String>
    ): PreflightGuardResult {
        if (!workspaceDir.exists() || !workspaceDir.isDirectory) {
            return PreflightGuardResult(
                passed = false,
                usableSpaceBytes = 0L,
                requiredSpaceBytes = MIN_REQUIRED_BUFFER_BYTES,
                backedUpFilesCount = 0,
                messageAr = "مساحة عمل المشروع غير موجودة: ${workspaceDir.absolutePath}"
            )
        }
        val estimatedFilesBytes = filesToMutate.sumOf { rel ->
            File(workspaceDir, rel).takeIf { it.exists() && it.isFile }?.length() ?: 0L
        }
        val required = maxOf(MIN_REQUIRED_BUFFER_BYTES, estimatedFilesBytes * 2L)
        val usable = workspaceDir.usableSpace
        if (usable > 0L && usable < required) {
            return PreflightGuardResult(
                passed = false,
                usableSpaceBytes = usable,
                requiredSpaceBytes = required,
                backedUpFilesCount = 0,
                messageAr = "المساحة الحرة غير كافية (${usable / 1024}KB متاح مقابل ${required / 1024}KB مطلوب)."
            )
        }
        val stamp = "preflight_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        var backedUp = 0
        for (rel in filesToMutate.distinct()) {
            val f = File(workspaceDir, rel)
            if (f.exists() && f.isFile) {
                if (ModFileBrowserEngine.createBackupForFile(workspaceDir, rel, stamp) != null) {
                    backedUp++
                }
            }
        }
        return PreflightGuardResult(
            passed = true,
            usableSpaceBytes = usable,
            requiredSpaceBytes = required,
            backedUpFilesCount = backedUp,
            messageAr = "اجتاز فحص المساحة والنسخ الاحتياطي المسبق ($backedUp ملفاً مؤمّناً)."
        )
    }

    fun diagnoseAndPlan(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        codeIssues: List<CodeIssue>,
        pzIntel: PzModIntelligenceReport,
        loadOrder: ModLoadOrderReport,
        devIntent: DeveloperIntentReport,
        settings: TranslatorSettings,
        historicalRepairOutcomes: List<RepairOutcomeEntity> = emptyList()
    ): AiCoreDiagnosisPlan {
        val entriesByFile = entries.groupBy { it.filePath }
        val issuesByFile = codeIssues.groupBy { it.filePath }
        val langProfile: PzLanguageProfile = pzIntel.languageProfile

        val filesToTranslate = mutableListOf<String>()
        val filesToRepair = mutableListOf<String>()
        val filesProtected = mutableListOf<String>()

        for (mf in files) {
            val kind = runCatching { FileKind.valueOf(mf.kind) }.getOrElse { FileAnalyzer.classifyFile(mf.relativePath) }
            val hasEntries = !entriesByFile[mf.relativePath].isNullOrEmpty()
            val hasRepairableIssue = issuesByFile[mf.relativePath].orEmpty().any { it.autoFixable }
            when {
                kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT -> filesProtected.add(mf.relativePath)
                hasRepairableIssue -> {
                    filesToRepair.add(mf.relativePath)
                    if (hasEntries) filesToTranslate.add(mf.relativePath)
                }
                hasEntries -> filesToTranslate.add(mf.relativePath)
            }
        }

        val failedSignatures = historicalRepairOutcomes
            .filter { !it.succeeded || it.causedRegression }
            .map { "${it.issueSignature}::${it.strategyName}" }
            .toSet()

        val categoryBreakdown = entries
            .groupBy { classifyTextContent(it.sourceText, it.filePath, it.keyName) }
            .mapValues { it.value.size }

        val engineCfg: EngineConfig = settings.toEngineConfig()
        val decisions = mutableListOf<AiCoreToolDecision>()

        val hasArabicShaperIssue = codeIssues.any { it.type == CodeIssueType.ARABIC_LUA_SHAPER_BUG }
        val priorityOrder = when {
            hasArabicShaperIssue ->
                "1) إصلاح ALifeArabic/التشكيل 2) إصلاح الترميز/JSON/XML 3) الترجمة السياقية 4) الجودة والتصدير"
            filesToRepair.isNotEmpty() ->
                "1) إصلاح الترميز والأكواد (${filesToRepair.size}) 2) الترجمة السياقية 3) التدقيق وZIP"
            else ->
                "1) التحليل وبناء خطة التوطين 2) الترجمة السياقية المتوازية 3) فحص الجودة والتصدير"
        }

        if (filesToRepair.isNotEmpty() || codeIssues.isNotEmpty()) {
            val syntaxCount = codeIssues.count {
                it.type == CodeIssueType.JSON_SYNTAX_ERROR ||
                    it.type == CodeIssueType.XML_SYNTAX_ERROR ||
                    it.type == CodeIssueType.LUA_SYNTAX_ERROR ||
                    it.type == CodeIssueType.UTF8_BOM_PRESENT ||
                    it.type == CodeIssueType.NON_UTF8_ENCODING ||
                    it.type == CodeIssueType.ARABIC_LUA_SHAPER_BUG
            }
            decisions.add(
                AiCoreToolDecision(
                    domainAr = "إصلاح الترميز والأكواد والتشكيل",
                    selectedToolAr = if (hasArabicShaperIssue) {
                        "ArabicLuaShaperRepairEngine + StructuredSyntaxRepairEngine + LuaCodeRepairEngine"
                    } else {
                        "StructuredSyntaxRepairEngine + LuaCodeRepairEngine"
                    },
                    reasonAr = "فحص BOM/UTF-8 وتصحيح ربط حروف العربية غير المتصلة في Lua وإصلاح JSON/XML وحل تعارضات AR/ARB مع العزل والتراجع التلقائي.",
                    targetCount = maxOf(filesToRepair.size, syntaxCount)
                )
            )
        }

        val pendingCount = entries.count {
            it.status != TranslationStatus.APPROVED.name &&
                it.status != TranslationStatus.SKIPPED.name &&
                it.translatedText.isBlank()
        }
        decisions.add(
            AiCoreToolDecision(
                domainAr = "محركات الترجمة والتقسيم السياقي",
                selectedToolAr = engineCfg.orderedActiveEngines().joinToString(" + ") { it.shortName },
                reasonAr = "توجيه ذكي حسب نوع النص (${categoryBreakdown.size} فئات) عبر ${filesToTranslate.size} ملفاً ($pendingCount نصاً متبقياً) مع تقسيم النصوص الطويلة.",
                targetCount = filesToTranslate.size
            )
        )

        decisions.add(
            AiCoreToolDecision(
                domainAr = "معيار لغة Project Zomboid",
                selectedToolAr = "بنية ${langProfile.resolvedArabicCode} + language.txt UTF-8",
                reasonAr = langProfile.detectionSummaryAr,
                targetCount = maxOf(1, langProfile.translateRoots.size)
            )
        )

        val arch = buildString {
            append(pzIntel.pzVersion.labelAr)
            if (langProfile.isMultiModArchive) append(" (متعدد المودات)")
            append(" · ترجمة: ${filesToTranslate.size}")
            append(" · إصلاح: ${filesToRepair.size}")
            append(" · محمية: ${filesProtected.size}")
            if (devIntent.protectedFunctionsOrSymbols.isNotEmpty()) {
                append(" · رموز محمية: ${devIntent.protectedFunctionsOrSymbols.size}")
            }
            if (failedSignatures.isNotEmpty()) {
                append(" · تجنب ${failedSignatures.size} استراتيجيات فاشلة سابقاً")
            }
        }

        val targetReason = if (langProfile.resolvedArabicCode == "ARB") {
            "اختير ARB لوجود بنية ARB أصلية في المود دون AR رسمي."
        } else {
            "اختير AR الرسمي لـ Project Zomboid (Build 41/42) لمنع تضارب مجلدات اللغة."
        }

        val toolsLine = decisions.joinToString(" | ") { "${it.domainAr}: ${it.selectedToolAr}" }
        val diagSummary = "$arch · أولوية التنفيذ: $priorityOrder · ${loadOrder.summaryAr}"

        return AiCoreDiagnosisPlan(
            projectArchitectureAr = arch,
            targetArabicCode = langProfile.resolvedArabicCode,
            targetArabicReasonAr = targetReason,
            filesToTranslate = filesToTranslate,
            filesToRepair = filesToRepair,
            filesProtected = filesProtected,
            protectedSymbols = devIntent.protectedFunctionsOrSymbols,
            toolDecisions = decisions,
            priorityOrderSummaryAr = priorityOrder,
            excludedFailedStrategiesCount = failedSignatures.size,
            textCategoryBreakdown = categoryBreakdown,
            diagnosisSummaryAr = diagSummary,
            selectedToolsSummaryAr = toolsLine
        )
    }

    /**
     * Executes file-isolated repairs with Room-backed RepairOutcome learning & automatic rollback on regression.
     * Excludes strategies that previously failed/regressed on the same issueSignature.
     */
    fun repairWorkspaceFilesWithIsolationAndLearning(
        projectId: String,
        workspaceDir: File,
        relativePaths: List<String>,
        resolvedArabicCode: String,
        pastOutcomes: List<RepairOutcomeEntity>
    ): IsolationRepairBatchResult {
        val codeReport = LuaCodeRepairEngine.inspectProjectCode(workspaceDir, relativePaths, resolvedArabicCode)
        val workingPaths = relativePaths.toMutableList()
        val patches = mutableListOf<CodePatchResult>()
        val outcomes = mutableListOf<RepairOutcomeEntity>()
        val rolledBackFiles = mutableListOf<String>()
        val isolatedFailures = mutableListOf<String>()
        var skippedByLearning = 0

        val blockedStrategies = pastOutcomes
            .filter { !it.succeeded && it.causedRegression }
            .map { "${it.issueSignature}::${it.strategyName}" }
            .toSet()

        val ordered = codeReport.issues
            .filter { it.autoFixable }
            .sortedWith(
                compareBy<CodeIssue> {
                    when (it.type) {
                        CodeIssueType.ARABIC_LUA_SHAPER_BUG -> 0
                        CodeIssueType.HARDCODED_UI_STRING -> 2
                        else -> 1
                    }
                }.thenByDescending { it.offsetStart }
            )

        for (issue in ordered) {
            val sig = buildIssueSignature(issue)
            val candidateStrategies = candidateStrategiesForIssue(issue).filter { strat ->
                val blocked = "$sig::$strat" in blockedStrategies
                if (blocked) skippedByLearning++
                !blocked
            }.take(MAX_REPAIR_ATTEMPTS_PER_ISSUE)

            if (candidateStrategies.isEmpty()) {
                isolatedFailures.add("${issue.filePath}: تخطي تلقائي لاستراتيجية مسببة لتراجع سابق ($sig)")
                continue
            }

            for (strategy in candidateStrategies) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
                val preBackupOk = if (issue.type != CodeIssueType.MISSING_LANGUAGE_TXT &&
                    issue.type != CodeIssueType.CONFLICTING_AR_ARB
                ) {
                    val f = File(workspaceDir, issue.filePath)
                    if (f.exists() && f.isFile) {
                        ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                    } else null
                } else null

                val attempt = runCatching {
                    val patch = LuaCodeRepairEngine.applySafeRepair(
                        workspaceDir = workspaceDir,
                        relativePaths = workingPaths,
                        issue = issue,
                        resolvedArabicCode = resolvedArabicCode
                    )
                    // Post-write real parser sanity check on disk
                    patch.createdOrModifiedFiles.forEach { touchedRel ->
                        val tf = File(workspaceDir, touchedRel)
                        if (tf.exists() && tf.isFile) {
                            val check = FileAnalyzer.validateTextContent(touchedRel, tf.readBytes())
                            if (check.isFailure) {
                                throw IllegalStateException(check.exceptionOrNull()?.message ?: "فشل التحقق بعد الكتابة")
                            }
                        }
                    }
                    patch
                }

                if (attempt.isSuccess) {
                    val patch = attempt.getOrThrow()
                    patches.add(patch)
                    patch.createdOrModifiedFiles.forEach { p -> if (p !in workingPaths) workingPaths.add(p) }
                    outcomes.add(
                        RepairOutcomeEntity(
                            projectId = projectId,
                            filePath = patch.primaryFilePath,
                            issueSignature = sig,
                            strategyName = strategy,
                            succeeded = true,
                            causedRegression = false,
                            rolledBack = false,
                            detailAr = patch.summaryAr
                        )
                    )
                    break
                } else {
                    val err = attempt.exceptionOrNull()?.message ?: "فشل غير متوقع"
                    val rolledBack = if (preBackupOk != null) {
                        ModFileBrowserEngine.restoreLatestBackup(workspaceDir, issue.filePath)
                    } else false
                    if (rolledBack) rolledBackFiles.add(issue.filePath)
                    isolatedFailures.add("${issue.filePath} [$strategy]: $err")
                    outcomes.add(
                        RepairOutcomeEntity(
                            projectId = projectId,
                            filePath = issue.filePath,
                            issueSignature = sig,
                            strategyName = strategy,
                            succeeded = false,
                            causedRegression = true,
                            rolledBack = rolledBack,
                            detailAr = err.take(240)
                        )
                    )
                }
            }
        }

        return IsolationRepairBatchResult(
            appliedPatches = patches,
            recordedOutcomes = outcomes,
            skippedByLearningCount = skippedByLearning,
            rolledBackFiles = rolledBackFiles.distinct(),
            isolatedFailureMessages = isolatedFailures
        )
    }

    internal fun buildIssueSignature(issue: CodeIssue): String =
        "${issue.type.name}:${issue.filePath.substringAfterLast('/')}"

    private fun candidateStrategiesForIssue(issue: CodeIssue): List<String> = when (issue.type) {
        CodeIssueType.ARABIC_LUA_SHAPER_BUG -> listOf("SURGICAL_ARABIC_SHAPER_PATCH")
        CodeIssueType.JSON_SYNTAX_ERROR -> listOf("MOSHI_SAFE_JSON_REPAIR")
        CodeIssueType.XML_SYNTAX_ERROR -> listOf("DOM_SAFE_XML_REPAIR")
        CodeIssueType.UTF8_BOM_PRESENT, CodeIssueType.NON_UTF8_ENCODING -> listOf("UTF8_BOM_STRIP_CONVERT")
        CodeIssueType.CONFLICTING_AR_ARB -> listOf("UNIFY_AR_ARB_TARGET")
        else -> listOf("SAFE_${issue.type.name}")
    }

    fun verifyWorkspaceAndExportedFiles(
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        repairedPaths: Set<String>,
        resolvedArabicCode: String,
        exportedZipFile: File?
    ): WorkspaceVerificationSummary {
        val entriesByFile = entries.groupBy { it.filePath }
        val codeReport = LuaCodeRepairEngine.inspectProjectCode(
            workspaceDir = workspaceDir,
            relativePaths = files.map { it.relativePath },
            resolvedArabicCode = resolvedArabicCode
        )
        val blockingIssuesByFile = codeReport.issues
            .filter {
                it.type != CodeIssueType.HARDCODED_UI_STRING &&
                    it.type != CodeIssueType.MISSING_LANGUAGE_TXT
            }
            .groupBy { it.filePath }

        val zipBytesMap: Map<String, ByteArray>? = if (exportedZipFile != null && exportedZipFile.exists() && exportedZipFile.length() > 0L) {
            runCatching {
                val map = linkedMapOf<String, ByteArray>()
                ZipFile(exportedZipFile, StandardCharsets.UTF_8).use { zf ->
                    for (ze in zf.entries().asSequence()) {
                        if (!ze.isDirectory) {
                            map[ze.name.replace('\\', '/')] = zf.getInputStream(ze).use { it.readBytes() }
                        }
                    }
                }
                map
            }.getOrNull()
        } else null

        val records = mutableListOf<FileVerificationRecord>()
        val repairableEntryUids = linkedSetOf<String>()
        var hasRepairableCodeOrArabic = false
        var unchangedCount = 0

        for (mf in files) {
            val rel = mf.relativePath.replace('\\', '/')
            val kind = runCatching { FileKind.valueOf(mf.kind) }.getOrElse { FileAnalyzer.classifyFile(rel) }
            if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) {
                unchangedCount++
                continue
            }
            if (TranslateTxtParser.isLanguageMetadataFile(rel)) {
                unchangedCount++
                continue
            }

            val fileEntries = entriesByFile[mf.relativePath].orEmpty()
            val hadStrings = fileEntries.isNotEmpty()
            val wasRepaired = mf.relativePath in repairedPaths || rel in repairedPaths
            val fileIssues = blockingIssuesByFile[rel].orEmpty() + blockingIssuesByFile[mf.relativePath].orEmpty()

            if (!hadStrings && !wasRepaired && fileIssues.isEmpty()) {
                unchangedCount++
                continue
            }

            val fileFailures = mutableListOf<String>()
            val diskFile = File(workspaceDir, mf.relativePath)

            // 10 real verification gates per processed file
            var checkExists = true
            var checkNoBom = true
            var checkUtf8Strict = true
            var checkSyntax = true
            var checkNoArabicPresentationOrBidi = true
            var checkNoArabicShaperBug = true
            var checkNoCorruptQmark = true
            var checkKeysIntact = true
            var checkPlaceholdersIntact = true
            var checkZipOk = true

            if (!diskFile.exists() || !diskFile.isFile) {
                checkExists = false
                checkSyntax = false
                fileFailures.add("الملف غير موجود في مساحة العمل")
            } else {
                val bytes = diskFile.readBytes()
                if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                    checkNoBom = false
                    hasRepairableCodeOrArabic = true
                }
                if (runCatching { FileAnalyzer.decodeUtf8Strict(bytes) }.isFailure) {
                    checkUtf8Strict = false
                    hasRepairableCodeOrArabic = true
                }
                val valRes = FileAnalyzer.validateTextContent(rel, bytes)
                if (valRes.isFailure) {
                    checkSyntax = false
                    fileFailures.add(valRes.exceptionOrNull()?.message ?: "فشل فحص الصياغة والترميز")
                    if (kind == FileKind.JSON || kind == FileKind.XML || !checkNoBom) {
                        hasRepairableCodeOrArabic = true
                    }
                } else {
                    val text = FileAnalyzer.decodeUtf8Strict(bytes)
                    if (PRESENTATION_ARABIC.containsMatchIn(text)) {
                        checkNoArabicPresentationOrBidi = false
                        hasRepairableCodeOrArabic = true
                        fileFailures.add("لا تزال توجد محارف عربية معكوسة أو مخفية (Presentation Forms/BiDi)")
                    }
                    if (kind == FileKind.LUA && ArabicLuaShaperRepairEngine.isArabicShaperFile(rel, text)) {
                        val shaperCheck = ArabicLuaShaperRepairEngine.inspectLuaArabicShaper(rel, text)
                        if (shaperCheck.findings.isNotEmpty()) {
                            checkNoArabicShaperBug = false
                            hasRepairableCodeOrArabic = true
                            fileFailures.add("خلل وصل حروف عربية غير متصلة في Lua: ${shaperCheck.findings.first()}")
                        }
                    }
                }
            }

            for (iss in fileIssues) {
                if (iss.autoFixable) hasRepairableCodeOrArabic = true
                if (iss.type == CodeIssueType.ARABIC_LUA_SHAPER_BUG) {
                    checkNoArabicShaperBug = false
                    fileFailures.add("${iss.titleAr}: ${iss.descriptionAr}")
                }
                if (iss.type == CodeIssueType.LUA_SYNTAX_ERROR ||
                    iss.type == CodeIssueType.JSON_SYNTAX_ERROR ||
                    iss.type == CodeIssueType.XML_SYNTAX_ERROR ||
                    iss.type == CodeIssueType.CORRUPT_TEXT ||
                    iss.type == CodeIssueType.UTF8_BOM_PRESENT ||
                    iss.type == CodeIssueType.NON_UTF8_ENCODING
                ) {
                    checkSyntax = false
                    fileFailures.add("${iss.titleAr}: ${iss.descriptionAr}")
                }
            }

            var allTranslated = true
            var failedEntryCount = 0
            var pendingEntryCount = 0
            for (e in fileEntries) {
                if (e.status == TranslationStatus.SKIPPED.name) continue
                val tr = e.translatedText.trim()
                if (e.status == TranslationStatus.FAILED.name || e.status == TranslationStatus.REJECTED.name) {
                    allTranslated = false
                    failedEntryCount++
                    repairableEntryUids.add(e.entryUid)
                    continue
                }
                if (tr.isBlank() || e.status == TranslationStatus.PENDING.name) {
                    allTranslated = false
                    pendingEntryCount++
                    repairableEntryUids.add(e.entryUid)
                    continue
                }
                if (e.status == TranslationStatus.NEEDS_REVIEW.name) {
                    allTranslated = false
                    pendingEntryCount++
                    repairableEntryUids.add(e.entryUid)
                }
                if (PlaceholderProtector.hasMismatch(e.sourceText, tr)) {
                    checkKeysIntact = false
                    checkPlaceholdersIntact = false
                    allTranslated = false
                    failedEntryCount++
                    repairableEntryUids.add(e.entryUid)
                }
                if (tr.contains('\uFFFD') ||
                    (CORRUPT_QMARK_RUN.containsMatchIn(tr) && !CORRUPT_QMARK_RUN.containsMatchIn(e.sourceText)) ||
                    PRESENTATION_ARABIC.containsMatchIn(tr)
                ) {
                    checkNoCorruptQmark = false
                    hasRepairableCodeOrArabic = true
                    repairableEntryUids.add(e.entryUid)
                }
            }

            if (failedEntryCount > 0) {
                fileFailures.add("توجد $failedEntryCount نصوص فاشلة أو بمتغيرات مكسورة")
            }
            if (!checkNoCorruptQmark && hadStrings) {
                fileFailures.add("ترجمة عربية بها تشويه أو علامات ???")
            }

            if (zipBytesMap != null && checkSyntax) {
                if (kind == FileKind.TRANSLATE && TranslateTxtParser.isEnglishTranslatePath(rel)) {
                    val expectedArPath = runCatching {
                        TranslateTxtParser.getArabicTranslatePath(rel, resolvedArabicCode)
                    }.getOrNull()
                    if (expectedArPath == null || expectedArPath !in zipBytesMap) {
                        if (allTranslated && hadStrings) {
                            checkZipOk = false
                            fileFailures.add("ملف $expectedArPath مفقود من أرشيف ZIP النهائي")
                        }
                    } else {
                        val zipArBytes = zipBytesMap.getValue(expectedArPath)
                        val arValid = FileAnalyzer.validateTextContent(expectedArPath, zipArBytes)
                        if (arValid.isFailure) {
                            checkZipOk = false
                            checkKeysIntact = false
                            fileFailures.add("ملف $expectedArPath داخل ZIP غير صالح: ${arValid.exceptionOrNull()?.message}")
                        } else if (diskFile.exists()) {
                            val origText = FileAnalyzer.decodeModTextWithFallback(diskFile.readBytes())
                            val zipArText = FileAnalyzer.decodeUtf8Strict(zipArBytes)
                            val (origKeys, _) = TranslateTxtParser.parseKeysWithDuplicates(origText)
                            val (zipKeys, _) = TranslateTxtParser.parseKeysWithDuplicates(zipArText)
                            val missingKeys = origKeys - zipKeys
                            if (missingKeys.isNotEmpty()) {
                                checkKeysIntact = false
                                checkZipOk = false
                                fileFailures.add("حُذفت مفاتيح (${missingKeys.take(3).joinToString(", ")}) في $expectedArPath")
                            }
                        }
                    }
                } else {
                    val zipEntryBytes = zipBytesMap[rel]
                    if (zipEntryBytes == null) {
                        checkZipOk = false
                        fileFailures.add("الملف غير موجود داخل أرشيف ZIP النهائي")
                    } else {
                        val zipVal = FileAnalyzer.validateTextContent(rel, zipEntryBytes)
                        if (zipVal.isFailure) {
                            checkZipOk = false
                            checkSyntax = false
                            fileFailures.add("فشل اختبار الملف داخل ZIP: ${zipVal.exceptionOrNull()?.message}")
                        }
                    }
                }
            }

            val gates = listOf(
                checkExists,
                checkNoBom,
                checkUtf8Strict,
                checkSyntax,
                checkNoArabicPresentationOrBidi,
                checkNoArabicShaperBug,
                checkNoCorruptQmark,
                checkKeysIntact,
                checkPlaceholdersIntact,
                checkZipOk
            )
            val passedCount = gates.count { it }

            records.add(
                FileVerificationRecord(
                    filePath = mf.relativePath,
                    kind = kind,
                    hadTranslatableStrings = hadStrings,
                    wasRepaired = wasRepaired,
                    syntaxValid = checkSyntax && checkNoArabicShaperBug,
                    keysIntact = checkKeysIntact,
                    arabicQualityClean = checkNoArabicPresentationOrBidi && checkNoCorruptQmark,
                    zipVerified = checkZipOk,
                    allEntriesTranslated = allTranslated && pendingEntryCount == 0 && failedEntryCount == 0,
                    failureReasons = fileFailures.distinct(),
                    checksPassed = passedCount,
                    checksTotal = gates.size
                )
            )
        }

        val failedRecords = records.filter {
            !it.passed || (it.hadTranslatableStrings && !it.allEntriesTranslated && it.failureReasons.isNotEmpty())
        }
        val failedPathSet = failedRecords.map { it.filePath }.toSet()

        val completedCount = records.count { rec ->
            rec.filePath !in failedPathSet &&
                rec.passed &&
                (!rec.hadTranslatableStrings || rec.allEntriesTranslated)
        }
        val remainingCount = records.count { rec ->
            rec.filePath !in failedPathSet &&
                rec.passed &&
                rec.hadTranslatableStrings &&
                !rec.allEntriesTranslated
        }

        val detailedReport = if (failedRecords.isEmpty()) {
            "اجتازت جميع الملفات المفحوصة ($completedCount) اختبار الجودة العشري (الصياغة، المفاتيح، العربية، وZIP) بدون أخطاء."
        } else {
            buildString {
                appendLine("تقرير الملفات التي فشلت أو تحتاج معالجة (${failedRecords.size}):")
                failedRecords.take(8).forEach { rec ->
                    appendLine("• ${rec.filePath} (${rec.qualityScore}%): ${rec.failureReasons.joinToString("؛ ")}")
                }
            }.trimEnd()
        }

        val perFileBreakdown = buildString {
            appendLine("تفصيل الملفات: مكتملة=$completedCount | متبقية=$remainingCount | فاشلة=${failedRecords.size} | غير معدلة/محمية=$unchangedCount")
            records.take(10).forEach { rec ->
                val stateLabel = when {
                    !rec.passed || rec.filePath in failedPathSet -> "فشل"
                    rec.hadTranslatableStrings && !rec.allEntriesTranslated -> "متبقي"
                    rec.wasRepaired -> "مُصلح"
                    else -> "مكتمل"
                }
                appendLine("· [$stateLabel · ${rec.qualityScore}%] ${rec.filePath}")
            }
        }.trimEnd()

        return WorkspaceVerificationSummary(
            records = records,
            completedVerifiedFilesCount = completedCount,
            remainingFilesCount = remainingCount,
            failedFilesCount = failedRecords.size,
            unchangedFilesCount = unchangedCount,
            failedFilePaths = failedRecords.map { it.filePath },
            repairableEntryUids = repairableEntryUids.toList(),
            hasRepairableCodeOrArabicDefects = hasRepairableCodeOrArabic,
            detailedErrorReportAr = detailedReport,
            perFileReportSummaryAr = perFileBreakdown
        )
    }
}
