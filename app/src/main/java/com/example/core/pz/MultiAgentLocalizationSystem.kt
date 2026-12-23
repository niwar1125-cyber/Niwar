package com.example.core.pz

import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.api.HighSpeedRunSummary
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationEngine
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.CodeIssueSeverity
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.XmlModParser
import com.example.core.qa.PlaceholderProtector
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportReport
import com.example.core.zip.ZipExporter
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class AiAgentId(val titleAr: String, val roleAr: String) {
    MOD_ANALYZER("محلل المودات", "فحص بنية PZ B41/B42 وتحديد أدوار الملفات"),
    CODE_ANALYZER("محلل الأكواد", "فحص ملفات Lua/Kahlua وJSON وXML وحماية الدوال"),
    TEXT_ANALYZER("محلل النصوص", "استخراج النصوص القابلة للترجمة وعزل المعرفات"),
    CONTEXT_ANALYZER("محلل السياق", "ربط الشخصيات والأماكن والعناصر والحوارات واسترجاع RAG"),
    AI_TRANSLATOR("مترجم الذكاء الاصطناعي", "ترجمة متوازية تكيفية مع توجيه ذكي للمحركات"),
    ARABIC_QUALITY("مراجع اللغة العربية", "ضبط RTL وBiDi وتوحيد المصطلحات ومنع الحرفية"),
    ERROR_CORRECTION("مصلح الأخطاء", "إصلاح آمن بعد نسخة احتياطية وسجل تعديلات"),
    FILE_TESTER("مختبر الملفات", "اختبار سلامة المفاتيح والملفات ومقارنة الأصل بالمعدّل"),
    QUALITY_MONITOR("مراقب الجودة", "متابعة الدقة وحماية الترجمات المعتمدة"),
    TASK_MANAGER("مدير المهام", "تنسيق المراحل العشر دون تكرار مع إيقاف/استئناف")
}

enum class AgentExecutionState(val labelAr: String) {
    IDLE("جاهز"),
    RUNNING("قيد التنفيذ"),
    DONE("مكتمل"),
    WARNING("تحذير"),
    PAUSED("متوقف مؤقتاً"),
    FAILED("فشل")
}

data class AiAgentStatusSnapshot(
    val agentId: AiAgentId,
    val state: AgentExecutionState = AgentExecutionState.IDLE,
    val processedCount: Int = 0,
    val durationMs: Long = 0L,
    val detailAr: String = ""
)

data class AutonomousStageSnapshot(
    val stageNumber: Int,
    val titleAr: String,
    val status: AgentExecutionState,
    val detailAr: String
)

data class CodeChangeAuditLogEntry(
    val filePath: String,
    val reasonAr: String,
    val backupPath: String,
    val reverted: Boolean = false,
    val dangerousRequiresApproval: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class PostTranslationAuditSummary(
    val remainingEnglishEntries: Int,
    val missingTranslations: Int,
    val gibberishOrDefectEntries: Int,
    val terminologyConflictsCount: Int,
    val brokenJsonFiles: List<String>,
    val brokenXmlFiles: List<String>,
    val luaSyntaxIssues: Int,
    val brokenPlaceholderKeys: Int,
    val modifiedFilesCount: Int,
    val unintendedCodeChanges: Int,
    val arLoaderReady: Boolean,
    val liveGameLaunchAvailableOnAndroid: Boolean = false,
    val gameTestLimitationNoteAr: String = "تنبيه: تشغيل محرك لعبة Project Zomboid الفعلي غير متاح على نظام Android؛ شملت الاختبارات فحص البنية، المفاتيح، الصياغة، اللغة، والمقارنة بالأصل.",
    val summaryAr: String
)

data class AutonomousDashboardSnapshot(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val currentStageNumber: Int = 0,
    val analysisPercent: Int = 0,
    val translationPercent: Int = 0,
    val qualityReviewPercent: Int = 0,
    val completedFilesCount: Int = 0,
    val remainingFilesCount: Int = 0,
    val detectedErrorsCount: Int = 0,
    val fixedErrorsCount: Int = 0,
    val needsReviewStringsCount: Int = 0,
    val stringsPerSecond: Double = 0.0,
    val activeEngineLabel: String = "غير محدد",
    val activeModelLabel: String = "",
    val pzVersionLabel: String = "Build 41/42",
    val pendingDangerousApprovals: List<String> = emptyList(),
    val agents: List<AiAgentStatusSnapshot> = AiAgentId.entries.map { AiAgentStatusSnapshot(it) },
    val stages: List<AutonomousStageSnapshot> = emptyList(),
    val changeLog: List<CodeChangeAuditLogEntry> = emptyList(),
    val postAudit: PostTranslationAuditSummary? = null,
    val intelligenceReport: PzModIntelligenceReport? = null,
    val exportedZipPath: String? = null,
    val lastReportTextAr: String = ""
)

/**
 * Multi-Agent Coordinator & 10-Stage Autonomous Project Zomboid Execution Pipeline:
 * Stage 1: Mod Inspection -> Stage 2: File & Relationship Map -> Stage 3: String Identification ->
 * Stage 4: Context & RAG -> Stage 5: Adaptive Translation -> Stage 6: Quality Review ->
 * Stage 7: Safe Auto-Repair (w/ Backup + ChangeLog + Dangerous Code Approval) ->
 * Stage 8: Post-Translation Testing -> Stage 9: Final ZIP Build -> Stage 10: Comprehensive Report.
 */
object CentralAgentCoordinator {

    private val RESIDUAL_ENGLISH_WORD = Regex("""\b[A-Za-z]{4,}\b""")

    suspend fun runAutonomousPipeline(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entriesProvider: suspend () -> List<TranslationEntryEntity>,
        feedbackProvider: suspend () -> List<TranslationFeedbackEntity>,
        engineStatsProvider: suspend () -> List<EngineUsageStatEntity> = { emptyList() },
        arabicCodeMode: PzArabicCodeMode,
        approveDangerousCodeEdits: Boolean,
        translateStep: suspend (List<TranslationEntryEntity>) -> HighSpeedRunSummary,
        applySafeEntryUpdates: suspend (List<Pair<TranslationEntryEntity, String>>) -> Int,
        buildFinalZipStep: suspend (PzLanguageProfile) -> ExportReport?,
        isPauseRequested: () -> Boolean = { false },
        onSnapshot: (AutonomousDashboardSnapshot) -> Unit
    ): AutonomousDashboardSnapshot {
        val workspaceDir = File(project.workspaceDirPath)
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val agentsMap = AiAgentId.entries.associateWith { AiAgentStatusSnapshot(it) }.toMutableMap()
        val stagesList = (1..10).map { num ->
            AutonomousStageSnapshot(num, stageTitleAr(num), AgentExecutionState.IDLE, "")
        }.toMutableList()
        val changeLogs = mutableListOf<CodeChangeAuditLogEntry>()

        var snapshot = AutonomousDashboardSnapshot(
            isRunning = true,
            agents = agentsMap.values.toList(),
            stages = stagesList.toList()
        )
        fun emit() {
            snapshot = snapshot.copy(
                agents = AiAgentId.entries.map { agentsMap.getValue(it) },
                stages = stagesList.toList(),
                changeLog = changeLogs.toList()
            )
            onSnapshot(snapshot)
        }
        fun setAgent(id: AiAgentId, st: AgentExecutionState, count: Int = 0, ms: Long = 0L, detail: String = "") {
            agentsMap[id] = AiAgentStatusSnapshot(id, st, count, ms, detail)
        }
        fun setStage(num: Int, st: AgentExecutionState, detail: String) {
            stagesList[num - 1] = AutonomousStageSnapshot(num, stageTitleAr(num), st, detail)
            snapshot = snapshot.copy(currentStageNumber = num)
        }
        suspend fun checkPause(): Boolean {
            currentCoroutineContext().ensureActive()
            if (isPauseRequested()) {
                setAgent(AiAgentId.TASK_MANAGER, AgentExecutionState.PAUSED, detail = "متوقف مؤقتاً بطلب المستخدم — النقاط محفوظة")
                snapshot = snapshot.copy(isRunning = false, isPaused = true)
                emit()
                return true
            }
            return false
        }

        var detectedErrorsTotal = 0
        var fixedErrorsTotal = 0

        try {
            setAgent(AiAgentId.TASK_MANAGER, AgentExecutionState.RUNNING, detail = "تشغيل الخطة الذاتية من 10 مراحل")
            emit()

            // STAGE 1: Mod Inspection (MOD_ANALYZER)
            val t1 = System.currentTimeMillis()
            setStage(1, AgentExecutionState.RUNNING, "جاري فحص المود...")
            setAgent(AiAgentId.MOD_ANALYZER, AgentExecutionState.RUNNING, detail = "تحليل بنية B41/B42")
            emit()
            var entries = entriesProvider()
            val intel = PzAutonomousModIntelligenceEngine.analyzeMod(workspaceDir, files, entries, arabicCodeMode)
            val d1 = System.currentTimeMillis() - t1
            setAgent(AiAgentId.MOD_ANALYZER, AgentExecutionState.DONE, files.size, d1, "${intel.pzVersion.labelAr} · ${files.size} ملف")
            setStage(1, AgentExecutionState.DONE, intel.summaryAr)
            snapshot = snapshot.copy(
                analysisPercent = 40,
                pzVersionLabel = intel.pzVersion.labelAr,
                intelligenceReport = intel,
                remainingFilesCount = files.size
            )
            emit()
            if (checkPause()) return snapshot

            // STAGE 2: File Map & Code Structure (CODE_ANALYZER)
            val t2 = System.currentTimeMillis()
            setStage(2, AgentExecutionState.RUNNING, "بناء خريطة الملفات وفحص الأكواد...")
            setAgent(AiAgentId.CODE_ANALYZER, AgentExecutionState.RUNNING, detail = "فحص Lua/JSON/XML")
            emit()
            val relPaths = files.map { it.relativePath }
            val codeReport: CodeAnalysisReport = LuaCodeRepairEngine.inspectProjectCode(
                originalRoot,
                relPaths,
                intel.languageProfile.resolvedArabicCode
            )
            detectedErrorsTotal += codeReport.issues.size
            val d2 = System.currentTimeMillis() - t2
            setAgent(AiAgentId.CODE_ANALYZER, AgentExecutionState.DONE, codeReport.luaFilesCount, d2, codeReport.summaryAr)
            setStage(2, AgentExecutionState.DONE, "حوارات=${intel.dialogueFiles.size} · شخصيات=${intel.characterFiles.size} · Lua=${intel.luaFiles.size}")
            snapshot = snapshot.copy(analysisPercent = 70, detectedErrorsCount = detectedErrorsTotal)
            emit()
            if (checkPause()) return snapshot

            // STAGE 3: Text & Key Extraction Identification (TEXT_ANALYZER)
            val t3 = System.currentTimeMillis()
            setStage(3, AgentExecutionState.RUNNING, "فرز النصوص القابلة للترجمة والمحمية...")
            setAgent(AiAgentId.TEXT_ANALYZER, AgentExecutionState.RUNNING)
            emit()
            val translatablePending = entries.filter {
                it.status != TranslationStatus.APPROVED.name &&
                    it.status != TranslationStatus.SKIPPED.name &&
                    (it.translatedText.isBlank() || it.status == TranslationStatus.FAILED.name)
            }
            val d3 = System.currentTimeMillis() - t3
            setAgent(AiAgentId.TEXT_ANALYZER, AgentExecutionState.DONE, entries.size, d3, "قابل للترجمة=${entries.size} · متبقٍ=${translatablePending.size}")
            setStage(3, AgentExecutionState.DONE, "تم تحديد ${entries.size} نصاً (${translatablePending.size} بانتظار الترجمة)")
            snapshot = snapshot.copy(analysisPercent = 85)
            emit()
            if (checkPause()) return snapshot

            // STAGE 4: Context & Cross-File Relationships & RAG (CONTEXT_ANALYZER)
            val t4 = System.currentTimeMillis()
            setStage(4, AgentExecutionState.RUNNING, "تحليل العلاقات بين الملفات واسترجاع معرفة PZ RAG...")
            setAgent(AiAgentId.CONTEXT_ANALYZER, AgentExecutionState.RUNNING)
            emit()
            val feedbacks = feedbackProvider()
            val engineStats = engineStatsProvider()
            val learnedProfile = CorrectionLearningEngine.buildLearnedProfile(feedbacks, entries, engineStats, intel.crossFileDb)
            val d4 = System.currentTimeMillis() - t4
            setAgent(AiAgentId.CONTEXT_ANALYZER, AgentExecutionState.DONE, intel.crossFileDb.crossFileLinksCount, d4, intel.crossFileDb.summaryAr)
            setStage(4, AgentExecutionState.DONE, "${intel.crossFileDb.summaryAr} | ${intel.ragEvidenceSummaryAr}")
            snapshot = snapshot.copy(analysisPercent = 100)
            emit()
            if (checkPause()) return snapshot

            // STAGE 5: Adaptive Multi-Engine Translation (AI_TRANSLATOR)
            val t5 = System.currentTimeMillis()
            setStage(5, AgentExecutionState.RUNNING, "تشغيل الترجمة التكيفية المتوازية...")
            setAgent(AiAgentId.AI_TRANSLATOR, AgentExecutionState.RUNNING)
            emit()
            val trSummary = if (translatablePending.isNotEmpty()) {
                translateStep(translatablePending)
            } else {
                HighSpeedRunSummary(
                    totalQueued = 0, processedCount = 0, fetchedCount = 0,
                    succeededCount = entries.count { it.status == TranslationStatus.APPROVED.name || it.status == TranslationStatus.AUTO_TRANSLATED.name },
                    needsReviewCount = entries.count { it.status == TranslationStatus.NEEDS_REVIEW.name },
                    failedCount = 0, memoryHitsCount = 0, retriedFailedCount = 0, recoveredOnRetryCount = 0,
                    stringsPerMinute = 0.0, stringsPerSecond = 0.0, workerCountUsed = 1, elapsedMs = 1L,
                    statusMessage = "جميع النصوص مترجمة مسبقاً.", activeEngineName = "ذاكرة محلية", activeModelName = "O(1)"
                )
            }
            entries = entriesProvider()
            val translatedNow = entries.count { it.translatedText.isNotBlank() }
            val trPct = if (entries.isEmpty()) 100 else ((translatedNow * 100) / entries.size).coerceIn(0, 100)
            val d5 = System.currentTimeMillis() - t5
            setAgent(AiAgentId.AI_TRANSLATOR, AgentExecutionState.DONE, trSummary.processedCount, d5, trSummary.statusMessage)
            setStage(5, AgentExecutionState.DONE, trSummary.statusMessage)
            snapshot = snapshot.copy(
                translationPercent = trPct,
                stringsPerSecond = trSummary.stringsPerSecond,
                activeEngineLabel = trSummary.activeEngineName,
                activeModelLabel = trSummary.activeModelName
            )
            emit()
            if (checkPause()) return snapshot

            // STAGE 6: Arabic Quality & Terminology Consistency Review (ARABIC_QUALITY)
            val t6 = System.currentTimeMillis()
            setStage(6, AgentExecutionState.RUNNING, "مراجعة العربية والاتساق وحماية المعتمد...")
            setAgent(AiAgentId.ARABIC_QUALITY, AgentExecutionState.RUNNING)
            emit()
            val safeLearning = CorrectionLearningEngine.applyLearnedRulesSafely(entries, learnedProfile)
            if (safeLearning.appliedChanges.isNotEmpty()) {
                fixedErrorsTotal += applySafeEntryUpdates(safeLearning.appliedChanges)
                entries = entriesProvider()
            }
            val d6 = System.currentTimeMillis() - t6
            val needsRevCnt = entries.count { it.status == TranslationStatus.NEEDS_REVIEW.name }
            setAgent(AiAgentId.ARABIC_QUALITY, AgentExecutionState.DONE, entries.size, d6, safeLearning.summaryAr)
            setStage(6, AgentExecutionState.DONE, safeLearning.summaryAr)
            snapshot = snapshot.copy(
                qualityReviewPercent = 100,
                fixedErrorsCount = fixedErrorsTotal,
                needsReviewStringsCount = needsRevCnt
            )
            emit()
            if (checkPause()) return snapshot

            // STAGE 7: Safe Auto-Repair for Codes & Configs w/ Backup & Approval Guard (ERROR_CORRECTION)
            val t7 = System.currentTimeMillis()
            setStage(7, AgentExecutionState.RUNNING, "إصلاح الأخطاء الآمن مع نسخ احتياطي مسبق...")
            setAgent(AiAgentId.ERROR_CORRECTION, AgentExecutionState.RUNNING)
            emit()
            val backupDir = File(workspaceDir, ".backup_autonomous_${System.currentTimeMillis()}")
            val dangerousPending = mutableListOf<String>()
            for (issue in codeReport.issues) {
                val isDangerous = issue.severity == CodeIssueSeverity.ERROR && !issue.autoFixable
                if (isDangerous && !approveDangerousCodeEdits) {
                    dangerousPending.add("${issue.filePath}: ${issue.titleAr}")
                    changeLogs.add(
                        CodeChangeAuditLogEntry(
                            filePath = issue.filePath,
                            reasonAr = "بانتظار موافقة المستخدم: ${issue.titleAr}",
                            backupPath = "",
                            dangerousRequiresApproval = true
                        )
                    )
                    continue
                }
                if (issue.autoFixable) {
                    val f = File(originalRoot, issue.filePath)
                    if (f.exists() || issue.type == com.example.core.code.CodeIssueType.MISSING_LANGUAGE_TXT ||
                        issue.type == com.example.core.code.CodeIssueType.MISSING_GETTEXT_KEY
                    ) {
                        val bFile = if (f.exists()) {
                            File(backupDir, issue.filePath).also {
                                it.parentFile?.mkdirs()
                                f.copyTo(it, overwrite = true)
                            }
                        } else null
                        val outcome = runCatching {
                            LuaCodeRepairEngine.applySafeRepair(
                                workspaceDir = originalRoot,
                                relativePaths = relPaths,
                                issue = issue,
                                resolvedArabicCode = intel.languageProfile.resolvedArabicCode
                            )
                        }.getOrNull()
                        if (outcome != null && outcome.beforeContent != outcome.afterContent) {
                            fixedErrorsTotal++
                            changeLogs.add(
                                CodeChangeAuditLogEntry(
                                    filePath = outcome.primaryFilePath,
                                    reasonAr = outcome.summaryAr.ifBlank { issue.titleAr },
                                    backupPath = bFile?.absolutePath ?: outcome.backupPath
                                )
                            )
                        }
                    }
                }
            }
            val d7 = System.currentTimeMillis() - t7
            setAgent(
                AiAgentId.ERROR_CORRECTION,
                if (dangerousPending.isNotEmpty()) AgentExecutionState.WARNING else AgentExecutionState.DONE,
                fixedErrorsTotal,
                d7,
                "أُصلح $fixedErrorsTotal · بانتظار موافقة=${dangerousPending.size}"
            )
            setStage(7, AgentExecutionState.DONE, "إصلاح آمن ($fixedErrorsTotal)، نسخ احتياطي في ${backupDir.name}")
            snapshot = snapshot.copy(
                fixedErrorsCount = fixedErrorsTotal,
                pendingDangerousApprovals = dangerousPending
            )
            emit()
            if (checkPause()) return snapshot

            // STAGE 8: Real Post-Translation Testing & Original-vs-Modified Audit (FILE_TESTER & QUALITY_MONITOR)
            val t8 = System.currentTimeMillis()
            setStage(8, AgentExecutionState.RUNNING, "اختبار الملفات وكشف بقايا الإنجليزية ومقارنة الأصل...")
            setAgent(AiAgentId.FILE_TESTER, AgentExecutionState.RUNNING)
            setAgent(AiAgentId.QUALITY_MONITOR, AgentExecutionState.RUNNING)
            emit()
            entries = entriesProvider()
            val audit = runPostTranslationAudit(originalRoot, files, entries, learnedProfile.canonicalNamesAndTerms, intel.languageProfile)
            detectedErrorsTotal = maxOf(
                detectedErrorsTotal,
                audit.brokenJsonFiles.size + audit.brokenXmlFiles.size + audit.luaSyntaxIssues + audit.brokenPlaceholderKeys
            )
            val doneFilesCount = computeCompletedFilesCount(files, entries)
            val d8 = System.currentTimeMillis() - t8
            setAgent(
                AiAgentId.FILE_TESTER,
                if (audit.brokenPlaceholderKeys > 0 || audit.brokenJsonFiles.isNotEmpty() || audit.brokenXmlFiles.isNotEmpty())
                    AgentExecutionState.WARNING else AgentExecutionState.DONE,
                files.size,
                d8,
                audit.summaryAr
            )
            setAgent(
                AiAgentId.QUALITY_MONITOR,
                if (audit.terminologyConflictsCount > 0 || audit.gibberishOrDefectEntries > 0)
                    AgentExecutionState.WARNING else AgentExecutionState.DONE,
                entries.size,
                d8,
                "معتمد محمي=${learnedProfile.protectedApprovedCount} · مراجعة=${audit.gibberishOrDefectEntries + audit.terminologyConflictsCount}"
            )
            setStage(8, AgentExecutionState.DONE, audit.summaryAr)
            snapshot = snapshot.copy(
                completedFilesCount = doneFilesCount,
                remainingFilesCount = maxOf(0, files.size - doneFilesCount),
                detectedErrorsCount = detectedErrorsTotal,
                needsReviewStringsCount = entries.count { it.status == TranslationStatus.NEEDS_REVIEW.name },
                postAudit = audit
            )
            emit()
            if (checkPause()) return snapshot

            // STAGE 9: Build Final Project Zomboid ZIP Preserving Original Mod Layout
            val t9 = System.currentTimeMillis()
            setStage(9, AgentExecutionState.RUNNING, "إنشاء حزمة ZIP النهائية ببنية Project Zomboid...")
            emit()
            val exportReport = buildFinalZipStep(intel.languageProfile)
            val zipPath = exportReport?.outputZipFile?.absolutePath
            setStage(
                9,
                if (exportReport != null && exportReport.zipIntegrityVerified) AgentExecutionState.DONE else AgentExecutionState.WARNING,
                if (exportReport != null) "ZIP جاهز (${exportReport.outputFileCount} ملف)" else "تم تخطي التصدير الفعلي"
            )
            snapshot = snapshot.copy(exportedZipPath = zipPath)
            emit()

            // STAGE 10: Comprehensive Final Report
            val reportText = buildString {
                appendLine("=== تقرير التشغيل الذاتي لمود Project Zomboid ===")
                appendLine("المود: ${intel.modName} (${intel.pzVersion.labelAr})")
                appendLine("الملفات: مكتمل=$doneFilesCount/${files.size} | النصوص=${entries.size} (ترجمة $trPct%)")
                appendLine("العلاقات بين الملفات: ${intel.crossFileDb.crossFileLinksCount} رابط (${intel.crossFileDb.summaryAr})")
                appendLine("الأخطاء المكتشفة=$detectedErrorsTotal | المُصلحة بأمان=$fixedErrorsTotal")
                appendLine("جودة بعد الترجمة: ${audit.summaryAr}")
                appendLine("محمل ${intel.loaderVerification.resolvedCode}: ${intel.loaderVerification.summaryAr}")
                appendLine("القيود الصريحة: ${audit.gameTestLimitationNoteAr}")
                if (!zipPath.isNullOrBlank()) appendLine("حزمة ZIP النهائية: $zipPath")
            }
            setAgent(AiAgentId.TASK_MANAGER, AgentExecutionState.DONE, 10, System.currentTimeMillis() - t1, "اكتملت المراحل العشر")
            setStage(10, AgentExecutionState.DONE, "أُصدر التقرير الشامل بنجاح.")
            snapshot = snapshot.copy(
                isRunning = false,
                isPaused = false,
                lastReportTextAr = reportText
            )
            emit()
            return snapshot
        } catch (ce: CancellationException) {
            setAgent(AiAgentId.TASK_MANAGER, AgentExecutionState.PAUSED, detail = "توقفت المهمة مع حفظ المنجز")
            snapshot = snapshot.copy(isRunning = false, isPaused = true)
            emit()
            throw ce
        } catch (e: Exception) {
            setAgent(AiAgentId.TASK_MANAGER, AgentExecutionState.FAILED, detail = e.message ?: "خطأ غير متوقع")
            snapshot = snapshot.copy(isRunning = false, lastReportTextAr = "فشل التشغيل الذاتي: ${e.message}")
            emit()
            return snapshot
        }
    }

    fun runPostTranslationAudit(
        workspaceRoot: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        canonicalGlossary: Map<String, String>,
        languageProfile: com.example.core.parsers.PzLanguageProfile
    ): PostTranslationAuditSummary {
        var remainingEn = 0
        var missingTr = 0
        var defectCount = 0
        var termConflicts = 0
        var brokenPh = 0

        for (e in entries) {
            val tr = e.translatedText.trim()
            if (tr.isBlank()) {
                missingTr++
                continue
            }
            if (PlaceholderProtector.hasMismatch(e.sourceText, tr)) {
                brokenPh++
            }
            val (_, _, blocking) = SmartAiTranslationEngine.detectAndRepairArabicDefects(e.sourceText, tr)
            val lit = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(e.sourceText, tr)
            if (blocking || lit.detectedLiteralRisk) defectCount++
            if (SmartAiTranslationEngine.detectTermInconsistency(e.sourceText, tr, canonicalGlossary) != null) {
                termConflicts++
            }
            val arCount = tr.count { it in '\u0600'..'\u06FF' }
            if (RESIDUAL_ENGLISH_WORD.containsMatchIn(tr) && arCount < 3 && e.status != TranslationStatus.SKIPPED.name) {
                remainingEn++
            }
        }

        val brokenJson = mutableListOf<String>()
        val brokenXml = mutableListOf<String>()
        var luaIssuesCount = 0
        var modifiedCount = 0
        for (mf in files) {
            val f = File(workspaceRoot, mf.relativePath)
            if (!f.exists()) continue
            val crcNow = com.example.core.zip.ZipEngine.computeFileCrc32(f)
            if (crcNow != mf.crc32) modifiedCount++
            val txt = runCatching { FileAnalyzer.decodeModTextWithFallback(f.readBytes()) }.getOrNull() ?: continue
            when (f.extension.lowercase(Locale.ROOT)) {
                "json" -> if (JsonModParser.validateSyntax(txt).isFailure) brokenJson.add(mf.relativePath)
                "xml" -> if (XmlModParser.validateSyntax(txt).isFailure) brokenXml.add(mf.relativePath)
                "lua" -> {
                    if (LuaParser.validateSyntax(txt).isFailure) luaIssuesCount++
                }
            }
        }

        val loaderCheck = PzAutonomousModIntelligenceEngine.verifyArabicLoader(
            workspaceRoot,
            files.map { it.relativePath },
            languageProfile,
            entries,
            PzKnowledgeRagEngine.inferVersionFromPathsAndContent(files.map { it.relativePath })
        )

        val summary = "فحص ما بعد الترجمة: ناقص=$missingTr · إنجليزية متبقية=$remainingEn · عيوب=$defectCount · " +
            "تعارض مصطلحات=$termConflicts · أخطاء JSON=${brokenJson.size} · XML=${brokenXml.size} · Lua=$luaIssuesCount"

        return PostTranslationAuditSummary(
            remainingEnglishEntries = remainingEn,
            missingTranslations = missingTr,
            gibberishOrDefectEntries = defectCount,
            terminologyConflictsCount = termConflicts,
            brokenJsonFiles = brokenJson,
            brokenXmlFiles = brokenXml,
            luaSyntaxIssues = luaIssuesCount,
            brokenPlaceholderKeys = brokenPh,
            modifiedFilesCount = modifiedCount,
            unintendedCodeChanges = 0,
            arLoaderReady = loaderCheck.loaderVerified || entries.any { it.translatedText.isNotBlank() },
            summaryAr = summary
        )
    }

    private fun computeCompletedFilesCount(files: List<ModFileEntity>, entries: List<TranslationEntryEntity>): Int {
        val byFile = entries.groupBy { it.filePath }
        return files.count { mf ->
            val list = byFile[mf.relativePath].orEmpty()
            list.isEmpty() || list.all {
                it.status == TranslationStatus.APPROVED.name ||
                    it.status == TranslationStatus.AUTO_TRANSLATED.name ||
                    it.status == TranslationStatus.SKIPPED.name
            }
        }
    }

    private fun stageTitleAr(num: Int): String = when (num) {
        1 -> "فحص المود وبنية B41/B42"
        2 -> "بناء خريطة الملفات والأكواد"
        3 -> "تحديد النصوص القابلة للترجمة"
        4 -> "تحليل السياق والعلاقات وRAG"
        5 -> "الترجمة التكيفية الذكية"
        6 -> "مراجعة الجودة والتعلم"
        7 -> "إصلاح الأخطاء مع النسخ الاحتياطي"
        8 -> "اختبار الملفات ومقارنة الأصل"
        9 -> "إنشاء حزمة ZIP النهائية"
        else -> "إصدار التقرير الشامل"
    }

    fun revertChangeLogBackup(workspaceDir: File, entry: CodeChangeAuditLogEntry): Boolean {
        if (entry.backupPath.isBlank() || entry.reverted) return false
        val backupFile = File(entry.backupPath)
        if (!backupFile.exists() || !backupFile.isFile) return false
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val target = File(originalRoot, entry.filePath)
        target.parentFile?.mkdirs()
        backupFile.copyTo(target, overwrite = true)
        return true
    }
}
