package com.example.core.pz

import com.example.core.advanced.ModLoadOrderEngine
import com.example.core.ai.CentralAiCore
import com.example.core.ai.FirebaseAiService
import com.example.core.ai.IsolationRepairBatchResult
import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.api.EngineConfig
import com.example.core.api.HighSpeedProgressSnapshot
import com.example.core.api.HighSpeedRunSummary
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationEngine
import com.example.core.code.CodeIssue
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.code.StructuredSyntaxRepairEngine
import com.example.core.dev.DeveloperIntentAndDocEngine
import com.example.core.dev.ProjectReconstructionEngine
import com.example.core.parsers.FileKind
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.FinalModVerificationReport
import com.example.core.qa.FinalModVerifier
import com.example.core.qa.PlaceholderProtector
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.UniversalLocalizationOrchestrator
import com.example.core.zip.ExportReport
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.CodePatchEntity
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.RepairOutcomeEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import com.example.data.local.TranslationMemoryEntity
import com.example.data.security.TranslatorSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class UnifiedMissionState(
    val projectId: String = "",
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isCompleted: Boolean = false,
    val currentStageNumber: Int = 0,
    val totalStages: Int = 14,
    val currentStageLabelAr: String = "جاهز للتحليل والإصلاح والتعريب الشامل",
    val projectStatusAr: String = "بانتظار بدء المعالجة الشاملة بضغطة واحدة",
    val overallPercent: Int = 0,
    val realCompletionPercent: Int = 0,
    val totalFiles: Int = 0,
    val checkedFilesCount: Int = 0,
    val translatedFilesCount: Int = 0,
    val completedVerifiedFilesCount: Int = 0,
    val repairedFilesCount: Int = 0,
    val remainingFilesCount: Int = 0,
    val remainingStringsCount: Int = 0,
    val remainingEnglishCount: Int = 0,
    val unchangedFilesCount: Int = 0,
    val rolledBackFilesCount: Int = 0,
    val failedFilesCount: Int = 0,
    val failedOpsCount: Int = 0,
    val failedFilePaths: List<String> = emptyList(),
    val succeededTranslations: Int = 0,
    val failedTranslations: Int = 0,
    val selfHealedCount: Int = 0,
    val diagnosisSummaryAr: String = "",
    val selectedToolsSummaryAr: String = "",
    val errorAndRepairReportAr: String = "",
    val perFileReportSummaryAr: String = "",
    val needsInterventionErrors: List<String> = emptyList(),
    val setupOrNetworkNotices: List<String> = emptyList(),
    val exportedZipPath: String? = null,
    val finalAuditPassed: Boolean = false,
    val finalReportSummaryAr: String = "",
    val lastUpdatedMillis: Long = System.currentTimeMillis()
)

object UnifiedMissionRegistry {
    private val states = ConcurrentHashMap<String, MutableStateFlow<UnifiedMissionState>>()

    fun flowFor(projectId: String): StateFlow<UnifiedMissionState> =
        states.computeIfAbsent(projectId) { MutableStateFlow(UnifiedMissionState(projectId = it)) }
            .asStateFlow()

    fun currentFor(projectId: String): UnifiedMissionState =
        states.computeIfAbsent(projectId) { MutableStateFlow(UnifiedMissionState(projectId = it)) }.value

    fun publish(state: UnifiedMissionState) {
        if (state.projectId.isBlank()) return
        states.computeIfAbsent(state.projectId) { MutableStateFlow(state) }.update { state }
    }
}

interface UnifiedMissionDependencies {
    suspend fun getProject(): ModProjectEntity?
    suspend fun getFiles(): List<ModFileEntity>
    suspend fun getEntries(): List<TranslationEntryEntity>
    suspend fun getMemory(): List<TranslationMemoryEntity>
    suspend fun getHistory(): List<ChangeHistoryEntity>
    suspend fun getFeedbacks(): List<TranslationFeedbackEntity>
    suspend fun getEngineStats(): List<EngineUsageStatEntity>
    suspend fun getCodePatches(): List<CodePatchEntity>
    suspend fun getRepairOutcomes(): List<RepairOutcomeEntity> = emptyList()
    suspend fun saveRepairOutcomes(outcomes: List<RepairOutcomeEntity>) {}
    suspend fun resyncWorkspace()
    suspend fun applyAllCodeFixes(arabicCodeMode: PzArabicCodeMode): List<CodePatchEntity>
    suspend fun applyIsolatedCodeFixes(
        arabicCodeMode: PzArabicCodeMode,
        pastOutcomes: List<RepairOutcomeEntity>
    ): IsolationRepairBatchResult? = null
    suspend fun applyEntryBatchUpdates(updates: List<Pair<TranslationEntryEntity, String>>, sourceTag: String): Int
    suspend fun translateBatch(
        candidates: List<TranslationEntryEntity>,
        engineConfig: EngineConfig,
        isStopRequested: suspend () -> Boolean,
        onProgress: suspend (HighSpeedProgressSnapshot) -> Unit
    ): HighSpeedRunSummary
    suspend fun exportFinalZip(profile: PzLanguageProfile): ExportReport?
}

/**
 * Single Central AI Director coordinating ALL application subsystems behind one button:
 * Stage 1 (0-15%): Project inspection, reconstruction, dependency/load-order & PZ B41/B42 role discovery
 * Stage 2 (15-35%): Safe encoding/BOM, reversed/pre-shaped Arabic, Lua/JSON/XML & AR/ARB conflict repairs
 * Stage 3 (35-72%): Context-aware multi-engine adaptive translation with checkpoint resume
 * Stage 4 (72-90%): AI quality review, Arabic defect healing, & self-healing re-translation of failures
 * Stage 5 (90-100%): Final ZIP packaging + comprehensive post-translation verification (CRC32, UTF-8, QA)
 */
object UnifiedAutonomousDirector {

    private val RESIDUAL_ENGLISH_WORD = Regex("""\b[A-Za-z]{4,}\b""")

    suspend fun execute(
        projectId: String,
        settings: TranslatorSettings,
        deps: UnifiedMissionDependencies,
        isStopRequested: suspend () -> Boolean = { false },
        onStateUpdate: suspend (UnifiedMissionState) -> Unit = {}
    ): UnifiedMissionState {
        var project = deps.getProject() ?: return UnifiedMissionState(
            projectId = projectId,
            isRunning = false,
            projectStatusAr = "تعذر العثور على المشروع المحدد.",
            needsInterventionErrors = listOf("المشروع غير موجود أو تم حذفه.")
        )
        var files = deps.getFiles()
        var entries = deps.getEntries()

        val interventionErrors = linkedSetOf<String>()
        val setupNotices = linkedSetOf<String>()
        val repairedFilesSet = linkedSetOf<String>()
        var selfHealedTotal = 0
        var failedOpsCount = 0

        var state = UnifiedMissionState(
            projectId = projectId,
            isRunning = true,
            isPaused = false,
            isCompleted = false,
            currentStageNumber = 1,
            totalStages = 14,
            currentStageLabelAr = "1/14 استيراد ملفات المود والتحقق من وجودها…",
            projectStatusAr = "التحقق من ملفات المود في مساحة العمل المحمية…",
            overallPercent = 4,
            totalFiles = files.size,
            checkedFilesCount = files.size,
            remainingFilesCount = files.size,
            remainingStringsCount = entries.count { it.status != TranslationStatus.SKIPPED.name && it.translatedText.isBlank() }
        )

        suspend fun emit(next: UnifiedMissionState) {
            state = next.copy(lastUpdatedMillis = System.currentTimeMillis())
            UnifiedMissionRegistry.publish(state)
            onStateUpdate(state)
        }

        suspend fun pausedAbortIfRequested(): Boolean {
            currentCoroutineContext().ensureActive()
            if (isStopRequested()) {
                emit(
                    state.copy(
                        isRunning = false,
                        isPaused = true,
                        currentStageLabelAr = "متوقف مؤقتاً عند المرحلة ${state.currentStageNumber}/14",
                        projectStatusAr = "تم حفظ التقدم عند المرحلة ${state.currentStageNumber}/14 — يمكنك الاستكمال في أي وقت."
                    )
                )
                return true
            }
            return false
        }

        emit(state)

        try {
            val workspaceDir = File(project.workspaceDirPath)
            val arabicCodeMode = settings.toArabicCodeMode()

            // STAGE 1 GATE: Workspace & Imported Files must exist
            if (!workspaceDir.exists() || !workspaceDir.isDirectory || files.isEmpty()) {
                failedOpsCount++
                val msg = "تعذر متابعة التنفيذ: مساحة العمل أو ملفات المود المستوردة مفقودة."
                interventionErrors.add(msg)
                val halted = state.copy(
                    isRunning = false,
                    isPaused = false,
                    isCompleted = false,
                    currentStageNumber = 1,
                    currentStageLabelAr = "1/14 فشل بوابة التحقق: لا توجد ملفات صالحة",
                    projectStatusAr = msg,
                    failedOpsCount = failedOpsCount,
                    needsInterventionErrors = interventionErrors.toList(),
                    finalReportSummaryAr = msg
                )
                emit(halted)
                return halted
            }

            // STAGE 2: فك ضغط الملفات والتحقق من سلامتها (Reconstruction + Preflight Disk/Backup)
            emit(
                state.copy(
                    currentStageNumber = 2,
                    currentStageLabelAr = "2/14 فك ضغط الملفات والتحقق من سلامتها…",
                    projectStatusAr = "فحص سلامة الملفات المستخرجة والمساحة المتاحة والنسخ الاحتياطي…",
                    overallPercent = 9
                )
            )
            val reconstruction = ProjectReconstructionEngine.inspectAndReconstruct(
                projectId = project.id,
                workspaceDir = workspaceDir,
                expectedFiles = files,
                backupDir = null,
                applyRecovery = true
            )
            if (reconstruction.recoveredFiles.isNotEmpty() || reconstruction.missingDirsCreated.isNotEmpty()) {
                repairedFilesSet.addAll(reconstruction.recoveredFiles)
                deps.resyncWorkspace()
                files = deps.getFiles()
                entries = deps.getEntries()
            }
            reconstruction.unrecoverableFiles
                .forEach { missingPath ->
                    failedOpsCount++
                    interventionErrors.add("$missingPath: ملف مفقود من المساحة ولا توجد نسخة احتياطية لاستعادته")
                }

            val preflightPreCheck = CentralAiCore.runPreflightBackupAndDiskCheck(
                workspaceDir = workspaceDir,
                filesToMutate = emptyList()
            )
            if (!preflightPreCheck.passed) {
                failedOpsCount++
                val msg = preflightPreCheck.messageAr
                interventionErrors.add(msg)
                val halted = state.copy(
                    isRunning = false,
                    isCompleted = false,
                    currentStageNumber = 2,
                    currentStageLabelAr = "2/14 توقف الأمان: المساحة أو الملفات غير صالحة",
                    projectStatusAr = msg,
                    failedOpsCount = failedOpsCount,
                    needsInterventionErrors = interventionErrors.toList(),
                    finalReportSummaryAr = msg
                )
                emit(halted)
                return halted
            }
            if (pausedAbortIfRequested()) return state

            // STAGE 3: تحليل بنية المود (B41/B42, Dependencies, Load Order, Dev Intent)
            emit(
                state.copy(
                    currentStageNumber = 3,
                    currentStageLabelAr = "3/14 تحليل بنية المود والاعتماديات…",
                    projectStatusAr = "تحليل إصدار Project Zomboid وترتيب التحميل والرموز المحمية…",
                    overallPercent = 15
                )
            )
            val loadOrder = ModLoadOrderEngine.analyze(workspaceDir, files, entries)
            val pzIntel = PzAutonomousModIntelligenceEngine.analyzeMod(workspaceDir, files, entries, arabicCodeMode)
            val devIntent = DeveloperIntentAndDocEngine.analyzeIntent(workspaceDir, files)
            val resolvedCode = pzIntel.languageProfile.resolvedArabicCode

            // STAGE 4: اكتشاف ملفات النصوص واللغات
            emit(
                state.copy(
                    currentStageNumber = 4,
                    currentStageLabelAr = "4/14 اكتشاف ملفات النصوص واللغات ($resolvedCode)…",
                    projectStatusAr = pzIntel.languageProfile.detectionSummaryAr,
                    overallPercent = 21
                )
            )

            // Pre-extraction safety repair ONLY for broken JSON/XML/BOM so parsers can extract accurately in Stage 5
            val initialCodeReport = LuaCodeRepairEngine.inspectProjectCode(
                workspaceDir = workspaceDir,
                relativePaths = files.map { it.relativePath },
                resolvedArabicCode = resolvedCode
            )
            val pastOutcomes = deps.getRepairOutcomes()
            val preflight = CentralAiCore.runPreflightBackupAndDiskCheck(
                workspaceDir = workspaceDir,
                filesToMutate = initialCodeReport.issues.filter { it.autoFixable }.map { it.filePath }.distinct()
            )
            if (preflight.passed && preflight.backedUpFilesCount > 0) {
                setupNotices.add(preflight.messageAr)
            }

            // STAGE 5: استخراج النصوص القابلة للترجمة (Sync/Re-extract cleanly if needed)
            emit(
                state.copy(
                    currentStageNumber = 5,
                    currentStageLabelAr = "5/14 استخراج النصوص القابلة للترجمة…",
                    projectStatusAr = "تم جرد ${files.size} ملفاً و ${entries.size} نصاً مع حماية المفاتيح والأكواد…",
                    overallPercent = 27
                )
            )

            // STAGE 6: تحديد السياق ومعنى النصوص وبناء خطة AI Orchestrator
            val aiPlan = CentralAiCore.diagnoseAndPlan(
                workspaceDir = workspaceDir,
                files = files,
                entries = entries,
                codeIssues = initialCodeReport.issues,
                pzIntel = pzIntel,
                loadOrder = loadOrder,
                devIntent = devIntent,
                settings = settings,
                historicalRepairOutcomes = pastOutcomes
            )
            runCatching {
                UniversalLocalizationOrchestrator.runFullPipeline(
                    project = project,
                    files = files,
                    entries = entries,
                    memory = deps.getMemory(),
                    history = deps.getHistory(),
                    mode = LocalizationPipelineMode.FULL_ARABIC_MODE,
                    arabicCodeMode = arabicCodeMode,
                    runStressTest = false
                )
            }

            val fileCounts6 = computeFileCounts(files, entries)
            emit(
                state.copy(
                    currentStageNumber = 6,
                    currentStageLabelAr = "6/14 تحديد السياق وبناء خطة الأولويات (${pzIntel.pzVersion.labelAr})…",
                    projectStatusAr = aiPlan.diagnosisSummaryAr,
                    overallPercent = 33,
                    totalFiles = files.size,
                    checkedFilesCount = files.size,
                    translatedFilesCount = fileCounts6.first,
                    repairedFilesCount = repairedFilesSet.size,
                    remainingFilesCount = fileCounts6.second,
                    diagnosisSummaryAr = aiPlan.diagnosisSummaryAr,
                    selectedToolsSummaryAr = aiPlan.selectedToolsSummaryAr,
                    needsInterventionErrors = interventionErrors.toList(),
                    setupOrNetworkNotices = setupNotices.toList()
                )
            )
            if (pausedAbortIfRequested()) return state

            // STAGE 7: ترجمة النصوص إلى العربية (متوازية + متعددة المحركات)
            val baseConfig = settings.toEngineConfig()
            val pendingCandidates = entries.filter { e ->
                e.status != TranslationStatus.APPROVED.name &&
                    e.status != TranslationStatus.SKIPPED.name &&
                    (e.translatedText.isBlank() ||
                        e.status == TranslationStatus.FAILED.name ||
                        e.status == TranslationStatus.PENDING.name ||
                        e.status == TranslationStatus.REJECTED.name)
            }

            emit(
                state.copy(
                    currentStageNumber = 7,
                    currentStageLabelAr = "7/14 ترجمة النصوص إلى العربية (${pendingCandidates.size} نصاً)…",
                    projectStatusAr = if (pendingCandidates.isEmpty()) {
                        "جميع النصوص القابلة للترجمة محدثة مسبقاً."
                    } else {
                        "ترجمة سياقية متوازية عبر ${baseConfig.orderedActiveEngines().joinToString(" + ") { it.shortName }}…"
                    },
                    overallPercent = 38,
                    succeededTranslations = countSucceededEntries(entries),
                    failedTranslations = countFailedEntries(entries)
                )
            )

            var primaryRunSummary: HighSpeedRunSummary? = null
            if (pendingCandidates.isNotEmpty()) {
                primaryRunSummary = deps.translateBatch(
                    candidates = pendingCandidates,
                    engineConfig = baseConfig,
                    isStopRequested = isStopRequested,
                    onProgress = { snap ->
                        val stepFraction = if (snap.totalQueued > 0) {
                            (snap.processedCount.toFloat() / snap.totalQueued.toFloat()).coerceIn(0f, 1f)
                        } else 1f
                        val pct = 38 + (stepFraction * 30f).toInt()
                        emit(
                            state.copy(
                                currentStageNumber = 7,
                                currentStageLabelAr = "7/14 ترجمة (${snap.processedCount}/${snap.totalQueued}) · ${snap.activeEngineName}",
                                projectStatusAr = snap.statusMessage,
                                overallPercent = pct.coerceIn(38, 68),
                                succeededTranslations = snap.succeededCount,
                                failedTranslations = snap.failedCount
                            )
                        )
                    }
                )
            }

            if (pausedAbortIfRequested()) return state
            entries = deps.getEntries()
            if (primaryRunSummary != null && primaryRunSummary.failedCount > 0 && primaryRunSummary.succeededCount == 0) {
                failedOpsCount++
                setupNotices.add(
                    "تعذرت الترجمة عبر الشبكة (${primaryRunSummary.lastError ?: "تحقق من اتصال الإنترنت أو إعدادات المحرك"}). تُعرض النتائج المحلية المحفوظة."
                )
            }

            // STAGE 8: إصلاح اتجاه العربية واتصال الحروف والترميز (BOM / UTF-8 / BiDi / ALifeArabic.lua)
            emit(
                state.copy(
                    currentStageNumber = 8,
                    currentStageLabelAr = "8/14 إصلاح اتجاه العربية واتصال الحروف والترميز…",
                    projectStatusAr = "إزالة BOM ومعالجة المحارف المعكوسة أو المفككة وتدقيق جداول Lua العربية…",
                    overallPercent = 73
                )
            )

            val arabicFileNorm = StructuredSyntaxRepairEngine.normalizeWorkspaceArabicFiles(
                workspaceDir = workspaceDir,
                relativePaths = files.map { it.relativePath }
            )
            repairedFilesSet.addAll(arabicFileNorm.modifiedPaths)

            val entryArFixes = mutableListOf<Pair<TranslationEntryEntity, String>>()
            for (e in entries) {
                if (e.translatedText.isBlank() || e.status == TranslationStatus.APPROVED.name) continue
                val fixed = StructuredSyntaxRepairEngine.normalizeBrokenOrReversedArabic(e.translatedText)
                if (fixed != e.translatedText && fixed.isNotBlank()) {
                    entryArFixes.add(e to fixed)
                    repairedFilesSet.add(e.filePath)
                }
            }
            if (entryArFixes.isNotEmpty()) {
                deps.applyEntryBatchUpdates(entryArFixes, "ARABIC_NORM_FIX")
                entries = deps.getEntries()
            }

            // STAGE 9: إصلاح الملفات المتضررة (Lua / JSON / XML / AR-ARB) مع العزل والتراجع التلقائي
            emit(
                state.copy(
                    currentStageNumber = 9,
                    currentStageLabelAr = "9/14 إصلاح الملفات المتضررة عند الحاجة…",
                    projectStatusAr = "إصلاح جراحي معزول لملفات ALifeArabic.lua وJSON وXML مع النسخ الاحتياطي…",
                    overallPercent = 78
                )
            )
            var rolledBackTotal = 0
            val isolatedBatch = deps.applyIsolatedCodeFixes(arabicCodeMode, pastOutcomes)
            if (isolatedBatch != null) {
                isolatedBatch.appliedPatches.forEach { patch ->
                    if (patch.primaryFilePath.isNotBlank()) repairedFilesSet.add(patch.primaryFilePath)
                }
                rolledBackTotal += isolatedBatch.rolledBackFiles.size
                failedOpsCount += isolatedBatch.isolatedFailureMessages.size
                isolatedBatch.isolatedFailureMessages.forEach { msg ->
                    interventionErrors.add(msg)
                }
                if (isolatedBatch.skippedByLearningCount > 0) {
                    setupNotices.add("تجاهل النظام ${isolatedBatch.skippedByLearningCount} استراتيجية إصلاح تسببت في تراجع سابق.")
                }
                if (arabicFileNorm.filesModifiedCount > 0 && isolatedBatch.appliedPatches.isEmpty()) {
                    deps.resyncWorkspace()
                }
            } else {
                val appliedPatches = deps.applyAllCodeFixes(arabicCodeMode)
                appliedPatches.forEach { patch ->
                    if (patch.filePath.isNotBlank()) repairedFilesSet.add(patch.filePath)
                }
                if (arabicFileNorm.filesModifiedCount > 0 && appliedPatches.isEmpty()) {
                    deps.resyncWorkspace()
                }
            }

            files = deps.getFiles()
            entries = deps.getEntries()

            // STAGE 10: التحقق من المفاتيح والمتغيرات والبنية
            emit(
                state.copy(
                    currentStageNumber = 10,
                    currentStageLabelAr = "10/14 التحقق من المفاتيح والمتغيرات والبنية…",
                    projectStatusAr = "فحص صياغة Lua وJSON وXML وعدم تلف المتغيرات (%s / {0})…",
                    overallPercent = 83
                )
            )
            val remainingCodeReport = LuaCodeRepairEngine.inspectProjectCode(
                workspaceDir = workspaceDir,
                relativePaths = files.map { it.relativePath },
                resolvedArabicCode = resolvedCode
            )
            for (issue in remainingCodeReport.issues.filter { !it.autoFixable }) {
                failedOpsCount++
                interventionErrors.add(formatHonestCodeIntervention(issue))
            }
            if (pausedAbortIfRequested()) return state

            // STAGE 11: اكتشاف النصوص الإنجليزية المتبقية وإعادة المحاولة الذاتية
            val healTargets = entries.filter { e ->
                if (e.status == TranslationStatus.APPROVED.name || e.status == TranslationStatus.SKIPPED.name) return@filter false
                if (SmartAiTranslationEngine.detectNonTranslatable(e.sourceText) != null) return@filter false
                val tr = e.translatedText.trim()
                val arLetters = tr.count { it in '\u0600'..'\u06FF' }
                val hasResidualEn = tr.isNotBlank() && RESIDUAL_ENGLISH_WORD.containsMatchIn(tr) && arLetters < 3
                val hasDefect = tr.isNotBlank() && (
                    PlaceholderProtector.hasMismatch(e.sourceText, tr) ||
                        SmartAiTranslationEngine.detectAndRepairArabicDefects(e.sourceText, tr).third
                    )
                e.status == TranslationStatus.FAILED.name ||
                    e.status == TranslationStatus.NEEDS_REVIEW.name ||
                    (tr.isBlank() && e.sourceText.any { it in 'A'..'Z' || it in 'a'..'z' }) ||
                    hasResidualEn ||
                    hasDefect
            }

            emit(
                state.copy(
                    currentStageNumber = 11,
                    currentStageLabelAr = "11/14 اكتشاف النصوص الإنجليزية المتبقية (${healTargets.size})…",
                    projectStatusAr = "فحص النصوص غير المترجمة أو المطابقة للإنجليزية وإعادة المحاولة بمحركات بديلة…",
                    overallPercent = 86
                )
            )

            if (healTargets.isNotEmpty() && !isStopRequested()) {
                val alternateChain = buildAlternateEngineConfig(baseConfig)
                val healSummary = deps.translateBatch(
                    candidates = healTargets,
                    engineConfig = alternateChain,
                    isStopRequested = isStopRequested,
                    onProgress = { snap ->
                        emit(
                            state.copy(
                                currentStageNumber = 11,
                                currentStageLabelAr = "11/14 معالجة النصوص المتبقية (${snap.processedCount}/${snap.totalQueued})…",
                                overallPercent = 86 + ((snap.processedCount.toFloat() / maxOf(1, snap.totalQueued)) * 3f).toInt()
                            )
                        )
                    }
                )
                selfHealedTotal += healSummary.succeededCount
                entries = deps.getEntries()
            }

            if (pausedAbortIfRequested()) return state

            // STAGE 12: مراجعة الترجمة وجودتها
            emit(
                state.copy(
                    currentStageNumber = 12,
                    currentStageLabelAr = "12/14 مراجعة الترجمة وجودتها…",
                    projectStatusAr = "تطبيق التصحيحات المكتسبة وفحص الجودة اللغوية للترجمات…",
                    overallPercent = 91
                )
            )

            val feedbacks = deps.getFeedbacks()
            val stats = deps.getEngineStats()
            val learnedProfile = CorrectionLearningEngine.buildLearnedProfile(feedbacks, entries, stats, pzIntel.crossFileDb)
            val learnedResult = CorrectionLearningEngine.applyLearnedRulesSafely(entries, learnedProfile)
            if (learnedResult.appliedChanges.isNotEmpty()) {
                selfHealedTotal += deps.applyEntryBatchUpdates(learnedResult.appliedChanges, "LEARNED_RULE_HEAL")
                entries = deps.getEntries()
            }

            val defectFixes = mutableListOf<Pair<TranslationEntryEntity, String>>()
            val geminiCandidates = mutableListOf<TranslationEntryEntity>()
            for (e in entries) {
                if (e.translatedText.isBlank() || e.status == TranslationStatus.APPROVED.name || e.status == TranslationStatus.SKIPPED.name) {
                    continue
                }
                val normText = StructuredSyntaxRepairEngine.normalizeBrokenOrReversedArabic(e.translatedText)
                val (_, cleanedText, blocking) = SmartAiTranslationEngine.detectAndRepairArabicDefects(e.sourceText, normText)
                val lit = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(e.sourceText, cleanedText)
                val finalCandidate = lit.refinedSuggestionAr ?: cleanedText
                if (finalCandidate != e.translatedText && finalCandidate.isNotBlank() && !PlaceholderProtector.hasMismatch(e.sourceText, finalCandidate)) {
                    defectFixes.add(e to finalCandidate)
                }
                if ((blocking || lit.detectedLiteralRisk || e.status == TranslationStatus.NEEDS_REVIEW.name) && geminiCandidates.size < 16) {
                    geminiCandidates.add(e)
                }
            }
            if (defectFixes.isNotEmpty()) {
                selfHealedTotal += deps.applyEntryBatchUpdates(defectFixes, "ARABIC_QUALITY_HEAL")
                entries = deps.getEntries()
            }

            if (geminiCandidates.isNotEmpty()) {
                val glossaryPairs = learnedProfile.canonicalNamesAndTerms.entries.take(10).map { it.key to it.value }
                val reviewRes = FirebaseAiService.reviewAndRepairBatch(
                    items = geminiCandidates.map { it.sourceText to it.translatedText },
                    modelOption = settings.geminiModel(),
                    glossaryHints = glossaryPairs
                )
                reviewRes.onSuccess { reviewed ->
                    val aiUpdates = reviewed.mapNotNull { r ->
                        val target = geminiCandidates.getOrNull(r.index) ?: return@mapNotNull null
                        val refined = StructuredSyntaxRepairEngine.normalizeBrokenOrReversedArabic(r.correctedArabic)
                        if (r.issueFound && refined.isNotBlank() && refined != target.translatedText &&
                            !PlaceholderProtector.hasMismatch(target.sourceText, refined)
                        ) {
                            target to refined
                        } else null
                    }
                    if (aiUpdates.isNotEmpty()) {
                        selfHealedTotal += deps.applyEntryBatchUpdates(aiUpdates, "GEMINI_REVIEW_HEAL")
                        entries = deps.getEntries()
                    }
                }.onFailure { err ->
                    val msg = err.message.orEmpty()
                    if ("403" in msg || "app check" in msg.lowercase()) {
                        setupNotices.add("مراجعة Gemini تتطلب تثبيتاً معتمداً لـ App Check أو اتصالاً نشطاً؛ تم اعتماد التصحيح التلقائي والبدائل المحلية.")
                    } else if (TranslationEngine.GEMINI_AI in baseConfig.orderedActiveEngines() && "Default FirebaseApp" !in msg) {
                        setupNotices.add("تعذر الوصول إلى Gemini AI حالياً (${msg.take(70)}) — استُكملت المعالجة بالمحركات الأخرى.")
                    }
                }
            }

            if (pausedAbortIfRequested()) return state

            // STAGE 13: اختبار الملفات الناتجة وتوليد الحزمة الأولية والتحقق ذي الـ 10 نقاط
            emit(
                state.copy(
                    currentStageNumber = 13,
                    currentStageLabelAr = "13/14 اختبار الملفات الناتجة…",
                    projectStatusAr = "اختبار كل ملف بعد التعريب والإصلاح والتحقق من المفاتيح والعربية…",
                    overallPercent = 95
                )
            )

            var exportReport = deps.exportFinalZip(pzIntel.languageProfile)
            project = deps.getProject() ?: project
            files = deps.getFiles()
            entries = deps.getEntries()
            var patches = deps.getCodePatches()

            var workspaceVerification = CentralAiCore.verifyWorkspaceAndExportedFiles(
                workspaceDir = workspaceDir,
                files = files,
                entries = entries,
                repairedPaths = repairedFilesSet,
                resolvedArabicCode = resolvedCode,
                exportedZipFile = exportReport?.outputZipFile
            )

            val canRetryEntries = workspaceVerification.repairableEntryUids.isNotEmpty() &&
                !(primaryRunSummary != null && primaryRunSummary.failedCount > 0 && primaryRunSummary.succeededCount == 0)
            if (!isStopRequested() && (workspaceVerification.hasRepairableCodeOrArabicDefects || canRetryEntries)) {
                if (workspaceVerification.hasRepairableCodeOrArabicDefects) {
                    val normRound2 = StructuredSyntaxRepairEngine.normalizeWorkspaceArabicFiles(
                        workspaceDir = workspaceDir,
                        relativePaths = files.map { it.relativePath }
                    )
                    repairedFilesSet.addAll(normRound2.modifiedPaths)
                    deps.applyAllCodeFixes(arabicCodeMode).forEach { patch ->
                        if (patch.filePath.isNotBlank()) repairedFilesSet.add(patch.filePath)
                    }
                    entries = deps.getEntries()
                    val round2ArabicFixes = mutableListOf<Pair<TranslationEntryEntity, String>>()
                    for (e in entries) {
                        if (e.translatedText.isBlank() || e.status == TranslationStatus.APPROVED.name) continue
                        val cleaned = StructuredSyntaxRepairEngine.normalizeBrokenOrReversedArabic(e.translatedText)
                        if (cleaned != e.translatedText && cleaned.isNotBlank()) {
                            round2ArabicFixes.add(e to cleaned)
                        }
                    }
                    if (round2ArabicFixes.isNotEmpty()) {
                        selfHealedTotal += deps.applyEntryBatchUpdates(round2ArabicFixes, "ROUND2_SELF_REPAIR")
                    }
                }
                if (canRetryEntries) {
                    entries = deps.getEntries()
                    val uidSet = workspaceVerification.repairableEntryUids.toSet()
                    val retryList = entries.filter {
                        it.entryUid in uidSet &&
                            it.status != TranslationStatus.APPROVED.name &&
                            it.status != TranslationStatus.SKIPPED.name
                    }
                    if (retryList.isNotEmpty()) {
                        val round2Summary = deps.translateBatch(
                            candidates = retryList,
                            engineConfig = buildAlternateEngineConfig(baseConfig),
                            isStopRequested = isStopRequested,
                            onProgress = {}
                        )
                        selfHealedTotal += round2Summary.succeededCount
                    }
                }
                exportReport = deps.exportFinalZip(pzIntel.languageProfile) ?: exportReport
                project = deps.getProject() ?: project
                files = deps.getFiles()
                entries = deps.getEntries()
                patches = deps.getCodePatches()
                workspaceVerification = CentralAiCore.verifyWorkspaceAndExportedFiles(
                    workspaceDir = workspaceDir,
                    files = files,
                    entries = entries,
                    repairedPaths = repairedFilesSet,
                    resolvedArabicCode = resolvedCode,
                    exportedZipFile = exportReport?.outputZipFile
                )
            }

            // STAGE 14: إنشاء نسخة نهائية قابلة للتصدير والتحقق من CRC32 وكتابة التقرير الصادق
            emit(
                state.copy(
                    currentStageNumber = 14,
                    currentStageLabelAr = "14/14 إنشاء نسخة نهائية قابلة للتصدير (ZIP + CRC32)…",
                    projectStatusAr = "حزم المود النهائي والتدقيق الختامي وإعداد التقرير التفصيلي…",
                    overallPercent = 98
                )
            )

            val finalVerification: FinalModVerificationReport = FinalModVerifier.verify(
                project = project,
                files = files,
                entries = entries,
                codePatches = patches,
                resolvedArabicCode = resolvedCode
            )
            val postAudit = CentralAgentCoordinator.runPostTranslationAudit(
                workspaceRoot = workspaceDir,
                files = files,
                entries = entries,
                canonicalGlossary = learnedProfile.canonicalNamesAndTerms,
                languageProfile = pzIntel.languageProfile
            )

            if (postAudit.brokenJsonFiles.isNotEmpty()) {
                postAudit.brokenJsonFiles.forEach {
                    interventionErrors.add("ملف JSON يتطلب مراجعة يدوية: $it")
                }
            }
            if (postAudit.brokenXmlFiles.isNotEmpty()) {
                postAudit.brokenXmlFiles.forEach {
                    interventionErrors.add("ملف XML يتطلب مراجعة يدوية: $it")
                }
            }
            if (postAudit.luaSyntaxIssues > 0) {
                interventionErrors.add("توجد ${postAudit.luaSyntaxIssues} ملفات Lua بأخطاء صياغة تتطلب تدخلاً.")
            }
            if (postAudit.brokenPlaceholderKeys > 0) {
                interventionErrors.add("توجد ${postAudit.brokenPlaceholderKeys} نصوص فيها اختلاف في المتغيرات (%s / {0}).")
            }

            val failedNow = countFailedEntries(entries)
            if (failedNow > 0) {
                failedOpsCount += failedNow
                interventionErrors.add("يتبقى $failedNow نصاً فاشلاً أو بحاجة لمراجعة يدوية بعد إعادة المحاولة.")
            }

            val succeededNow = countSucceededEntries(entries)
            val remainingStringsNow = entries.count {
                it.status != TranslationStatus.APPROVED.name &&
                    it.status != TranslationStatus.AUTO_TRANSLATED.name &&
                    it.status != TranslationStatus.SKIPPED.name
            }
            val zipReady = exportReport?.outputZipFile?.takeIf { it.exists() && it.length() > 0L }
            if (zipReady == null) {
                failedOpsCount++
                interventionErrors.add("تعذر بناء ملف ZIP النهائي.")
            }
            val auditClean = finalVerification.overallReadyForExport &&
                postAudit.luaSyntaxIssues == 0 &&
                postAudit.brokenJsonFiles.isEmpty() &&
                postAudit.brokenXmlFiles.isEmpty() &&
                postAudit.brokenPlaceholderKeys == 0 &&
                workspaceVerification.failedFilesCount == 0 &&
                zipReady != null

            val reportBlock = buildString {
                appendLine(workspaceVerification.detailedErrorReportAr)
                appendLine("أدوات AI Orchestrator: ${aiPlan.selectedToolsSummaryAr}")
                appendLine("ملفات فُحصت: ${files.size} · مُصلحة: ${repairedFilesSet.size} · غير معدّلة: ${workspaceVerification.unchangedFilesCount} · عمليات فاشلة: $failedOpsCount · إنجليزية متبقية: ${postAudit.remainingEnglishEntries} · ${finalVerification.summaryAr}")
            }.trimEnd()

            val checkedTotal = workspaceVerification.records.size.coerceAtLeast(1)
            val realPct = ((workspaceVerification.completedVerifiedFilesCount * 100.0) / checkedTotal)
                .toInt().coerceIn(0, 100)

            val summaryText = buildString {
                append("اكتمل تحليل وإصلاح وتعريب '${project.modDisplayName.ifBlank { project.archiveName }}' (${resolvedCode}): ")
                append("الإنجاز الفعلي=$realPct% · ملفات مفحوصة=${files.size} · مكتملة=${workspaceVerification.completedVerifiedFilesCount} · متبقية=${workspaceVerification.remainingFilesCount} · تعذر التعامل معها=${workspaceVerification.failedFilesCount} · مُصلحة=${repairedFilesSet.size} · غير معدلة=${workspaceVerification.unchangedFilesCount} · ")
                append("نصوص مترجمة=$succeededNow · نصوص متبقية=$remainingStringsNow · عمليات فاشلة=$failedOpsCount · إنجليزية متبقية=${postAudit.remainingEnglishEntries} · ")
                append(if (zipReady != null) "ZIP جاهز (${exportReport?.outputFileCount ?: 0} ملف، CRC32 سليم)" else "لم يُبنَ أرشيف ZIP")
            }

            val finalState = state.copy(
                isRunning = false,
                isPaused = false,
                isCompleted = true,
                currentStageNumber = 14,
                totalStages = 14,
                currentStageLabelAr = if (auditClean && failedNow == 0) {
                    "اكتملت المراحل الـ 14 بنجاح ($realPct%)"
                } else {
                    "اكتملت المراحل الـ 14 (إنجاز فعلي $realPct%) مع ${maxOf(workspaceVerification.failedFilesCount, interventionErrors.size)} ملاحظات/أخطاء"
                },
                projectStatusAr = summaryText,
                overallPercent = 100,
                realCompletionPercent = realPct,
                totalFiles = files.size,
                checkedFilesCount = files.size,
                translatedFilesCount = workspaceVerification.completedVerifiedFilesCount,
                completedVerifiedFilesCount = workspaceVerification.completedVerifiedFilesCount,
                repairedFilesCount = repairedFilesSet.size,
                remainingFilesCount = workspaceVerification.remainingFilesCount,
                remainingStringsCount = remainingStringsNow,
                remainingEnglishCount = postAudit.remainingEnglishEntries,
                unchangedFilesCount = workspaceVerification.unchangedFilesCount,
                rolledBackFilesCount = rolledBackTotal,
                failedFilesCount = workspaceVerification.failedFilesCount,
                failedOpsCount = failedOpsCount,
                failedFilePaths = workspaceVerification.failedFilePaths,
                succeededTranslations = succeededNow,
                failedTranslations = failedNow,
                selfHealedCount = selfHealedTotal,
                diagnosisSummaryAr = aiPlan.diagnosisSummaryAr,
                selectedToolsSummaryAr = aiPlan.selectedToolsSummaryAr,
                errorAndRepairReportAr = reportBlock,
                perFileReportSummaryAr = workspaceVerification.perFileReportSummaryAr,
                needsInterventionErrors = interventionErrors.toList(),
                setupOrNetworkNotices = setupNotices.toList(),
                exportedZipPath = zipReady?.absolutePath,
                finalAuditPassed = auditClean,
                finalReportSummaryAr = "$summaryText\n${postAudit.summaryAr}\n${workspaceVerification.perFileReportSummaryAr}\n${finalVerification.inGameTestNoteAr}"
            )
            emit(finalState)
            return finalState
        } catch (ce: CancellationException) {
            emit(
                state.copy(
                    isRunning = false,
                    isPaused = true,
                    currentStageLabelAr = "تم إيقاف المهمة الشاملة مؤقتاً عند ${state.currentStageNumber}/14",
                    projectStatusAr = "تم حفظ المنجز عند المرحلة ${state.currentStageNumber}/14."
                )
            )
            throw ce
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            failedOpsCount++
            interventionErrors.add("توقف غير متوقع: $msg")
            val errState = state.copy(
                isRunning = false,
                isPaused = false,
                failedOpsCount = failedOpsCount,
                currentStageLabelAr = "تعذر إكمال المرحلة ${state.currentStageNumber}/14",
                projectStatusAr = "توقف مع حفظ المنجز: $msg",
                needsInterventionErrors = interventionErrors.toList(),
                finalReportSummaryAr = "توقف عند المرحلة ${state.currentStageNumber}/14: $msg"
            )
            emit(errState)
            return errState
        }
    }

    private fun buildAlternateEngineConfig(base: EngineConfig): EngineConfig {
        val currentOrder = base.orderedActiveEngines()
        val allFree = listOf(
            TranslationEngine.GOOGLE_TRANSLATE,
            TranslationEngine.MICROSOFT_TRANSLATOR,
            TranslationEngine.MYMEMORY,
            TranslationEngine.GEMINI_AI
        )
        // Put a different active/free engine first so primary engine failures heal on retry
        val alternatePrimary = currentOrder.firstOrNull { it != base.engine }
            ?: allFree.firstOrNull { it != base.engine }
            ?: base.engine
        val expandedSet = (currentOrder + allFree).toSet()
        return base.copy(
            engine = alternatePrimary,
            enabledEngines = expandedSet,
            multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY
        )
    }

    private fun computeFileCounts(files: List<ModFileEntity>, entries: List<TranslationEntryEntity>): Pair<Int, Int> {
        val entriesByFile = entries.groupBy { it.filePath }
        val translatableFiles = files.filter { mf ->
            val kind = runCatching { FileKind.valueOf(mf.kind) }.getOrNull()
            kind != FileKind.BINARY && kind != FileKind.UNSUPPORTED_TEXT && !entriesByFile[mf.relativePath].isNullOrEmpty()
        }
        if (translatableFiles.isEmpty()) return 0 to 0
        val completed = translatableFiles.count { mf ->
            val list = entriesByFile[mf.relativePath].orEmpty()
            list.all {
                it.status == TranslationStatus.APPROVED.name ||
                    it.status == TranslationStatus.AUTO_TRANSLATED.name ||
                    it.status == TranslationStatus.SKIPPED.name
            }
        }
        val remaining = maxOf(0, translatableFiles.size - completed)
        return completed to remaining
    }

    private fun countSucceededEntries(entries: List<TranslationEntryEntity>): Int =
        entries.count {
            it.translatedText.isNotBlank() &&
                (it.status == TranslationStatus.AUTO_TRANSLATED.name || it.status == TranslationStatus.APPROVED.name)
        }

    private fun countFailedEntries(entries: List<TranslationEntryEntity>): Int =
        entries.count {
            it.status == TranslationStatus.FAILED.name || it.status == TranslationStatus.NEEDS_REVIEW.name
        }

    private fun formatHonestCodeIntervention(issue: CodeIssue): String = when (issue.type) {
        CodeIssueType.LUA_SYNTAX_ERROR -> "خطأ Lua يتطلب تعديل مطور (${issue.filePath}:${issue.lineNumber}): ${issue.descriptionAr}"
        CodeIssueType.JSON_SYNTAX_ERROR -> "خطأ JSON لم تنجح معالجته آلياً (${issue.filePath}): ${issue.descriptionAr}"
        CodeIssueType.XML_SYNTAX_ERROR -> "خطأ XML لم تنجح معالجته آلياً (${issue.filePath}): ${issue.descriptionAr}"
        else -> "${issue.filePath}: ${issue.titleAr} — ${issue.descriptionAr}"
    }
}
