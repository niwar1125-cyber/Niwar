package com.example.data.repository

import com.example.core.ai.AiOrchestrator
import com.example.core.ai.CentralAiCore
import com.example.core.ai.IsolationRepairBatchResult
import com.example.core.api.EngineConfig
import com.example.core.api.HighSpeedProgressSnapshot
import com.example.core.api.HighSpeedRunSummary
import com.example.core.api.TranslationApiClient
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.UnifiedMissionDependencies
import com.example.core.pz.UnifiedMissionState
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportReport
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.CodePatchEntity
import com.example.data.local.OperationRecordEntity
import com.example.data.local.RepairOutcomeEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationMemoryEntity
import com.example.data.security.TranslatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

suspend fun ModTranslatorRepository.runUnifiedAutonomousMission(
    projectId: String,
    settings: TranslatorSettings,
    isStopRequested: suspend () -> Boolean = { false },
    onStateUpdate: suspend (UnifiedMissionState) -> Unit = {}
): UnifiedMissionState = withContext(Dispatchers.IO) {
    val deps = object : UnifiedMissionDependencies {
        override suspend fun getProject() = projectDao.getProjectById(projectId)
        override suspend fun getFiles() = fileDao.getFilesForProject(projectId)
        override suspend fun getEntries() = entryDao.getEntriesForProject(projectId)
        override suspend fun getMemory() = db.translationMemoryDao().getAllMemory()
        override suspend fun getHistory() = db.changeHistoryDao().observeHistory(projectId).first()
        override suspend fun getFeedbacks() = db.translationFeedbackDao().getAll()
        override suspend fun getEngineStats() = db.engineUsageStatDao().getForProject(projectId)
        override suspend fun getCodePatches(): List<CodePatchEntity> = codePatchDao.getPatches(projectId)
        override suspend fun getRepairOutcomes(): List<RepairOutcomeEntity> = db.repairOutcomeDao().getAllRecent()

        override suspend fun saveRepairOutcomes(outcomes: List<RepairOutcomeEntity>) {
            if (outcomes.isNotEmpty()) db.repairOutcomeDao().insertAll(outcomes)
        }

        override suspend fun resyncWorkspace() {
            resyncWorkspaceIndex(projectId)
        }

        override suspend fun applyAllCodeFixes(arabicCodeMode: PzArabicCodeMode): List<CodePatchEntity> =
            applyAllCodeFixes(projectId, arabicCodeMode)

        override suspend fun applyIsolatedCodeFixes(
            arabicCodeMode: PzArabicCodeMode,
            pastOutcomes: List<RepairOutcomeEntity>
        ): IsolationRepairBatchResult? {
            val proj = projectDao.getProjectById(projectId) ?: return null
            val ws = File(proj.workspaceDirPath)
            val currentFiles = fileDao.getFilesForProject(projectId)
            val paths = currentFiles.map { it.relativePath }
            val profile = PzLanguageDetector.analyze(paths, ws, arabicCodeMode)
            val batch = CentralAiCore.repairWorkspaceFilesWithIsolationAndLearning(
                projectId = projectId,
                workspaceDir = ws,
                relativePaths = paths,
                resolvedArabicCode = profile.resolvedArabicCode,
                pastOutcomes = pastOutcomes
            )
            for (patch in batch.appliedPatches) {
                val insertedId = codePatchDao.insertPatch(
                    CodePatchEntity(
                        projectId = projectId,
                        filePath = patch.primaryFilePath,
                        issueType = patch.issueType.name,
                        summaryAr = patch.summaryAr,
                        backupPath = patch.backupPath,
                        beforeContent = patch.beforeContent,
                        afterContent = patch.afterContent,
                        diffPreview = patch.diffPreview,
                        reverted = false
                    )
                )
                operationDao.insert(
                    OperationRecordEntity(
                        projectId = projectId,
                        operationType = "CODE_FIX",
                        targetPath = patch.primaryFilePath,
                        entryId = insertedId,
                        entryUid = "patch_$insertedId",
                        beforeSnapshot = patch.beforeContent,
                        afterSnapshot = patch.afterContent,
                        backupPath = patch.backupPath,
                        summaryAr = patch.summaryAr
                    )
                )
            }
            if (batch.recordedOutcomes.isNotEmpty()) {
                db.repairOutcomeDao().insertAll(batch.recordedOutcomes)
            }
            if (batch.appliedPatches.isNotEmpty() || batch.rolledBackFiles.isNotEmpty()) {
                resyncWorkspaceIndex(projectId)
            }
            return batch
        }

        override suspend fun applyEntryBatchUpdates(
            updates: List<Pair<TranslationEntryEntity, String>>,
            sourceTag: String
        ): Int = applyUnifiedEntryUpdatesInternal(projectId, updates, sourceTag)

        override suspend fun translateBatch(
            candidates: List<TranslationEntryEntity>,
            engineConfig: EngineConfig,
            isStopRequested: suspend () -> Boolean,
            onProgress: suspend (HighSpeedProgressSnapshot) -> Unit
        ): HighSpeedRunSummary = translateEntriesHighSpeed(
            projectId = projectId,
            candidates = candidates,
            settings = settings,
            engineConfig = engineConfig,
            isStopRequested = isStopRequested,
            onProgress = onProgress
        )

        override suspend fun exportFinalZip(profile: PzLanguageProfile): ExportReport? =
            runCatching {
                exportProjectZip(
                    projectId = projectId,
                    options = ExportOptions(
                        allowPartial = true,
                        createArabicFolder = settings.createArabicFolder,
                        overwriteExistingArabicConflicts = settings.overwriteArabicConflicts,
                        shapeArabicForGame = settings.shapeArabicOnExport,
                        visualRtlForGame = settings.visualRtlOnExport,
                        arabicCodeMode = settings.toArabicCodeMode(),
                        generateLanguageTxt = settings.generateLanguageTxt,
                        externalizeLuaStringsToTranslate = settings.externalizeLuaToTranslate
                    )
                )
            }.getOrNull()
    }

    val result = AiOrchestrator.orchestrateModPipeline(
        projectId = projectId,
        settings = settings,
        deps = deps,
        isStopRequested = isStopRequested,
        onStateUpdate = onStateUpdate
    )

    runCatching {
        operationDao.insert(
            OperationRecordEntity(
                projectId = projectId,
                operationType = "UNIFIED_AI_MISSION",
                targetPath = result.exportedZipPath ?: projectId,
                beforeSnapshot = "",
                afterSnapshot = result.finalReportSummaryAr.ifBlank { result.projectStatusAr },
                summaryAr = "التشغيل الشامل: ${result.currentStageLabelAr}",
                causedError = result.needsInterventionErrors.isNotEmpty(),
                errorDetail = result.needsInterventionErrors.take(5).joinToString(" | ")
            )
        )
    }

    result
}

internal suspend fun ModTranslatorRepository.applyUnifiedEntryUpdatesInternal(
    projectId: String,
    updates: List<Pair<TranslationEntryEntity, String>>,
    sourceTag: String
): Int {
    if (updates.isEmpty()) return 0
    val now = System.currentTimeMillis()
    val keepSet = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS.toSet()
    val toUpdate = mutableListOf<TranslationEntryEntity>()
    val history = mutableListOf<ChangeHistoryEntity>()
    val memoryItems = mutableListOf<TranslationMemoryEntity>()

    for ((entry, newText) in updates) {
        if (entry.status == TranslationStatus.APPROVED.name || newText.isBlank()) continue
        if (entry.translatedText == newText) continue
        val eval = QualityAssuranceEngine.evaluateEntryQuality(
            item = QaInputItem(
                id = entry.id,
                entryUid = entry.entryUid,
                filePath = entry.filePath,
                sourceText = entry.sourceText,
                translatedText = newText,
                status = TranslationStatus.AUTO_TRANSLATED
            ),
            keepUntranslatedTerms = keepSet
        )
        val status = if (eval.passed) TranslationStatus.AUTO_TRANSLATED.name else TranslationStatus.NEEDS_REVIEW.name
        val err = if (eval.passed) null else eval.primaryReason
        toUpdate.add(
            entry.copy(
                translatedText = newText,
                status = status,
                lastError = err,
                translatedByEngine = sourceTag,
                updatedAtMillis = now
            )
        )
        history.add(
            ChangeHistoryEntity(
                projectId = projectId,
                entryUid = entry.entryUid,
                filePath = entry.filePath,
                previousText = entry.translatedText,
                newText = newText,
                sourceType = sourceTag,
                timestampMillis = now
            )
        )
        if (eval.passed) {
            memoryItems.add(
                TranslationMemoryEntity(
                    memoryHash = ModTranslatorRepository.hashSource(entry.sourceText),
                    sourceText = entry.sourceText,
                    translatedText = newText,
                    contextHint = entry.filePath,
                    updatedAtMillis = now
                )
            )
        }
    }

    if (toUpdate.isNotEmpty()) {
        entryDao.updateEntries(toUpdate)
        db.changeHistoryDao().insertAll(history)
        if (memoryItems.isNotEmpty()) db.translationMemoryDao().upsertAll(memoryItems)
        projectDao.touchProject(projectId, now)
    }
    return toUpdate.size
}
