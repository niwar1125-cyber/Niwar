package com.example.data.repository

import com.example.core.ai.EightStageTranslationTrace
import com.example.core.ai.SelfDiagnosticEngine
import com.example.core.ai.SelfDiagnosticReport
import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.ai.TranslationBenchmarkReport
import com.example.core.api.TranslationBatchItem
import com.example.core.architecture.AppModuleId
import com.example.core.architecture.ModularArchitectureManager
import com.example.core.dev.*
import com.example.core.parsers.TranslationStatus
import com.example.data.local.*
import com.example.data.security.TranslatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

suspend fun ModTranslatorRepository.reconstructProjectSafe(
    projectId: String,
    applyRecovery: Boolean = true
): ReconstructionReport = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.FILE_MANAGEMENT,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "إعادة بناء بنية المشروع"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val latestSnap = db.projectSnapshotDao().getSnapshots(projectId).firstOrNull()
        val backupDir = latestSnap?.snapshotDirPath?.let(::File)?.takeIf { it.exists() }
        ProjectReconstructionEngine.inspectAndReconstruct(
            projectId = projectId,
            workspaceDir = File(project.workspaceDirPath),
            expectedFiles = files,
            backupDir = backupDir,
            applyRecovery = applyRecovery
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.analyzeDeveloperIntentAndDocsSafe(
    projectId: String
): Pair<DeveloperIntentReport, DocumentationQualityReport> = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.CODE_ANALYSIS,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "فحص تعليمات المطور وجودة التوثيق"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val ws = File(project.workspaceDirPath)
        val intent = DeveloperIntentAndDocEngine.analyzeIntent(ws, files)
        val docQa = DeveloperIntentAndDocEngine.analyzeDocumentationQuality(ws, files)
        intent to docQa
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.searchProjectSymbolsSafe(
    projectId: String,
    query: String
): List<SymbolSearchHit> = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.CODE_ANALYSIS,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "بحث رموز ودوال المشروع"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        AiModDevAssistantAndRcaEngine.searchSymbolsAcrossProject(File(project.workspaceDirPath), files, query)
    }.getOrElse { emptyList() }
}

suspend fun ModTranslatorRepository.proposeAssistedCodeEditSafe(
    projectId: String,
    targetFilePath: String,
    userRequest: String,
    explicitProposedContent: String? = null
): ProposedCodeEdit = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.MOD_DEVELOPMENT,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "تحليل واقتراح تعديل الكود"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        AiModDevAssistantAndRcaEngine.proposeAssistedCodeEdit(
            workspaceDir = File(project.workspaceDirPath),
            files = files,
            targetFilePath = targetFilePath,
            userRequest = userRequest,
            explicitProposedContent = explicitProposedContent,
            useCloudGemini = true
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.applyAssistedCodeEditSafe(
    projectId: String,
    proposal: ProposedCodeEdit,
    userApprovedBreaking: Boolean
): AppliedCodeEditOutcome = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.FILE_REPAIR,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "تطبيق تعديل كود موثّق"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val ws = File(project.workspaceDirPath)
        val outcome = AiModDevAssistantAndRcaEngine.applyApprovedCodeEdit(
            workspaceDir = ws,
            proposal = proposal,
            userExplicitlyApprovedBreaking = userApprovedBreaking
        )
        if (outcome.applied) {
            codePatchDao.insertPatch(
                CodePatchEntity(
                    projectId = projectId,
                    filePath = proposal.targetFilePath,
                    issueType = "AI_ASSISTED_EDIT",
                    summaryAr = proposal.userGoalAr,
                    backupPath = outcome.backupFilePath,
                    beforeContent = proposal.originalContent,
                    afterContent = proposal.proposedContent,
                    diffPreview = proposal.diffPreview
                )
            )
            db.fileEditHistoryDao().insert(
                FileEditHistoryEntity(
                    projectId = projectId,
                    filePath = proposal.targetFilePath,
                    operationSummaryAr = proposal.userGoalAr,
                    beforeHash = proposal.originalContent.hashCode().toString(),
                    afterHash = proposal.proposedContent.hashCode().toString(),
                    diffPreview = proposal.diffPreview.take(1500)
                )
            )
            operationDao.insert(
                OperationRecordEntity(
                    projectId = projectId,
                    operationType = "AI_CODE_EDIT",
                    targetPath = proposal.targetFilePath,
                    beforeSnapshot = proposal.originalContent.take(600),
                    afterSnapshot = proposal.proposedContent.take(600),
                    backupPath = outcome.backupFilePath,
                    summaryAr = "${proposal.userGoalAr} (${outcome.confidenceReport.verdict.labelAr})",
                    causedError = outcome.newBugsDetected.isNotEmpty(),
                    errorDetail = outcome.newBugsDetected.joinToString("; ")
                )
            )
        }
        outcome
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.migrateDataFormatSafe(
    sourceContent: String,
    sourceFormat: StructuredDataFormat,
    targetFormat: StructuredDataFormat,
    filePathHint: String = "",
    allowForce: Boolean = false
): FormatMigrationResult = withContext(Dispatchers.Default) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.MOD_DEVELOPMENT,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "تحويل صيغة البيانات"
    ) {
        DataFormatMigrationAndVersioningEngine.migrateDataFormat(
            sourceContent = sourceContent,
            sourceFormat = sourceFormat,
            targetFormat = targetFormat,
            targetFilePathHint = filePathHint,
            allowForceConversion = allowForce
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.createProjectSnapshotSafe(
    projectId: String,
    versionLabel: String,
    releaseTag: String,
    changelogAr: String
): ProjectSnapshotEntity = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.VERSIONING,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "إنشاء لقطة إصدار محلية"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        DataFormatMigrationAndVersioningEngine.createLocalSnapshot(
            projectId = projectId,
            workspaceDir = File(project.workspaceDirPath),
            versionLabel = versionLabel,
            releaseTag = releaseTag,
            changelogAr = changelogAr,
            snapshotDao = db.projectSnapshotDao()
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.restoreProjectSnapshotSafe(
    projectId: String,
    snapshotId: Long
): Boolean = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.VERSIONING,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "استعادة إصدار محلي"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val snap = db.projectSnapshotDao().getSnapshotById(snapshotId) ?: error("اللقطة غير موجودة.")
        DataFormatMigrationAndVersioningEngine.restoreSnapshot(
            projectId = projectId,
            workspaceDir = File(project.workspaceDirPath),
            snapshot = snap,
            snapshotDao = db.projectSnapshotDao(),
            fileEditHistoryDao = db.fileEditHistoryDao()
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.updateSnapshotTagSafe(
    snapshotId: Long,
    tag: String
) = withContext(Dispatchers.IO) {
    db.projectSnapshotDao().updateTag(snapshotId, tag)
}

suspend fun ModTranslatorRepository.runAutomaticProjectTestsSafe(
    projectId: String,
    batchSize: Int
): GeneratedTestSuiteReport = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.VERIFICATION_AND_TESTS,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "تشغيل الاختبارات الآلية للمشروع"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        AutonomousPlannerAndDeviceEngine.generateAndRunProjectTests(
            projectId = projectId,
            workspaceDir = File(project.workspaceDirPath),
            files = files,
            entries = entries,
            settingsBatchSize = batchSize,
            testDao = db.generatedTestResultDao()
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.analyzeRootCauseSafe(
    projectId: String,
    errorTraceText: String
): RootCauseReport = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.FILE_REPAIR,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "تحليل السبب الجذري للأخطاء"
    ) {
        val files = fileDao.getFilesForProject(projectId)
        val ops = operationDao.getForProject(projectId)
        AiModDevAssistantAndRcaEngine.analyzeRootCause(errorTraceText, files, ops)
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.createAndExecuteAutonomousPlanSafe(
    projectId: String,
    goalTitleAr: String
): List<AutonomousTaskEntity> = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.MOD_DEVELOPMENT,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "خطة تطوير ومراجعة ذاتية متعددة المراحل"
    ) {
        val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        val stages = AutonomousPlannerAndDeviceEngine.createAndPersistPlan(
            projectId = projectId,
            goalTitleAr = goalTitleAr,
            taskDao = db.autonomousTaskDao()
        )
        val planId = stages.first().planId
        AutonomousPlannerAndDeviceEngine.executePlanUntilCompleteOrPaused(
            planId = planId,
            projectId = projectId,
            workspaceDir = File(project.workspaceDirPath),
            files = files,
            entries = entries,
            taskDao = db.autonomousTaskDao(),
            testDao = db.generatedTestResultDao(),
            cacheDir = context.cacheDir
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.resumeAutonomousPlanSafe(
    projectId: String,
    planId: String
): List<AutonomousTaskEntity> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    AutonomousPlannerAndDeviceEngine.resumePausedPlan(
        planId = planId,
        projectId = projectId,
        workspaceDir = File(project.workspaceDirPath),
        files = files,
        entries = entries,
        taskDao = db.autonomousTaskDao(),
        testDao = db.generatedTestResultDao()
    )
}

suspend fun ModTranslatorRepository.evaluateDeviceAdaptationSafe(cleanCache: Boolean = true): DeviceResourcePlan =
    withContext(Dispatchers.IO) {
        AutonomousPlannerAndDeviceEngine.evaluateDeviceAndAdapt(
            cacheDir = context.cacheDir,
            cleanTempFiles = cleanCache
        )
    }

suspend fun ModTranslatorRepository.runEightStageTranslationSampleSafe(
    projectId: String?,
    sourceText: String,
    filePath: String,
    uiRoleHint: String,
    settings: TranslatorSettings
): EightStageTranslationTrace = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.TRANSLATION,
        projectId = projectId,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "اختبار الترجمة الذكية ذي المراحل الثماني"
    ) {
        val verified = if (projectId != null) {
            entryDao.getEntriesForProject(projectId).filter { it.status == TranslationStatus.APPROVED.name }
        } else emptyList()
        val feedback = db.translationFeedbackDao().getAll()
        SmartAiTranslationEngine.runEightStagePipeline(
            item = TranslationBatchItem(
                entryId = 1L,
                entryUid = "sample_${sourceText.hashCode()}",
                filePath = filePath.ifBlank { "dialogue.txt" },
                sourceText = sourceText,
                uiRoleHint = uiRoleHint
            ),
            engineConfig = settings.toEngineConfig(),
            apiClient = apiClient,
            verifiedEntries = verified,
            feedbackList = feedback,
            allowCloudGemini = true
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.recordTranslationFeedbackSafe(
    sourceText: String,
    rejectedTranslation: String,
    correctedArabic: String,
    contextHint: String = "",
    filePath: String = ""
) = withContext(Dispatchers.IO) {
    SmartAiTranslationEngine.recordUserFeedbackCorrection(
        feedbackDao = db.translationFeedbackDao(),
        sourceText = sourceText,
        rejectedTranslation = rejectedTranslation,
        correctedArabic = correctedArabic,
        contextHint = contextHint,
        filePath = filePath
    )
}

suspend fun ModTranslatorRepository.runTranslationModelBenchmarkSafe(
    settings: TranslatorSettings
): TranslationBenchmarkReport = withContext(Dispatchers.IO) {
    ModularArchitectureManager.executeIsolated(
        module = AppModuleId.TRANSLATION,
        errorLogDao = db.moduleErrorLogDao(),
        actionDescription = "مقارنة أداء محركات الترجمة (Benchmark)"
    ) {
        SmartAiTranslationEngine.runBenchmark(
            apiClient = apiClient,
            engineConfig = settings.toEngineConfig()
        )
    }.getOrThrow()
}

suspend fun ModTranslatorRepository.runSelfDiagnosticsSafe(): SelfDiagnosticReport =
    withContext(Dispatchers.IO) {
        ModularArchitectureManager.executeIsolated(
            module = AppModuleId.VERIFICATION_AND_TESTS,
            errorLogDao = db.moduleErrorLogDao(),
            actionDescription = "التشخيص الذاتي الشامل واختبار التراجع الآمن"
        ) {
            SelfDiagnosticEngine.runFullSelfDiagnostics(context = context, db = db)
        }.getOrThrow()
    }
