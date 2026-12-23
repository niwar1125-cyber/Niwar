package com.example.data.repository

import com.example.core.ai.FirebaseAiService
import com.example.core.ai.PzRagAiAnalysisResult
import com.example.core.api.GeminiModelOption
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.AutonomousDashboardSnapshot
import com.example.core.pz.CentralAgentCoordinator
import com.example.core.pz.CodeChangeAuditLogEntry
import com.example.core.pz.CorrectionLearningEngine
import com.example.core.pz.LearnedTerminologyProfile
import com.example.core.pz.PzAutonomousModIntelligenceEngine
import com.example.core.pz.PzKnowledgeBaseEngine
import com.example.core.pz.PzKnowledgeEntry
import com.example.core.pz.PzKnowledgeRagEngine
import com.example.core.pz.PzModIntelligenceReport
import com.example.core.pz.PzVersionScope
import com.example.core.pz.RagQueryResult
import com.example.core.pz.SafeLearningApplicationResult
import com.example.core.zip.ExportOptions
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.TranslatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

suspend fun ModTranslatorRepository.runPzModIntelligenceScan(
    projectId: String,
    arabicCodeMode: PzArabicCodeMode
): PzModIntelligenceReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    PzAutonomousModIntelligenceEngine.analyzeMod(
        workspaceDir = File(project.workspaceDirPath),
        files = files,
        entries = entries,
        arabicCodeMode = arabicCodeMode
    )
}

suspend fun ModTranslatorRepository.buildLearnedProfileForProject(
    projectId: String,
    crossFileDb: com.example.core.pz.PzCrossFileDatabase? = null
): LearnedTerminologyProfile = withContext(Dispatchers.IO) {
    val feedbacks = db.translationFeedbackDao().getAll()
    val entries = entryDao.getEntriesForProject(projectId)
    val stats = db.engineUsageStatDao().getForProject(projectId)
    CorrectionLearningEngine.buildLearnedProfile(feedbacks, entries, stats, crossFileDb)
}

suspend fun ModTranslatorRepository.applyLearnedCorrectionsSafelyForProject(
    projectId: String
): SafeLearningApplicationResult = withContext(Dispatchers.IO) {
    val feedbacks = db.translationFeedbackDao().getAll()
    val entries = entryDao.getEntriesForProject(projectId)
    val stats = db.engineUsageStatDao().getForProject(projectId)
    val profile = CorrectionLearningEngine.buildLearnedProfile(feedbacks, entries, stats)
    val result = CorrectionLearningEngine.applyLearnedRulesSafely(entries, profile)
    if (result.appliedChanges.isNotEmpty()) {
        applySafeLearnedUpdatesInternal(projectId, result.appliedChanges)
    }
    result
}

internal suspend fun ModTranslatorRepository.applySafeLearnedUpdatesInternal(
    projectId: String,
    changes: List<Pair<TranslationEntryEntity, String>>
): Int {
    if (changes.isEmpty()) return 0
    val toUpdate = mutableListOf<TranslationEntryEntity>()
    val history = mutableListOf<ChangeHistoryEntity>()
    for ((entry, corrected) in changes) {
        if (entry.status == TranslationStatus.APPROVED.name) continue
        toUpdate.add(
            entry.copy(
                translatedText = corrected,
                status = TranslationStatus.AUTO_TRANSLATED.name,
                lastError = null,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
        history.add(
            ChangeHistoryEntity(
                projectId = projectId,
                entryUid = entry.entryUid,
                filePath = entry.filePath,
                previousText = entry.translatedText,
                newText = corrected,
                sourceType = "CORRECTION_LEARNING"
            )
        )
    }
    if (toUpdate.isNotEmpty()) {
        entryDao.updateEntries(toUpdate)
        db.changeHistoryDao().insertAll(history)
        projectDao.touchProject(projectId)
    }
    return toUpdate.size
}

suspend fun ModTranslatorRepository.runPzAutonomousPipelineSafe(
    projectId: String,
    settings: TranslatorSettings,
    approveDangerousCodeEdits: Boolean,
    isPauseRequested: () -> Boolean,
    onSnapshot: (AutonomousDashboardSnapshot) -> Unit
): AutonomousDashboardSnapshot = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: error("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val engineCfg = settings.toEngineConfig()
    CentralAgentCoordinator.runAutonomousPipeline(
        project = project,
        files = files,
        entriesProvider = { entryDao.getEntriesForProject(projectId) },
        feedbackProvider = { db.translationFeedbackDao().getAll() },
        engineStatsProvider = { db.engineUsageStatDao().getForProject(projectId) },
        arabicCodeMode = settings.toArabicCodeMode(),
        approveDangerousCodeEdits = approveDangerousCodeEdits,
        translateStep = { pending ->
            translateEntriesHighSpeed(
                projectId = projectId,
                candidates = pending,
                settings = settings,
                engineConfig = engineCfg
            )
        },
        applySafeEntryUpdates = { changes ->
            applySafeLearnedUpdatesInternal(projectId, changes)
        },
        buildFinalZipStep = { _: PzLanguageProfile ->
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
        },
        isPauseRequested = isPauseRequested,
        onSnapshot = onSnapshot
    )
}

suspend fun ModTranslatorRepository.revertAutonomousChangeLogBackupSafe(
    projectId: String,
    entry: CodeChangeAuditLogEntry
): Boolean = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: return@withContext false
    val ok = CentralAgentCoordinator.revertChangeLogBackup(File(project.workspaceDirPath), entry)
    if (ok) resyncWorkspaceIndex(projectId)
    ok
}

fun ModTranslatorRepository.queryPzKnowledgeRagLocal(
    filePath: String,
    query: String,
    version: PzVersionScope
): RagQueryResult = PzKnowledgeRagEngine.retrieve(
    filePath = filePath,
    snippetOrQuery = query,
    targetVersion = version
)

suspend fun ModTranslatorRepository.analyzeFileWithGeminiRagSafe(
    filePath: String,
    snippet: String,
    version: PzVersionScope,
    modelOption: GeminiModelOption
): Result<PzRagAiAnalysisResult> = FirebaseAiService.analyzePzModWithRag(
    filePath = filePath,
    codeOrJsonSnippet = snippet,
    pzVersion = version,
    modelOption = modelOption
)

fun ModTranslatorRepository.addOrUpdatePzKnowledgeEntrySafe(
    entry: com.example.core.pz.PzKnowledgeEntry
): com.example.core.pz.PzKnowledgeUpdateSummary = PzKnowledgeBaseEngine.mergeKnowledgeUpdates(
    incoming = listOf(entry),
    preserveLegacyB41 = true
)
