package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import com.example.core.api.EngineTestResult
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.arabic.ArabicGameAuditReport
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.CodeIssue
import com.example.core.exchange.ComprehensiveProjectReport
import com.example.core.files.BrowserNode
import com.example.core.files.BrowserSourceMode
import com.example.core.files.DiffLine
import com.example.core.files.FileTextSearchHit
import com.example.core.files.ModFileBrowserEngine
import com.example.core.games.GameStructureAnalysis
import com.example.core.parsers.LocalizationAuditResult
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.FinalModVerificationReport
import com.example.core.qa.LiveTranslationMetrics
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QualityReport
import com.example.core.qa.TranslationProgressCalculator
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.StressTestResult
import com.example.core.universal.UniversalOrchestrationReport
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportReport
import com.example.data.local.AppDatabase
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.CodePatchEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.core.advanced.*
import com.example.core.ai.*
import com.example.core.architecture.AppModuleId
import com.example.core.architecture.ModularArchitectureManager
import com.example.core.architecture.ModuleHealthStatus
import com.example.core.dev.*
import com.example.core.pz.*
import com.example.data.local.AutonomousTaskEntity
import com.example.data.local.FileEditHistoryEntity
import com.example.data.local.GeneratedTestResultEntity
import com.example.data.local.ModuleErrorLogEntity
import com.example.data.local.ProjectSnapshotEntity
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import com.example.data.repository.*
import com.example.data.security.AppMode
import com.example.data.security.TranslatorSettings
import com.example.workers.BackgroundTranslationController
import com.example.workers.BackgroundTranslationWorker
import com.example.workers.TranslationCheckpointStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets

data class TranslationRunState(
    val isRunning: Boolean = false,
    val totalQueued: Int = 0,
    val processedInRun: Int = 0,
    val fetchedInRun: Int = 0,
    val succeededInRun: Int = 0,
    val needsReviewInRun: Int = 0,
    val failedInRun: Int = 0,
    val memoryHitsInRun: Int = 0,
    val stringsPerMinute: Double = 0.0,
    val stringsPerSecond: Double = 0.0,
    val activeWorkersCount: Int = 0,
    val estimatedRemainingSeconds: Long = 0L,
    val statusMessage: String = "جاهز للترجمة متعددة المحركات",
    val avgMsPerString: Double = 0.0,
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val activeEngineName: String = "",
    val activeModelName: String = ""
)

data class UiBanner(
    val message: String,
    val isError: Boolean = false
)

data class EditAction(
    val projectId: String,
    val entryId: Long,
    val beforeText: String,
    val afterText: String
)

@OptIn(ExperimentalCoroutinesApi::class)
class TranslatorViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = ModTranslatorRepository(application)

    private val _selectedProjectId = MutableStateFlow<String?>(null)
    val selectedProjectId: StateFlow<String?> = _selectedProjectId.asStateFlow()

    val allProjects: StateFlow<List<ModProjectEntity>> = repository.observeAllProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allRecentHistory: StateFlow<List<ChangeHistoryEntity>> = repository.observeAllHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentProject: StateFlow<ModProjectEntity?> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repository.observeProject(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val projectFiles: StateFlow<List<ModFileEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeFiles(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectEntries: StateFlow<List<TranslationEntryEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeEntries(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectHistory: StateFlow<List<ChangeHistoryEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeHistory(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectCheckpoint: StateFlow<TranslationCheckpointEntity?> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repository.observeCheckpoint(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val projectCodePatches: StateFlow<List<CodePatchEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeCodePatches(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectProvenance: StateFlow<List<com.example.data.local.TranslationProvenanceEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeProvenance(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectOperations: StateFlow<List<com.example.data.local.OperationRecordEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeOperations(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectSnapshots: StateFlow<List<ProjectSnapshotEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeSnapshots(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectFileEditHistory: StateFlow<List<FileEditHistoryEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeFileEditHistory(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectGeneratedTests: StateFlow<List<GeneratedTestResultEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeGeneratedTests(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val projectAutonomousTasks: StateFlow<List<AutonomousTaskEntity>> = _selectedProjectId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeAutonomousTasks(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val feedbackMemory: StateFlow<List<TranslationFeedbackEntity>> = repository.observeFeedbackMemory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val moduleErrorLogs: StateFlow<List<ModuleErrorLogEntity>> = repository.observeModuleErrorLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val moduleHealth: StateFlow<Map<AppModuleId, ModuleHealthStatus>> = ModularArchitectureManager.healthState

    val settings: StateFlow<TranslatorSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TranslatorSettings())

    private val _importProgress = MutableStateFlow<AnalysisProgress?>(null)
    val importProgress: StateFlow<AnalysisProgress?> = _importProgress.asStateFlow()

    @Volatile
    private var localRunUpdatedAtMillis: Long = 0L

    private val _localTranslationRun = MutableStateFlow(TranslationRunState())
    val translationRun: StateFlow<TranslationRunState> = combine(
        _localTranslationRun,
        projectCheckpoint
    ) { local, cp ->
        val useCheckpoint = cp != null &&
            !local.isRunning &&
            (cp.status == TranslationCheckpointStatus.RUNNING ||
                (cp.updatedAtMillis > localRunUpdatedAtMillis &&
                    cp.status in setOf(
                        TranslationCheckpointStatus.PAUSED,
                        TranslationCheckpointStatus.CANCELLED,
                        TranslationCheckpointStatus.COMPLETED,
                        TranslationCheckpointStatus.FAILED
                    )))
        if (useCheckpoint) {
            val sps = cp.stringsPerMinute / 60.0
            TranslationRunState(
                isRunning = cp.status == TranslationCheckpointStatus.RUNNING,
                totalQueued = cp.totalQueued,
                processedInRun = cp.processedCount,
                fetchedInRun = cp.succeededCount + cp.needsReviewCount,
                succeededInRun = cp.succeededCount,
                needsReviewInRun = cp.needsReviewCount,
                failedInRun = cp.failedCount,
                memoryHitsInRun = cp.memoryHitsCount,
                stringsPerMinute = cp.stringsPerMinute,
                stringsPerSecond = sps,
                estimatedRemainingSeconds = cp.estimatedRemainingSeconds,
                statusMessage = cp.statusMessage.ifBlank { local.statusMessage },
                avgMsPerString = if (sps > 0.0) 1000.0 / sps else local.avgMsPerString,
                successfulRequests = local.successfulRequests,
                failedRequests = local.failedRequests,
                activeEngineName = local.activeEngineName,
                activeModelName = local.activeModelName
            )
        } else {
            local
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TranslationRunState())

    private val _gameStructure = MutableStateFlow<GameStructureAnalysis?>(null)
    val gameStructure: StateFlow<GameStructureAnalysis?> = _gameStructure.asStateFlow()

    private val _codeAnalysis = MutableStateFlow<CodeAnalysisReport?>(null)
    val codeAnalysis: StateFlow<CodeAnalysisReport?> = _codeAnalysis.asStateFlow()

    private val _finalVerification = MutableStateFlow<FinalModVerificationReport?>(null)
    val finalVerification: StateFlow<FinalModVerificationReport?> = _finalVerification.asStateFlow()

    val liveMetrics: StateFlow<LiveTranslationMetrics> = combine(
        currentProject,
        projectFiles,
        projectEntries,
        projectCheckpoint,
        _codeAnalysis,
        projectCodePatches
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val proj = arr[0] as ModProjectEntity?
        @Suppress("UNCHECKED_CAST")
        val files = arr[1] as List<ModFileEntity>
        @Suppress("UNCHECKED_CAST")
        val entries = arr[2] as List<TranslationEntryEntity>
        val cp = arr[3] as TranslationCheckpointEntity?
        val codeRep = arr[4] as CodeAnalysisReport?
        @Suppress("UNCHECKED_CAST")
        val patches = arr[5] as List<CodePatchEntity>
        TranslationProgressCalculator.calculate(
            project = proj,
            files = files,
            entries = entries,
            checkpoint = cp,
            codeAnalysis = codeRep,
            patchesAppliedCount = patches.count { !it.reverted }
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        TranslationProgressCalculator.calculate(null, emptyList(), emptyList(), null)
    )

    // File Browser state (Workspace + ZIP + SAF)
    private val _browserMode = MutableStateFlow(BrowserSourceMode.WORKSPACE)
    val browserMode: StateFlow<BrowserSourceMode> = _browserMode.asStateFlow()

    private val _browserSubDir = MutableStateFlow("")
    val browserSubDir: StateFlow<String> = _browserSubDir.asStateFlow()

    private val _browserOnlyLangFiles = MutableStateFlow(false)
    val browserOnlyLangFiles: StateFlow<Boolean> = _browserOnlyLangFiles.asStateFlow()

    private val _browserNodes = MutableStateFlow<List<BrowserNode>>(emptyList())
    val browserNodes: StateFlow<List<BrowserNode>> = _browserNodes.asStateFlow()

    private val _browserSearchHits = MutableStateFlow<List<FileTextSearchHit>>(emptyList())
    val browserSearchHits: StateFlow<List<FileTextSearchHit>> = _browserSearchHits.asStateFlow()

    private val _openedFilePath = MutableStateFlow<String?>(null)
    val openedFilePath: StateFlow<String?> = _openedFilePath.asStateFlow()

    private val _openedFileContent = MutableStateFlow("")
    val openedFileContent: StateFlow<String> = _openedFileContent.asStateFlow()

    private val _openedFileDiff = MutableStateFlow<List<DiffLine>>(emptyList())
    val openedFileDiff: StateFlow<List<DiffLine>> = _openedFileDiff.asStateFlow()

    private val _openedSafTreeUri = MutableStateFlow<Uri?>(null)
    val openedSafTreeUri: StateFlow<Uri?> = _openedSafTreeUri.asStateFlow()

    private val _safPathStack = MutableStateFlow<List<Pair<String?, String>>>(emptyList())
    val safCurrentTitle: StateFlow<String> = combine(_safPathStack, _openedSafTreeUri) { stack, uri ->
        stack.lastOrNull()?.second ?: uri?.lastPathSegment?.substringAfterLast(':') ?: "لم يُختر مجلد SAF"
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "لم يُختر مجلد SAF")

    private val _openedSafDocUri = MutableStateFlow<Uri?>(null)
    val openedSafDocUri: StateFlow<Uri?> = _openedSafDocUri.asStateFlow()

    private val _qualityReport = MutableStateFlow<QualityReport?>(null)
    val qualityReport: StateFlow<QualityReport?> = _qualityReport.asStateFlow()

    private val _localizationAudit = MutableStateFlow<LocalizationAuditResult?>(null)
    val localizationAudit: StateFlow<LocalizationAuditResult?> = _localizationAudit.asStateFlow()

    private val _arabicGameAudit = MutableStateFlow<ArabicGameAuditReport?>(null)
    val arabicGameAudit: StateFlow<ArabicGameAuditReport?> = _arabicGameAudit.asStateFlow()

    private val _lastExportReport = MutableStateFlow<ExportReport?>(null)
    val lastExportReport: StateFlow<ExportReport?> = _lastExportReport.asStateFlow()

    private val _comprehensiveReport = MutableStateFlow<ComprehensiveProjectReport?>(null)
    val comprehensiveReport: StateFlow<ComprehensiveProjectReport?> = _comprehensiveReport.asStateFlow()

    private val _languageProfile = MutableStateFlow<PzLanguageProfile?>(null)
    val languageProfile: StateFlow<PzLanguageProfile?> = _languageProfile.asStateFlow()

    private val _engineTestResult = MutableStateFlow<EngineTestResult?>(null)
    val engineTestResult: StateFlow<EngineTestResult?> = _engineTestResult.asStateFlow()

    private val _isTestingEngine = MutableStateFlow(false)
    val isTestingEngine: StateFlow<Boolean> = _isTestingEngine.asStateFlow()

    private val _perEngineTestResults = MutableStateFlow<Map<TranslationEngine, EngineTestResult>>(emptyMap())
    val perEngineTestResults: StateFlow<Map<TranslationEngine, EngineTestResult>> = _perEngineTestResults.asStateFlow()

    private val _testingEngines = MutableStateFlow<Set<TranslationEngine>>(emptySet())
    val testingEngines: StateFlow<Set<TranslationEngine>> = _testingEngines.asStateFlow()

    private val _pipelineMode = MutableStateFlow(LocalizationPipelineMode.FULL_ARABIC_MODE)
    val pipelineMode: StateFlow<LocalizationPipelineMode> = _pipelineMode.asStateFlow()

    private val _universalReport = MutableStateFlow<UniversalOrchestrationReport?>(null)
    val universalReport: StateFlow<UniversalOrchestrationReport?> = _universalReport.asStateFlow()

    private val _isRunningUniversal = MutableStateFlow(false)
    val isRunningUniversal: StateFlow<Boolean> = _isRunningUniversal.asStateFlow()

    private val _stressTestResult = MutableStateFlow<StressTestResult?>(null)
    val stressTestResult: StateFlow<StressTestResult?> = _stressTestResult.asStateFlow()

    private val _advancedState = MutableStateFlow(
        AdvancedWorkspaceState(
            extensions = com.example.core.advanced.CommunityExtensionRegistry.listRegistered()
        )
    )
    val advancedState: StateFlow<AdvancedWorkspaceState> = _advancedState.asStateFlow()

    private val _devState = MutableStateFlow(DevStudioState())
    val devState: StateFlow<DevStudioState> = _devState.asStateFlow()

    private val _autonomousDashboard = MutableStateFlow(AutonomousDashboardSnapshot())
    val autonomousDashboard: StateFlow<AutonomousDashboardSnapshot> = _autonomousDashboard.asStateFlow()

    private val _deviceHealth = MutableStateFlow(DeviceHealthMonitor.capture(application))
    val deviceHealth: StateFlow<AndroidDeviceHealthSnapshot> = _deviceHealth.asStateFlow()

    private val _ragSearchResult = MutableStateFlow<RagQueryResult?>(null)
    val ragSearchResult: StateFlow<RagQueryResult?> = _ragSearchResult.asStateFlow()

    private val _pzKnowledgeEntries = MutableStateFlow(PzKnowledgeBaseEngine.allEntries())
    val pzKnowledgeEntries: StateFlow<List<PzKnowledgeEntry>> = _pzKnowledgeEntries.asStateFlow()

    private val _pzApiDiffs = MutableStateFlow(PzKnowledgeBaseEngine.allApiDiffs())
    val pzApiDiffs: StateFlow<List<PzApiDiffRecord>> = _pzApiDiffs.asStateFlow()

    private val _lastRagAiAnalysis = MutableStateFlow<PzRagAiAnalysisResult?>(null)
    val lastRagAiAnalysis: StateFlow<PzRagAiAnalysisResult?> = _lastRagAiAnalysis.asStateFlow()

    private val _learnedProfile = MutableStateFlow<LearnedTerminologyProfile?>(null)
    val learnedProfile: StateFlow<LearnedTerminologyProfile?> = _learnedProfile.asStateFlow()

    private val _pzIntelReport = MutableStateFlow<PzModIntelligenceReport?>(null)
    val pzIntelReport: StateFlow<PzModIntelligenceReport?> = _pzIntelReport.asStateFlow()

    private val _pzHubBusyLabel = MutableStateFlow<String?>(null)
    val pzHubBusyLabel: StateFlow<String?> = _pzHubBusyLabel.asStateFlow()

    @Volatile
    private var autonomousPauseRequested: Boolean = false
    private var autonomousPipelineJob: Job? = null
    private var unifiedMissionJob: Job? = null
    @Volatile
    private var unifiedStopRequested: Boolean = false
    private val userClearedProject = java.util.concurrent.atomic.AtomicBoolean(false)

    val unifiedMissionState: StateFlow<UnifiedMissionState> = _selectedProjectId
        .flatMapLatest { pid ->
            if (pid == null) {
                flowOf(UnifiedMissionState())
            } else {
                combine(
                    UnifiedMissionRegistry.flowFor(pid),
                    currentProject,
                    projectFiles,
                    projectEntries,
                    projectCheckpoint,
                    projectCodePatches
                ) { arr ->
                    val reg = arr[0] as UnifiedMissionState
                    val proj = arr[1] as ModProjectEntity?
                    @Suppress("UNCHECKED_CAST")
                    val files = arr[2] as List<ModFileEntity>
                    @Suppress("UNCHECKED_CAST")
                    val entries = arr[3] as List<TranslationEntryEntity>
                    val cp = arr[4] as TranslationCheckpointEntity?
                    @Suppress("UNCHECKED_CAST")
                    val patches = arr[5] as List<CodePatchEntity>

                    val byFile = entries.groupBy { it.filePath }
                    val translatableFiles = files.filter { !byFile[it.relativePath].isNullOrEmpty() }
                    val doneFiles = translatableFiles.count { mf ->
                        byFile[mf.relativePath].orEmpty().all {
                            it.status == TranslationStatus.APPROVED.name ||
                                it.status == TranslationStatus.AUTO_TRANSLATED.name ||
                                it.status == TranslationStatus.SKIPPED.name
                        }
                    }
                    val remFiles = maxOf(0, translatableFiles.size - doneFiles)
                    val succeededNow = entries.count {
                        it.translatedText.isNotBlank() &&
                            (it.status == TranslationStatus.AUTO_TRANSLATED.name || it.status == TranslationStatus.APPROVED.name)
                    }
                    val failedNow = entries.count {
                        it.status == TranslationStatus.FAILED.name || it.status == TranslationStatus.NEEDS_REVIEW.name
                    }
                    val activePatchCount = patches.count { !it.reverted }
                    val zipPath = reg.exportedZipPath ?: proj?.lastExportedPath?.takeIf { File(it).exists() }

                    if (reg.isRunning || reg.isCompleted || reg.isPaused || reg.currentStageNumber > 0) {
                        reg.copy(
                            totalFiles = maxOf(reg.totalFiles, files.size),
                            translatedFilesCount = maxOf(reg.translatedFilesCount, doneFiles),
                            repairedFilesCount = maxOf(reg.repairedFilesCount, activePatchCount),
                            remainingFilesCount = if (reg.isRunning) reg.remainingFilesCount else remFiles,
                            succeededTranslations = maxOf(reg.succeededTranslations, succeededNow),
                            failedTranslations = if (reg.isRunning) reg.failedTranslations else failedNow,
                            exportedZipPath = zipPath
                        )
                    } else {
                        val isCpUnified = cp?.targetEntryIdsCsv == BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER
                        val isCpRunning = isCpUnified && cp?.status == TranslationCheckpointStatus.RUNNING
                        val isCpPaused = isCpUnified && cp?.status == TranslationCheckpointStatus.PAUSED
                        val isCpDone = isCpUnified && cp?.status == TranslationCheckpointStatus.COMPLETED
                        val fallbackPct = when {
                            isCpDone -> 100
                            isCpRunning || isCpPaused -> (cp?.processedCount ?: 0).coerceIn(0, 99)
                            entries.isNotEmpty() -> ((succeededNow * 100) / entries.size).coerceIn(0, 100)
                            else -> 0
                        }
                        UnifiedMissionState(
                            projectId = pid,
                            isRunning = isCpRunning,
                            isPaused = isCpPaused,
                            isCompleted = isCpDone,
                            currentStageNumber = if (isCpDone) 14 else if (isCpRunning || isCpPaused) 7 else 0,
                            totalStages = 14,
                            currentStageLabelAr = when {
                                isCpRunning -> cp?.statusMessage ?: "جاري التنفيذ الذكي بالخلفية…"
                                isCpPaused -> "متوقف مؤقتاً — يمكنك الاستكمال"
                                isCpDone -> "اكتملت المراحل الـ 14 للمشروع"
                                else -> "جاهز للتحليل والإصلاح والتعريب بضغطة واحدة"
                            },
                            projectStatusAr = cp?.statusMessage
                                ?: if (proj != null) "المشروع '${proj.modDisplayName.ifBlank { proj.archiveName }}' جاهز للتحليل والإصلاح والتعريب" else "استورد موداً للبدء",
                            overallPercent = fallbackPct,
                            totalFiles = files.size,
                            checkedFilesCount = files.size,
                            translatedFilesCount = doneFiles,
                            repairedFilesCount = activePatchCount,
                            remainingFilesCount = remFiles,
                            remainingStringsCount = entries.count {
                                it.status != TranslationStatus.APPROVED.name &&
                                    it.status != TranslationStatus.AUTO_TRANSLATED.name &&
                                    it.status != TranslationStatus.SKIPPED.name
                            },
                            succeededTranslations = succeededNow,
                            failedTranslations = failedNow,
                            needsInterventionErrors = cp?.lastError?.let { listOf(it) } ?: emptyList(),
                            exportedZipPath = zipPath,
                            finalAuditPassed = zipPath != null && failedNow == 0
                        )
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UnifiedMissionState())

    private val _banner = MutableStateFlow<UiBanner?>(null)
    val banner: StateFlow<UiBanner?> = _banner.asStateFlow()

    private val undoStack = ArrayDeque<EditAction>()
    private val redoStack = ArrayDeque<EditAction>()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var translationJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching {
                BackgroundTranslationController.resumeActiveWorkersIfNeeded(
                    getApplication(),
                    AppDatabase.getInstance(getApplication())
                )
            }
        }
        viewModelScope.launch {
            repository.observeAllProjects().collect { projects ->
                val currentId = _selectedProjectId.value
                if (projects.isNotEmpty() && currentId == null && !userClearedProject.get()) {
                    val latest = projects.maxByOrNull { it.updatedAtMillis } ?: projects.first()
                    selectProject(latest.id)
                }
            }
        }
    }

    fun clearBanner() {
        _banner.value = null
    }

    fun selectProject(projectId: String) {
        userClearedProject.set(false)
        _selectedProjectId.value = projectId
        _qualityReport.value = null
        _localizationAudit.value = null
        _arabicGameAudit.value = null
        _lastExportReport.value = null
        _comprehensiveReport.value = null
        _languageProfile.value = null
        _gameStructure.value = null
        _codeAnalysis.value = null
        _finalVerification.value = null
        _universalReport.value = null
        _devState.value = DevStudioState(
            benchmarkReport = _devState.value.benchmarkReport,
            devicePlan = _devState.value.devicePlan
        )
        _advancedState.update {
            AdvancedWorkspaceState(
                fuzzReport = it.fuzzReport,
                extensions = com.example.core.advanced.CommunityExtensionRegistry.listRegistered(),
                gameProfiles = com.example.core.advanced.GameRuleProfileRegistry.allProfiles()
            )
        }
        _browserSubDir.value = ""
        _browserSearchHits.value = emptyList()
        _openedFilePath.value = null
        _openedFileContent.value = ""
        _openedFileDiff.value = emptyList()
        localRunUpdatedAtMillis = 0L
        _localTranslationRun.value = TranslationRunState()
        undoStack.clear()
        redoStack.clear()
        refreshUndoRedoFlags()
        refreshLanguageProfile()
        refreshGameStructureAndCode()
        refreshBrowser()
    }

    fun refreshGameStructureAndCode() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching { repository.analyzeGameStructure(pid) }.onSuccess { _gameStructure.value = it }
            runCatching { repository.inspectProjectCode(pid, settings.value.toArabicCodeMode()) }.onSuccess { _codeAnalysis.value = it }
        }
    }

    fun refreshLanguageProfile() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.inspectLanguageProfile(pid, settings.value.toArabicCodeMode())
            }.onSuccess { profile ->
                _languageProfile.value = profile
            }
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            repository.deleteProject(projectId)
            if (_selectedProjectId.value == projectId) {
                val remaining = allProjects.value.filter { it.id != projectId }
                if (remaining.isNotEmpty()) {
                    selectProject(remaining.first().id)
                } else {
                    userClearedProject.set(true)
                    _selectedProjectId.value = null
                }
            }
            _banner.value = UiBanner("تم حذف المشروع وملفاته المؤقتة.")
        }
    }

    fun importZipFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val project = repository.importZipFromUri(uri) { progress ->
                    _importProgress.value = progress
                }
                selectProject(project.id)
                _importProgress.value = null
                _banner.value = UiBanner("تم استيراد ${project.modDisplayName.ifBlank { project.archiveName }} (${project.totalFiles} ملفاً) بنجاح.")
                if (settings.value.autoTranslateOnImport) {
                    delay(350)
                    startBatchTranslation(retryFailedOnly = false)
                }
            } catch (e: Exception) {
                _importProgress.value = null
                _banner.value = UiBanner("فشل استيراد الأرشيف: ${e.message}", isError = true)
            }
        }
    }

    fun importFolderFromTreeUri(treeUri: Uri) {
        viewModelScope.launch {
            try {
                val project = repository.importFolderFromTreeUri(treeUri) { progress ->
                    _importProgress.value = progress
                }
                selectProject(project.id)
                _importProgress.value = null
                _banner.value = UiBanner("تم استيراد مجلد المود ${project.modDisplayName.ifBlank { project.archiveName }} (${project.totalFiles} ملفاً).")
                if (settings.value.autoTranslateOnImport) {
                    delay(350)
                    startBatchTranslation(retryFailedOnly = false)
                }
            } catch (e: Exception) {
                _importProgress.value = null
                _banner.value = UiBanner("فشل استيراد مجلد المود: ${e.message}", isError = true)
            }
        }
    }

    fun importDemoMod() {
        viewModelScope.launch {
            try {
                val project = repository.importDemoMod { progress ->
                    _importProgress.value = progress
                }
                selectProject(project.id)
                _importProgress.value = null
                _banner.value = UiBanner("تم تحميل المود التجريبي ${project.archiveName} وتحليله بنجاح.")
            } catch (e: Exception) {
                _importProgress.value = null
                _banner.value = UiBanner("فشل تحميل المود التجريبي: ${e.message}", isError = true)
            }
        }
    }

    fun updateManualTranslation(entryId: Long, newText: String) {
        val current = projectEntries.value.find { it.id == entryId }
        val previous = current?.translatedText.orEmpty()
        if (current != null && previous != newText) {
            pushUndo(EditAction(current.projectId, entryId, previous, newText))
        }
        viewModelScope.launch {
            repository.updateManualTranslation(entryId, newText)
            if (current != null && previous.isNotBlank() && previous != newText && newText.isNotBlank()) {
                runCatching {
                    repository.recordTranslationFeedbackSafe(
                        sourceText = current.sourceText,
                        rejectedTranslation = previous,
                        correctedArabic = newText,
                        contextHint = current.keyName.orEmpty(),
                        filePath = current.filePath
                    )
                }
            }
        }
    }

    fun undoLastEdit() {
        val action = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(action)
        refreshUndoRedoFlags()
        viewModelScope.launch {
            repository.updateManualTranslation(action.entryId, action.beforeText, sourceType = "UNDO")
            _banner.value = UiBanner("تم التراجع عن التعديل الأخير.")
        }
    }

    fun redoLastEdit() {
        val action = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(action)
        refreshUndoRedoFlags()
        viewModelScope.launch {
            repository.updateManualTranslation(action.entryId, action.afterText, sourceType = "REDO")
            _banner.value = UiBanner("تمت إعادة تطبيق التعديل.")
        }
    }

    private fun pushUndo(action: EditAction) {
        if (undoStack.size >= 80) undoStack.removeFirst()
        undoStack.addLast(action)
        redoStack.clear()
        refreshUndoRedoFlags()
    }

    private fun refreshUndoRedoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun batchFindAndReplace(
        findText: String,
        replaceText: String,
        matchCase: Boolean,
        wholeWord: Boolean,
        targetEntryIds: Set<Long>? = null
    ) {
        val pid = _selectedProjectId.value ?: return
        if (findText.isBlank()) {
            _banner.value = UiBanner("أدخل النص المراد البحث عنه أولاً.", isError = true)
            return
        }
        viewModelScope.launch {
            val count = repository.batchFindAndReplace(
                projectId = pid,
                findText = findText,
                replaceText = replaceText,
                matchCase = matchCase,
                wholeWord = wholeWord,
                targetEntryIds = targetEntryIds
            )
            _banner.value = if (count > 0) {
                UiBanner("تم استبدال النص في $count ترجمة بنجاح.")
            } else {
                UiBanner("لم يتم العثور على تطابقات في الترجمات الحالية.")
            }
        }
    }

    fun approveEntry(entryId: Long) {
        viewModelScope.launch {
            repository.setEntryStatus(entryId, TranslationStatus.APPROVED)
        }
    }

    fun rejectEntry(entryId: Long) {
        viewModelScope.launch {
            repository.setEntryStatus(entryId, TranslationStatus.REJECTED)
        }
    }

    fun skipEntry(entryId: Long) {
        viewModelScope.launch {
            repository.setEntryStatus(entryId, TranslationStatus.SKIPPED)
        }
    }

    fun clearAllTranslations() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            repository.clearProjectTranslations(pid)
            _banner.value = UiBanner("تم مسح جميع الترجمات لهذا المشروع.")
        }
    }

    fun retranslateSingleEntry(entryId: Long) {
        viewModelScope.launch {
            val cfg = settings.value
            val result = repository.translateSingleEntryWithGoogle(
                entryId = entryId,
                timeoutSeconds = cfg.timeoutSeconds,
                maxRetries = cfg.maxRetries,
                settings = cfg
            )
            _banner.value = result.fold(
                onSuccess = { UiBanner(it) },
                onFailure = { UiBanner(it.message ?: "فشلت إعادة الترجمة", isError = true) }
            )
        }
    }

    fun testTranslationEngine(overrideSettings: TranslatorSettings? = null) {
        if (_isTestingEngine.value) return
        viewModelScope.launch {
            _isTestingEngine.value = true
            try {
                val targetSettings = overrideSettings ?: settings.value
                val res = repository.testTranslationEngine(targetSettings)
                _engineTestResult.value = res
                _perEngineTestResults.update { it + (res.engine to res) }
                _banner.value = UiBanner(res.detailMessage, isError = !res.success)
            } finally {
                _isTestingEngine.value = false
            }
        }
    }

    fun testSpecificEngine(engine: TranslationEngine, baseSettings: TranslatorSettings? = null) {
        if (engine in _testingEngines.value) return
        viewModelScope.launch {
            _testingEngines.update { it + engine }
            try {
                val effective = (baseSettings ?: settings.value).copy(engineName = engine.name)
                val res = repository.testTranslationEngine(effective)
                _perEngineTestResults.update { it + (engine to res) }
                if (engine.name == (baseSettings ?: settings.value).engineName) {
                    _engineTestResult.value = res
                }
                _banner.value = UiBanner(res.detailMessage, isError = !res.success)
            } finally {
                _testingEngines.update { it - engine }
            }
        }
    }

    fun startBatchTranslation(retryFailedOnly: Boolean, targetIds: Set<Long>? = null) {
        val pid = _selectedProjectId.value ?: return
        if (translationJob?.isActive == true) return

        translationJob = viewModelScope.launch {
            val cfg = settings.value
            val engineCfg = cfg.toEngineConfig()
            val allEntries = projectEntries.value
            val baseCandidates = allEntries.filter { e ->
                if (targetIds != null) {
                    e.id in targetIds
                } else if (e.status == TranslationStatus.APPROVED.name || e.status == TranslationStatus.SKIPPED.name) {
                    false
                } else if (retryFailedOnly) {
                    e.status == TranslationStatus.FAILED.name || e.status == TranslationStatus.NEEDS_REVIEW.name
                } else {
                    e.translatedText.isBlank() || e.status == TranslationStatus.FAILED.name
                }
            }
            val candidates = if (targetIds == null && !retryFailedOnly && cfg.onlyChangedFilesOnBatch) {
                repository.filterChangedFilesCandidates(pid, baseCandidates, onlyChangedFiles = true)
            } else {
                baseCandidates
            }

            if (candidates.isEmpty()) {
                _banner.value = UiBanner(
                    if (cfg.onlyChangedFilesOnBatch && baseCandidates.isNotEmpty())
                        "لا توجد ملفات متغيرة منذ آخر مسح — تخطّى المحرك الملفات غير المعدّلة."
                    else
                        "لا توجد نصوص مستهدفة للترجمة حالياً."
                )
                return@launch
            }

            val total = candidates.size
            val activeCount = engineCfg.orderedActiveEngines().size
            val engineModeLabel = "${engineCfg.multiEngineMode.labelAr} ($activeCount محركات)"
            val defaultModel = engineCfg.activeModelDisplayFor(engineCfg.engine, false)
            localRunUpdatedAtMillis = System.currentTimeMillis()
            _localTranslationRun.value = TranslationRunState(
                isRunning = true,
                totalQueued = total,
                processedInRun = 0,
                succeededInRun = 0,
                memoryHitsInRun = 0,
                statusMessage = "بدء الترجمة السريعة لـ $total نصاً عبر $engineModeLabel…",
                activeEngineName = engineCfg.engine.shortName,
                activeModelName = defaultModel
            )

            try {
                val summary = repository.translateEntriesHighSpeed(
                    projectId = pid,
                    candidates = candidates,
                    settings = cfg,
                    engineConfig = engineCfg,
                    isStopRequested = { !isActive || translationJob?.isActive != true },
                    onProgress = { snap ->
                        if (isActive && translationJob?.isActive == true) {
                            localRunUpdatedAtMillis = System.currentTimeMillis()
                            _localTranslationRun.value = TranslationRunState(
                                isRunning = true,
                                totalQueued = snap.totalQueued,
                                processedInRun = snap.processedCount,
                                fetchedInRun = snap.fetchedCount,
                                succeededInRun = snap.succeededCount,
                                needsReviewInRun = snap.needsReviewCount,
                                failedInRun = snap.failedCount,
                                memoryHitsInRun = snap.memoryHitsCount,
                                stringsPerMinute = snap.stringsPerMinute,
                                stringsPerSecond = snap.stringsPerSecond,
                                activeWorkersCount = snap.activeWorkersCount,
                                estimatedRemainingSeconds = snap.estimatedRemainingSeconds,
                                statusMessage = snap.statusMessage,
                                avgMsPerString = snap.avgMsPerString,
                                successfulRequests = snap.successfulRequests,
                                failedRequests = snap.failedRequests,
                                activeEngineName = snap.activeEngineName,
                                activeModelName = snap.activeModelName
                            )
                        }
                    }
                )

                localRunUpdatedAtMillis = System.currentTimeMillis()
                _localTranslationRun.value = TranslationRunState(
                    isRunning = false,
                    totalQueued = summary.totalQueued,
                    processedInRun = summary.processedCount,
                    fetchedInRun = summary.fetchedCount,
                    succeededInRun = summary.succeededCount,
                    needsReviewInRun = summary.needsReviewCount,
                    failedInRun = summary.failedCount,
                    memoryHitsInRun = summary.memoryHitsCount,
                    stringsPerMinute = summary.stringsPerMinute,
                    stringsPerSecond = summary.stringsPerSecond,
                    activeWorkersCount = 0,
                    estimatedRemainingSeconds = 0L,
                    statusMessage = summary.statusMessage,
                    avgMsPerString = summary.avgMsPerString,
                    successfulRequests = summary.successfulRequests,
                    failedRequests = summary.failedRequests,
                    activeEngineName = summary.activeEngineName,
                    activeModelName = summary.activeModelName
                )
                _banner.value = UiBanner(
                    summary.statusMessage,
                    isError = summary.failedCount > 0 && summary.succeededCount == 0
                )
            } catch (_: CancellationException) {
                localRunUpdatedAtMillis = System.currentTimeMillis()
                _localTranslationRun.update {
                    it.copy(
                        isRunning = false,
                        activeWorkersCount = 0,
                        stringsPerMinute = 0.0,
                        stringsPerSecond = 0.0,
                        estimatedRemainingSeconds = 0L,
                        statusMessage = "تم إيقاف الترجمة بأمان. حُفظت الدفعات المنجزة (${it.succeededInRun}) ويمكن استكمال المتبقي لاحقاً."
                    )
                }
            } catch (e: Exception) {
                localRunUpdatedAtMillis = System.currentTimeMillis()
                _localTranslationRun.update {
                    it.copy(
                        isRunning = false,
                        activeWorkersCount = 0,
                        stringsPerMinute = 0.0,
                        stringsPerSecond = 0.0,
                        estimatedRemainingSeconds = 0L,
                        statusMessage = "توقفت الترجمة: ${e.message}. الدفعات السابقة محفوظة."
                    )
                }
            }
        }
    }

    fun startBackgroundTranslation(retryFailedOnly: Boolean, targetIds: Set<Long>? = null) {
        val pid = _selectedProjectId.value ?: return
        localRunUpdatedAtMillis = System.currentTimeMillis()
        _localTranslationRun.update {
            it.copy(
                isRunning = true,
                statusMessage = "تمت جدولة الترجمة بالخلفية (WorkManager) — جاري التشغيل…"
            )
        }
        viewModelScope.launch {
            runCatching {
                BackgroundTranslationController.seedQueuedCheckpoint(
                    db = AppDatabase.getInstance(getApplication()),
                    projectId = pid,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIds = targetIds
                )
            }
            BackgroundTranslationController.enqueueTranslation(
                context = getApplication(),
                projectId = pid,
                retryFailedOnly = retryFailedOnly,
                targetEntryIds = targetIds
            )
            _banner.value = UiBanner("بدأت الترجمة بالخلفية (WorkManager) مع إشعار حي ونقطة استئناف.")
        }
    }

    fun pauseBackgroundTranslation() {
        val pid = _selectedProjectId.value ?: return
        val job = translationJob
        translationJob = null
        job?.cancel()
        localRunUpdatedAtMillis = System.currentTimeMillis()
        _localTranslationRun.update {
            it.copy(
                isRunning = false,
                stringsPerMinute = 0.0,
                estimatedRemainingSeconds = 0L,
                statusMessage = "تم إيقاف الترجمة مؤقتاً — يمكنك الاستكمال من نفس النقطة."
            )
        }
        viewModelScope.launch {
            BackgroundTranslationController.pause(
                getApplication(),
                AppDatabase.getInstance(getApplication()),
                pid
            )
            _banner.value = UiBanner("تم إيقاف الترجمة مؤقتاً وحفظ نقطة التوقف.")
        }
    }

    fun resumeBackgroundTranslation() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            BackgroundTranslationController.resume(
                getApplication(),
                AppDatabase.getInstance(getApplication()),
                pid
            )
            _banner.value = UiBanner("تم استئناف الترجمة من نقطة التوقف المحفوظة.")
        }
    }

    fun cancelBackgroundTranslation() {
        val pid = _selectedProjectId.value ?: return
        val job = translationJob
        translationJob = null
        job?.cancel()
        localRunUpdatedAtMillis = System.currentTimeMillis()
        _localTranslationRun.update {
            it.copy(
                isRunning = false,
                stringsPerMinute = 0.0,
                estimatedRemainingSeconds = 0L,
                statusMessage = "تم إلغاء الدفعة مع حفظ جميع الترجمات المنجزة."
            )
        }
        viewModelScope.launch {
            BackgroundTranslationController.cancel(
                getApplication(),
                AppDatabase.getInstance(getApplication()),
                pid
            )
            _banner.value = UiBanner("تم إلغاء الدفعة مع حفظ جميع الترجمات المنجزة.")
        }
    }

    fun stopTranslation() {
        val job = translationJob
        translationJob = null
        job?.cancel()
        localRunUpdatedAtMillis = System.currentTimeMillis()
        _localTranslationRun.update {
            it.copy(
                isRunning = false,
                stringsPerMinute = 0.0,
                estimatedRemainingSeconds = 0L,
                statusMessage = "تم إيقاف الترجمة بأمان. حُفظت الدفعات المنجزة (${it.succeededInRun})."
            )
        }
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            val db = AppDatabase.getInstance(getApplication())
            val cp = db.translationCheckpointDao().getCheckpoint(pid)
            if (cp?.status == TranslationCheckpointStatus.RUNNING) {
                BackgroundTranslationController.pause(getApplication(), db, pid)
                _banner.value = UiBanner("تم إيقاف الترجمة مؤقتاً وحفظ نقطة التوقف.")
            } else {
                BackgroundTranslationController.cancelWork(getApplication(), pid)
                _banner.value = UiBanner("تم إيقاف الترجمة بأمان.")
            }
        }
    }

    fun saveSettings(updated: TranslatorSettings) {
        viewModelScope.launch {
            repository.configStore.updateSettings(updated)
            refreshLanguageProfile()
            _banner.value = UiBanner("تم حفظ إعدادات محرك الترجمة والواجهة بنجاح.")
        }
    }

    fun setUiFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.85f, 1.35f)
        viewModelScope.launch {
            repository.configStore.updateSettings(settings.value.copy(uiFontScale = clamped))
        }
    }

    fun resetSettingsToDefault() {
        viewModelScope.launch {
            repository.configStore.resetToDefaults()
            _banner.value = UiBanner("تمت استعادة الإعدادات الافتراضية.")
        }
    }

    fun runQualityInspection() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _qualityReport.value = repository.runQualityInspection(pid)
        }
    }

    fun runArabicGameAudit() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                _arabicGameAudit.value = repository.runArabicGameAudit(pid)
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل فحص دعم العربية للعبة: ${e.message}", isError = true)
            }
        }
    }

    fun runLocalizationAudit() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                _localizationAudit.value = repository.runLocalizationAudit(pid)
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل تدقيق مفاتيح getText: ${e.message}", isError = true)
            }
        }
    }

    fun exportCsvToUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val csv = repository.exportCsvString(pid)
                writeUriText(uri, csv)
                _banner.value = UiBanner("تم تصدير ملف CSV للتحرير الخارجي.")
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل تصدير CSV: ${e.message}", isError = true)
            }
        }
    }

    fun importCsvFromUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val txt = readUriText(uri)
                val r = repository.importCsvString(pid, txt)
                _banner.value = UiBanner(
                    "استيراد CSV: طُبّق ${r.appliedUpdates.size} | تعارضات محفوظة ${r.conflicts} | هوية غير مطابقة ${r.identityMismatches}"
                )
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل استيراد CSV: ${e.message}", isError = true)
            }
        }
    }

    fun exportMemoryToUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val json = repository.exportMemoryJsonString(pid)
                writeUriText(uri, json)
                _banner.value = UiBanner("تم تصدير ذاكرة الترجمات JSON.")
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل تصدير الذاكرة: ${e.message}", isError = true)
            }
        }
    }

    fun importMemoryFromUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val txt = readUriText(uri)
                val r = repository.importMemoryJsonString(pid, txt)
                _banner.value = UiBanner(
                    "استيراد الذاكرة: طُبّق ${r.appliedUpdates.size} | تعارضات متجاهلة ${r.ignoredConflicts}"
                )
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل استيراد الذاكرة: ${e.message}", isError = true)
            }
        }
    }

    fun exportSessionBackupToUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val json = repository.exportSessionBackupJsonString(pid)
                writeUriText(uri, json)
                _banner.value = UiBanner("تم إنشاء نسخة احتياطية كاملة للجلسة.")
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل حفظ النسخة الاحتياطية: ${e.message}", isError = true)
            }
        }
    }

    fun restoreSessionBackupFromUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            try {
                val txt = readUriText(uri)
                val r = repository.restoreSessionBackupJsonString(pid, txt)
                _banner.value = UiBanner(
                    "تمت استعادة ${r.appliedUpdates.size} ترجمة (صفوف غير مطابقة: ${r.invalidRows})."
                )
            } catch (e: Exception) {
                _banner.value = UiBanner("فشلت استعادة الجلسة: ${e.message}", isError = true)
            }
        }
    }

    fun buildAndSaveProjectZip(
        allowPartial: Boolean,
        createArabicFolder: Boolean,
        overwriteArabicConflicts: Boolean,
        shapeArabicForGame: Boolean = false,
        visualRtlForGame: Boolean = true,
        onReadyToShareOrSave: (File) -> Unit = {}
    ) {
        val pid = _selectedProjectId.value ?: return
        val currentSettings = settings.value
        viewModelScope.launch {
            try {
                val exportOpts = ExportOptions(
                    allowPartial = allowPartial,
                    createArabicFolder = createArabicFolder,
                    overwriteExistingArabicConflicts = overwriteArabicConflicts,
                    shapeArabicForGame = shapeArabicForGame,
                    visualRtlForGame = visualRtlForGame,
                    arabicCodeMode = currentSettings.toArabicCodeMode(),
                    generateLanguageTxt = currentSettings.generateLanguageTxt,
                    externalizeLuaStringsToTranslate = currentSettings.externalizeLuaToTranslate
                )
                val report = repository.exportProjectZip(
                    projectId = pid,
                    options = exportOpts
                )
                val releaseVerify = repository.verifyReleasePackageZip(
                    projectId = pid,
                    zipFile = report.outputZipFile,
                    options = exportOpts,
                    resolvedArabicCode = report.resolvedArabicCode
                )
                _lastExportReport.value = report
                _advancedState.update { it.copy(releaseVerification = releaseVerify) }
                _comprehensiveReport.value = repository.buildComprehensiveReport(pid, report)
                refreshLanguageProfile()
                val extMsg = if (report.externalizedLuaKeysCount > 0) {
                    " · مفاتيح Lua المحولة: ${report.externalizedLuaKeysCount}"
                } else ""
                if (releaseVerify.verified) {
                    _banner.value = UiBanner("تم بناء ZIP المعرّب (${report.resolvedArabicCode}$extMsg) وإعادة فتحه للتحقق من CRC32 والهيكل (${releaseVerify.entryCount} ملفاً).")
                } else {
                    _banner.value = UiBanner("بُني ZIP لكن التحقق رصد ملاحظة: ${releaseVerify.summaryAr}", isError = true)
                }
                onReadyToShareOrSave(report.outputZipFile)
            } catch (e: Exception) {
                _banner.value = UiBanner("تعذر إنشاء ZIP: ${e.message}", isError = true)
            }
        }
    }

    fun writeExportedZipToUri(uri: Uri) {
        val activeProjectId = currentProject.value?.id
        val unifiedZip = unifiedMissionState.value
            .takeIf { activeProjectId == null || it.projectId == activeProjectId }
            ?.exportedZipPath
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
        val projectZip = currentProject.value?.lastExportedPath
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
        val manualZip = _lastExportReport.value?.outputZipFile
            ?.takeIf { it.exists() && it.length() > 0L }

        val file = listOfNotNull(unifiedZip, projectZip, manualZip)
            .maxByOrNull { it.lastModified() }
            ?: run {
                _banner.value = UiBanner("لم يُنشأ ملف ZIP نهائي صالح بعد؛ شغّل التحليل والتعريب أولاً.", isError = true)
                return
            }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("تعذر فتح مسار الحفظ المختار.")
                out.use { dst ->
                    file.inputStream().buffered().use { src -> src.copyTo(dst) }
                }
                _banner.value = UiBanner("تم حفظ ملف ZIP المعرّب (${file.name}) في الجهاز بنجاح.")
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل حفظ الملف: ${e.message}", isError = true)
            }
        }
    }

    fun refreshComprehensiveReport() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _comprehensiveReport.value = repository.buildComprehensiveReport(pid, _lastExportReport.value)
        }
    }

    fun exportReportToUri(uri: Uri, asJson: Boolean) {
        val pid = _selectedProjectId.value ?: return
        val report = _comprehensiveReport.value ?: return
        viewModelScope.launch {
            try {
                val content = if (asJson) {
                    val adv = _advancedState.value
                    repository.buildExtendedJsonReport(
                        projectId = pid,
                        lastExportReport = _lastExportReport.value,
                        evidenceReport = adv.evidenceReport,
                        releaseVerification = adv.releaseVerification,
                        integrityReport = adv.integrityReport
                    )
                } else {
                    report.toPlainText()
                }
                writeUriText(uri, content)
                _banner.value = UiBanner("تم تصدير التقرير الشامل بصيغة ${if (asJson) "JSON" else "TXT"}.")
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل تصدير التقرير: ${e.message}", isError = true)
            }
        }
    }

    private suspend fun readUriText(uri: Uri): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("تعذر قراءة الملف المختار.")
        input.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private suspend fun writeUriText(uri: Uri, content: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val output = getApplication<Application>().contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("تعذر الكتابة إلى المسار المختار.")
        output.bufferedWriter(StandardCharsets.UTF_8).use { it.write(content) }
    }

    // ---- File & ZIP & SAF Browser Actions ----

    fun setBrowserMode(mode: BrowserSourceMode) {
        _browserMode.value = mode
        _browserSubDir.value = ""
        _browserSearchHits.value = emptyList()
        _openedFilePath.value = null
        _openedFileContent.value = ""
        _openedFileDiff.value = emptyList()
        _openedSafDocUri.value = null
        refreshBrowser()
    }

    fun setBrowserOnlyLangFiles(onlyLang: Boolean) {
        _browserOnlyLangFiles.value = onlyLang
        refreshBrowser()
    }

    fun refreshBrowser() {
        val pid = _selectedProjectId.value
        val mode = _browserMode.value
        val subDir = _browserSubDir.value
        val onlyLang = _browserOnlyLangFiles.value
        viewModelScope.launch {
            runCatching {
                when (mode) {
                    BrowserSourceMode.WORKSPACE -> {
                        if (pid == null) emptyList() else repository.listWorkspaceDirectory(pid, subDir, onlyLang)
                    }
                    BrowserSourceMode.ZIP_ARCHIVE -> {
                        if (pid == null) emptyList() else repository.listSourceZipEntries(pid, subDir, onlyLang)
                    }
                    BrowserSourceMode.SAF_FOLDER -> {
                        val tree = _openedSafTreeUri.value ?: return@runCatching emptyList()
                        val docId = _safPathStack.value.lastOrNull()?.first
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            ModFileBrowserEngine.listSafDirectory(getApplication(), tree, docId, onlyLang)
                        }
                    }
                }
            }.onSuccess { nodes ->
                _browserNodes.value = nodes
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر استعراض المجلد: ${err.message}", isError = true)
            }
        }
    }

    fun navigateBrowserTo(subDir: String) {
        _browserSubDir.value = subDir
        refreshBrowser()
    }

    fun navigateBrowserUp() {
        if (_browserMode.value == BrowserSourceMode.SAF_FOLDER) {
            val stack = _safPathStack.value
            if (stack.size > 1) {
                _safPathStack.value = stack.dropLast(1)
                refreshBrowser()
            }
            return
        }
        val cur = _browserSubDir.value
        if (cur.isEmpty()) return
        _browserSubDir.value = if (cur.contains('/')) cur.substringBeforeLast('/') else ""
        refreshBrowser()
    }

    fun openSafFolder(treeUri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            getApplication<Application>().contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        _openedSafTreeUri.value = treeUri
        _safPathStack.value = listOf(null to (treeUri.lastPathSegment?.substringAfterLast(':') ?: "مجلد SAF"))
        _browserMode.value = BrowserSourceMode.SAF_FOLDER
        refreshBrowser()
    }

    fun enterSafDirectory(node: BrowserNode) {
        val docId = node.documentId ?: return
        _safPathStack.value = _safPathStack.value + (docId to node.name)
        refreshBrowser()
    }

    fun openBrowserNodeFile(node: BrowserNode) {
        if (node.isDirectory) {
            if (_browserMode.value == BrowserSourceMode.SAF_FOLDER) enterSafDirectory(node)
            else navigateBrowserTo(node.relativePath)
            return
        }
        val pid = _selectedProjectId.value
        viewModelScope.launch {
            runCatching {
                when (_browserMode.value) {
                    BrowserSourceMode.WORKSPACE -> {
                        require(pid != null)
                        val content = repository.readWorkspaceFile(pid, node.relativePath)
                        val diff = repository.computeWorkspaceFileDiff(pid, node.relativePath)
                        Triple(node.relativePath, content, diff)
                    }
                    BrowserSourceMode.ZIP_ARCHIVE -> {
                        require(pid != null)
                        val content = repository.readSourceZipEntry(pid, node.relativePath)
                        Triple(node.relativePath, content, emptyList())
                    }
                    BrowserSourceMode.SAF_FOLDER -> {
                        val docUri = node.documentUri ?: throw IllegalStateException("مسار SAF غير متاح.")
                        _openedSafDocUri.value = docUri
                        val content = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            ModFileBrowserEngine.readSafDocumentText(getApplication(), docUri)
                        }
                        Triple(node.name, content, emptyList())
                    }
                }
            }.onSuccess { (path, txt, diff) ->
                _openedFilePath.value = path
                _openedFileContent.value = txt
                _openedFileDiff.value = diff
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر فتح الملف: ${err.message}", isError = true)
            }
        }
    }

    fun saveOpenedBrowserFile(newContent: String) {
        val path = _openedFilePath.value ?: return
        viewModelScope.launch {
            runCatching {
                when (_browserMode.value) {
                    BrowserSourceMode.WORKSPACE -> {
                        val pid = _selectedProjectId.value ?: throw IllegalStateException("المشروع غير محدد.")
                        repository.saveWorkspaceFileWithBackup(pid, path, newContent)
                        _openedFileDiff.value = repository.computeWorkspaceFileDiff(pid, path)
                    }
                    BrowserSourceMode.SAF_FOLDER -> {
                        val docUri = _openedSafDocUri.value ?: throw IllegalStateException("ملف SAF غير محدد.")
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            ModFileBrowserEngine.writeSafDocumentText(getApplication(), docUri, newContent)
                        }
                    }
                    BrowserSourceMode.ZIP_ARCHIVE -> {
                        throw IllegalStateException("أرشيف ZIP المصدر للعرض فقط؛ عدّل الملف في تبويب ملفات المشروع.")
                    }
                }
                _openedFileContent.value = newContent
            }.onSuccess {
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner("تم حفظ الملف '$path' مع نسخة احتياطية آمنة.")
            }.onFailure { err ->
                _banner.value = UiBanner("فشل حفظ الملف: ${err.message}", isError = true)
            }
        }
    }

    fun restoreOpenedFileBackup() {
        val pid = _selectedProjectId.value ?: return
        val path = _openedFilePath.value ?: return
        viewModelScope.launch {
            val ok = repository.restoreWorkspaceFileBackup(pid, path)
            if (ok) {
                _openedFileContent.value = repository.readWorkspaceFile(pid, path)
                _openedFileDiff.value = repository.computeWorkspaceFileDiff(pid, path)
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner("تمت استعادة النسخة الاحتياطية للملف '$path'.")
            } else {
                _banner.value = UiBanner("لا توجد نسخة احتياطية سابقة لهذا الملف.", isError = true)
            }
        }
    }

    fun createBrowserFolder(folderName: String) {
        viewModelScope.launch {
            runCatching {
                when (_browserMode.value) {
                    BrowserSourceMode.WORKSPACE -> {
                        val pid = _selectedProjectId.value ?: throw IllegalStateException("لا يوجد مود مفتوح.")
                        repository.createWorkspaceFolder(pid, _browserSubDir.value, folderName)
                    }
                    BrowserSourceMode.SAF_FOLDER -> {
                        val tree = _openedSafTreeUri.value ?: throw IllegalStateException("اختر مجلد SAF أولاً.")
                        val parentDoc = _safPathStack.value.lastOrNull()?.first
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            ModFileBrowserEngine.createSafSubfolder(getApplication(), tree, parentDoc, folderName)
                        }
                    }
                    BrowserSourceMode.ZIP_ARCHIVE -> {
                        throw IllegalStateException("لا يمكن إنشاء مجلد داخل عرض ZIP للقراءة فقط.")
                    }
                }
            }.onSuccess {
                refreshBrowser()
                _banner.value = UiBanner("تم إنشاء المجلد '$folderName'.")
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر إنشاء المجلد: ${err.message}", isError = true)
            }
        }
    }

    fun copyOrMoveSelectedFiles(relPaths: List<String>, destSubDir: String, move: Boolean) {
        val pid = _selectedProjectId.value ?: return
        if (relPaths.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                if (move) repository.moveWorkspaceFiles(pid, relPaths, destSubDir)
                else repository.copyWorkspaceFiles(pid, relPaths, destSubDir)
            }.onSuccess { cnt ->
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner(if (move) "تم نقل $cnt ملفاً مع نسخ احتياطي." else "تم نسخ $cnt ملفاً إلى '$destSubDir'.")
            }.onFailure { err ->
                _banner.value = UiBanner("تعذرت العملية: ${err.message}", isError = true)
            }
        }
    }

    fun replaceOpenedWorkspaceFile(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        val path = _openedFilePath.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.replaceWorkspaceFileFromUri(pid, path, uri)
                _openedFileContent.value = repository.readWorkspaceFile(pid, path)
                _openedFileDiff.value = repository.computeWorkspaceFileDiff(pid, path)
            }.onSuccess {
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner("تم استبدال '$path' بالملف الجديد مع حفظ نسخة احتياطية.")
            }.onFailure { err ->
                _banner.value = UiBanner("فشل الاستبدال: ${err.message}", isError = true)
            }
        }
    }

    fun searchInBrowserFiles(query: String) {
        val pid = _selectedProjectId.value ?: return
        val onlyLang = _browserOnlyLangFiles.value
        viewModelScope.launch {
            runCatching {
                when (_browserMode.value) {
                    BrowserSourceMode.WORKSPACE -> repository.searchInsideWorkspace(pid, query, onlyLang)
                    BrowserSourceMode.ZIP_ARCHIVE -> repository.searchSourceZip(pid, query, onlyLang)
                    BrowserSourceMode.SAF_FOLDER -> emptyList()
                }
            }.onSuccess { hits ->
                _browserSearchHits.value = hits
                if (query.isNotBlank() && hits.isEmpty()) {
                    _banner.value = UiBanner("لم يُعثر على '$query' داخل الملفات.")
                }
            }
        }
    }

    fun openSearchHit(hit: FileTextSearchHit) {
        openBrowserNodeFile(
            BrowserNode(
                name = hit.relativePath.substringAfterLast('/'),
                relativePath = hit.relativePath,
                isDirectory = false,
                sizeBytes = 0L,
                extension = hit.relativePath.substringAfterLast('.', "").lowercase(),
                isLanguageFile = hit.isLanguageFile
            )
        )
    }

    fun closeOpenedBrowserFile() {
        _openedFilePath.value = null
        _openedFileContent.value = ""
        _openedFileDiff.value = emptyList()
        _openedSafDocUri.value = null
    }

    // ---- Code Repair & Final Verification Actions ----

    fun inspectProjectCode() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.inspectProjectCode(pid, settings.value.toArabicCodeMode())
            }.onSuccess { report ->
                _codeAnalysis.value = report
                _banner.value = UiBanner(report.summaryAr)
            }.onFailure { err ->
                _banner.value = UiBanner("فشل فحص الأكواد: ${err.message}", isError = true)
            }
        }
    }

    fun applySingleCodeFix(issue: CodeIssue) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.applyCodeIssueFix(pid, issue, settings.value.toArabicCodeMode())
            }.onSuccess { patch ->
                refreshGameStructureAndCode()
                refreshLanguageProfile()
                refreshBrowser()
                _banner.value = UiBanner(patch.summaryAr)
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر تطبيق الإصلاح: ${err.message}", isError = true)
            }
        }
    }

    fun applyAllSafeCodeFixes() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.applyAllCodeFixes(pid, settings.value.toArabicCodeMode())
            }.onSuccess { patches ->
                refreshGameStructureAndCode()
                refreshLanguageProfile()
                refreshBrowser()
                _banner.value = if (patches.isNotEmpty()) {
                    UiBanner("تم تطبيق ${patches.size} إصلاحاً آمناً مع نسخ احتياطية وسجل فروقات.")
                } else {
                    UiBanner("الكود نظيف حالياً أو لا توجد مشاكل قابلة للإصلاح الآمن.")
                }
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر الإصلاح الجماعي: ${err.message}", isError = true)
            }
        }
    }

    fun revertCodePatch(patchId: Long) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            val ok = repository.revertCodePatch(pid, patchId)
            if (ok) {
                refreshGameStructureAndCode()
                refreshLanguageProfile()
                refreshBrowser()
                _banner.value = UiBanner("تمت استعادة النسخة الأصلية قبل التعديل.")
            } else {
                _banner.value = UiBanner("تعذر التراجع عن هذا التعديل.", isError = true)
            }
        }
    }

    fun runFinalVerification() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.runFinalVerification(pid, settings.value.toArabicCodeMode())
            }.onSuccess { report ->
                _finalVerification.value = report
                _banner.value = UiBanner(report.summaryAr, isError = !report.overallReadyForExport)
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر تشغيل الفحص النهائي: ${err.message}", isError = true)
            }
        }
    }

    // ---- Universal AI Mod Localization Engine Orchestrator ----

    fun setPipelineMode(mode: LocalizationPipelineMode) {
        _pipelineMode.value = mode
    }

    fun runUniversalOrchestrator(runStressTest: Boolean = false) {
        val pid = _selectedProjectId.value ?: return
        if (_isRunningUniversal.value) return
        viewModelScope.launch {
            _isRunningUniversal.value = true
            try {
                val report = repository.runUniversalOrchestrator(
                    projectId = pid,
                    mode = _pipelineMode.value,
                    arabicCodeMode = settings.value.toArabicCodeMode(),
                    runStressTest = runStressTest
                )
                _universalReport.value = report
                _banner.value = UiBanner(report.summaryAr, isError = !report.overallSuccess)
            } catch (e: Exception) {
                _banner.value = UiBanner("فشل تشغيل المحرك الشامل: ${e.message}", isError = true)
            } finally {
                _isRunningUniversal.value = false
            }
        }
    }

    fun runAdaptiveOfflinePreparation() {
        val pid = _selectedProjectId.value ?: return
        if (_isRunningUniversal.value) return
        viewModelScope.launch {
            _isRunningUniversal.value = true
            try {
                val (appliedCount, report) = repository.runAdaptiveOfflinePreparation(
                    projectId = pid,
                    mode = _pipelineMode.value,
                    arabicCodeMode = settings.value.toArabicCodeMode()
                )
                _universalReport.value = report
                _banner.value = UiBanner(
                    if (appliedCount > 0) {
                        "تجهيز الذاكرة التكيفي: طُبّقت $appliedCount مطابقة محلية دون إنترنت وتُحدّث تقرير المحركات."
                    } else {
                        "لا توجد مطابقات معلقة جديدة في الذاكرة المحلية؛ تم تحديث تشخيص المحرك الشامل."
                    }
                )
            } catch (e: Exception) {
                _banner.value = UiBanner("تعذر تشغيل التجهيز التكيفي: ${e.message}", isError = true)
            } finally {
                _isRunningUniversal.value = false
            }
        }
    }

    fun runStressBenchmark() {
        viewModelScope.launch {
            runCatching {
                repository.runStressBenchmark()
            }.onSuccess { res ->
                _stressTestResult.value = res
                _banner.value = UiBanner(res.notesAr, isError = !res.allValidationsPassed)
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر تشغيل اختبار الضغط: ${err.message}", isError = true)
            }
        }
    }

    // ---- Advanced Intelligence, Diagnostics, Recovery, Sandbox, SDK, Fuzz & Multi-Format Reports ----

    fun runAdvancedModScan() {
        val pid = _selectedProjectId.value ?: return
        val cfg = settings.value
        viewModelScope.launch {
            runCatching {
                val loadOrder = repository.analyzeLoadOrder(pid)
                val graph = repository.analyzeBehaviorAndGraph(pid)
                val dyn = repository.scanDynamicStrings(pid)
                val mixed = repository.scanMixedLanguages(pid)
                val conflicts = repository.detectCrossFileConflicts(pid)
                val contexts = repository.reconstructContexts(pid)
                val dupClusters = repository.detectDuplicateClusters(pid)
                val tone = repository.analyzeToneConsistency(pid, cfg.arabicStyle())
                val evidence = repository.evaluateTranslationEvidence(pid, cfg.toArabicCodeMode())
                val terms = repository.buildTerminologyClusters(pid)
                val formats = repository.inspectHiddenAndUnknownFormats(pid)
                val depsLic = repository.scanExternalDepsAndLicenses(pid)
                val integrity = repository.buildIntegritySnapshot(pid)
                val sandbox = repository.buildPreviewSandbox(pid)
                val (resProfile, _) = repository.profileAndCleanResources(pid, cleanTempCache = false)

                _advancedState.update {
                    it.copy(
                        loadOrderReport = loadOrder,
                        behaviorAndGraph = graph,
                        dynamicStrings = dyn,
                        mixedLanguages = mixed,
                        crossFileConflicts = conflicts,
                        reconstructedContexts = contexts,
                        duplicateClusters = dupClusters,
                        toneReport = tone,
                        evidenceReport = evidence,
                        terminologyClusters = terms,
                        formatFingerprints = formats,
                        externalDeps = depsLic.externalDeps,
                        licenseFindings = depsLic.licenses,
                        integrityReport = integrity,
                        previewSandbox = sandbox,
                        resourceProfile = resProfile,
                        gameProfiles = com.example.core.advanced.GameRuleProfileRegistry.allProfiles(),
                        extensions = com.example.core.advanced.CommunityExtensionRegistry.listRegistered()
                    )
                }
                loadOrder to evidence
            }.onSuccess { (lo, ev) ->
                _banner.value = UiBanner("تم الفحص الهندسي العميق: ${lo.summaryAr} | ${ev.summaryAr}")
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر إتمام الفحص الهندسي: ${err.message}", isError = true)
            }
        }
    }

    fun compareWithUpdatedZipUri(newZipUri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.compareWithUpdatedZipUri(pid, newZipUri) { prog ->
                    _importProgress.value = prog
                }
            }.onSuccess { outcome ->
                _importProgress.value = null
                selectProject(outcome.newProject.id)
                _advancedState.update { it.copy(updateDiffReport = outcome.diffReport) }
                _banner.value = UiBanner("تحديث المود: ${outcome.diffReport.summaryAr}")
            }.onFailure { err ->
                _importProgress.value = null
                _banner.value = UiBanner("فشل مقارنة التحديث: ${err.message}", isError = true)
            }
        }
    }

    fun applySafeCrossFileConflict(conflict: com.example.core.advanced.CrossFileConflictItem) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                val applied = repository.applySafeConflictResolution(pid, conflict)
                val refreshed = repository.detectCrossFileConflicts(pid)
                applied to refreshed
            }.onSuccess { (cnt, list) ->
                _advancedState.update { it.copy(crossFileConflicts = list) }
                _banner.value = UiBanner("تم تطبيق التوحيد الآمن على $cnt نصاً بموافقتك.")
            }.onFailure { err ->
                _banner.value = UiBanner(err.message ?: "تعذر تطبيق المعالجة.", isError = true)
            }
        }
    }

    fun analyzeRuntimeLogText(logText: String) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.analyzeRuntimeLog(pid, logText)
            }.onSuccess { rep ->
                _advancedState.update { it.copy(runtimeDiagnostics = rep) }
                _banner.value = UiBanner(rep.summaryAr)
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر تحليل سجل اللعبة: ${err.message}", isError = true)
            }
        }
    }

    fun importRuntimeLogUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                readUriText(uri)
            }.onSuccess { txt ->
                analyzeRuntimeLogText(txt)
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر قراءة ملف السجل: ${err.message}", isError = true)
            }
        }
    }

    fun runEvidenceCheck() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.evaluateTranslationEvidence(pid, settings.value.toArabicCodeMode())
            }.onSuccess { ev ->
                _advancedState.update { it.copy(evidenceReport = ev) }
                _banner.value = UiBanner(ev.summaryAr, isError = ev.failedCount > 0)
            }
        }
    }

    fun applyApprovedTerminology(
        cluster: com.example.core.advanced.TerminologyTermCluster,
        preferredArabic: String
    ) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                val updated = repository.applyApprovedTerminology(pid, cluster, preferredArabic)
                val refreshed = repository.buildTerminologyClusters(pid)
                updated to refreshed
            }.onSuccess { (cnt, clusters) ->
                _advancedState.update { it.copy(terminologyClusters = clusters) }
                _banner.value = UiBanner("تم توحيد المصطلح في $cnt موقعاً متطابق السياق.")
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر توحيد المصطلح: ${err.message}", isError = true)
            }
        }
    }

    fun revertSingleOperation(operationId: Long) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            val ok = repository.revertSingleOperation(pid, operationId)
            if (ok) {
                refreshGameStructureAndCode()
                refreshBrowser()
                _banner.value = UiBanner("تم التراجع عن العملية المحددة فقط مع حفظ باقي أعمال المشروع.")
            } else {
                _banner.value = UiBanner("تعذر التراجع عن هذه العملية.", isError = true)
            }
        }
    }

    fun buildPreviewSandbox() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                repository.buildPreviewSandbox(pid)
            }.onSuccess { sb ->
                _advancedState.update { it.copy(previewSandbox = sb) }
                _banner.value = UiBanner(sb.summaryAr)
            }
        }
    }

    fun cleanTempCacheAndProfile() {
        val pid = _selectedProjectId.value
        viewModelScope.launch {
            runCatching {
                repository.profileAndCleanResources(pid, cleanTempCache = true)
            }.onSuccess { (prof, deleted) ->
                _advancedState.update { it.copy(resourceProfile = prof) }
                _banner.value = UiBanner("تم تنظيف $deleted ملفاً مؤقتاً · ${prof.recommendationAr}")
            }
        }
    }

    fun runParserFuzzSuite() {
        viewModelScope.launch {
            runCatching {
                repository.runParserFuzzSuite()
            }.onSuccess { res ->
                _advancedState.update { it.copy(fuzzReport = res) }
                _banner.value = UiBanner(res.summaryAr, isError = res.failedCases > 0)
            }
        }
    }

    fun toggleExtension(extId: String, enabled: Boolean) {
        com.example.core.advanced.CommunityExtensionRegistry.setExtensionEnabled(extId, enabled)
        _advancedState.update {
            it.copy(
                extensions = com.example.core.advanced.CommunityExtensionRegistry.listRegistered(),
                gameProfiles = com.example.core.advanced.GameRuleProfileRegistry.allProfiles()
            )
        }
    }

    fun exportReportHtmlToUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                val adv = _advancedState.value
                val html = repository.buildHtmlProjectReport(
                    projectId = pid,
                    lastExportReport = _lastExportReport.value,
                    evidenceReport = adv.evidenceReport,
                    releaseVerification = adv.releaseVerification
                )
                writeUriText(uri, html)
            }.onSuccess {
                _banner.value = UiBanner("تم تصدير تقرير HTML التفاعلي بنجاح.")
            }.onFailure { err ->
                _banner.value = UiBanner("فشل تصدير HTML: ${err.message}", isError = true)
            }
        }
    }

    fun exportReportPdfToUri(uri: Uri) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            runCatching {
                val adv = _advancedState.value
                val bytes = repository.buildPdfProjectReport(
                    projectId = pid,
                    lastExportReport = _lastExportReport.value,
                    evidenceReport = adv.evidenceReport,
                    releaseVerification = adv.releaseVerification
                )
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("تعذر فتح مسار حفظ PDF.")
                    out.use { it.write(bytes) }
                }
            }.onSuccess {
                _banner.value = UiBanner("تم تصدير تقرير PDF القياسي بنجاح.")
            }.onFailure { err ->
                _banner.value = UiBanner("فشل تصدير PDF: ${err.message}", isError = true)
            }
        }
    }

    // ---- Mode Switching, AI Project Development Studio & 8-Stage AI Lab Actions ----

    fun setAppMode(mode: AppMode) {
        viewModelScope.launch {
            repository.configStore.updateSettings(settings.value.copy(appModeName = mode.name))
            _banner.value = UiBanner("تم التبديل إلى وضع: ${mode.labelAr}")
        }
    }

    fun reconstructProject(applyRecovery: Boolean) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = if (applyRecovery) "جاري فحص البنية وتنفيذ الاستعادة الآمنة…" else "جاري فحص البنية والملفات المفقودة…") }
            runCatching {
                repository.reconstructProjectSafe(pid, applyRecovery)
            }.onSuccess { rec ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", reconstructionReport = rec) }
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner(rec.summaryAr)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل فحص إعادة البناء: ${err.message}", isError = true)
            }
        }
    }

    fun analyzeIntentAndDocs() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تحليل README والتعليقات وتدقيق التوثيق…") }
            runCatching {
                repository.analyzeDeveloperIntentAndDocsSafe(pid)
            }.onSuccess { (intent, docQa) ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", developerIntent = intent, docQualityReport = docQa) }
                _banner.value = UiBanner("${intent.summaryAr} | ${docQa.summaryAr}")
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل تحليل التوثيق: ${err.message}", isError = true)
            }
        }
    }

    fun searchSymbols(query: String) {
        val pid = _selectedProjectId.value ?: return
        if (query.isBlank()) return
        viewModelScope.launch {
            runCatching {
                repository.searchProjectSymbolsSafe(pid, query)
            }.onSuccess { hits ->
                _devState.update { it.copy(symbolHits = hits) }
                _banner.value = UiBanner("عُثر على ${hits.size} موضعاً مطابقاً للرمز '$query'.")
            }
        }
    }

    fun proposeCodeEdit(filePath: String, goalAr: String, explicitCodeOverride: String?) {
        val pid = _selectedProjectId.value ?: return
        if (filePath.isBlank()) return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تحليل التعديل وفحص التغييرات الخارقة…") }
            runCatching {
                repository.proposeAssistedCodeEditSafe(
                    projectId = pid,
                    targetFilePath = filePath,
                    userRequest = goalAr,
                    explicitProposedContent = explicitCodeOverride
                )
            }.onSuccess { prop ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", proposedCodeEdit = prop, lastAppliedCodeEdit = null) }
                _banner.value = UiBanner(prop.breakingChangeReport.summaryAr, isError = prop.breakingChangeReport.requiresUserApproval)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("تعذر تحضير التعديل: ${err.message}", isError = true)
            }
        }
    }

    fun applyCodeEdit(approvedBreaking: Boolean) {
        val pid = _selectedProjectId.value ?: return
        val proposal = _devState.value.proposedCodeEdit ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري النسخ الاحتياطي وتطبيق التعديل وتشغيل الفحوصات…") }
            runCatching {
                repository.applyAssistedCodeEditSafe(pid, proposal, approvedBreaking)
            }.onSuccess { outcome ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", lastAppliedCodeEdit = outcome) }
                if (outcome.applied) {
                    refreshBrowser()
                    refreshGameStructureAndCode()
                }
                _banner.value = UiBanner(outcome.confidenceReport.summaryAr, isError = !outcome.applied)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل تطبيق التعديل: ${err.message}", isError = true)
            }
        }
    }

    fun runAutoTests() {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري توليد وتشغيل الاختبارات غير التخريبية…") }
            runCatching {
                repository.runAutomaticProjectTestsSafe(pid, settings.value.batchSize)
            }.onSuccess { rep ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", autoTestReport = rep) }
                _banner.value = UiBanner(rep.summaryAr, isError = rep.failedCount > 0)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل تشغيل الاختبارات الآلية: ${err.message}", isError = true)
            }
        }
    }

    fun runSelfDiagnostics() {
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تشغيل التشخيص الذاتي الشامل واختبار التراجع الآمن…") }
            runCatching {
                repository.runSelfDiagnosticsSafe()
            }.onSuccess { rep ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", selfDiagnosticReport = rep) }
                _banner.value = UiBanner(rep.summaryAr, isError = !rep.overallHealthy)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل التشخيص الذاتي: ${err.message}", isError = true)
            }
        }
    }

    fun analyzeRootCause(errorTrace: String) {
        val pid = _selectedProjectId.value ?: return
        if (errorTrace.isBlank()) return
        viewModelScope.launch {
            runCatching {
                repository.analyzeRootCauseSafe(pid, errorTrace)
            }.onSuccess { rca ->
                _devState.update { it.copy(rootCauseReport = rca) }
                _banner.value = UiBanner("${rca.certainty.labelAr}: ${rca.explanationAr}")
            }.onFailure { err ->
                _banner.value = UiBanner("تعذر تحليل السبب الجذري: ${err.message}", isError = true)
            }
        }
    }

    fun migrateDataFormat(
        rawContent: String,
        sourceFormat: StructuredDataFormat,
        targetFormat: StructuredDataFormat,
        filePathHint: String = ""
    ) {
        viewModelScope.launch {
            runCatching {
                repository.migrateDataFormatSafe(
                    sourceContent = rawContent,
                    sourceFormat = sourceFormat,
                    targetFormat = targetFormat,
                    filePathHint = filePathHint
                )
            }.onSuccess { res ->
                _devState.update { it.copy(formatMigrationResult = res) }
                _banner.value = UiBanner(res.summaryAr, isError = res.blockedForGameCompatibility || !res.validationPassed)
            }.onFailure { err ->
                _banner.value = UiBanner("فشل تحويل الصيغة: ${err.message}", isError = true)
            }
        }
    }

    fun createProjectSnapshot(versionLabel: String, releaseTag: String, changelogAr: String) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري حفظ لقطة الإصدار المحلية…") }
            runCatching {
                repository.createProjectSnapshotSafe(pid, versionLabel, releaseTag, changelogAr)
            }.onSuccess { snap ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("تم حفظ الإصدار ${snap.versionLabel} (${snap.releaseTag}) مع ${snap.fileCount} ملفاً.")
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("تعذر حفظ اللقطة: ${err.message}", isError = true)
            }
        }
    }

    fun compareSnapshots(older: ProjectSnapshotEntity, newer: ProjectSnapshotEntity) {
        viewModelScope.launch {
            runCatching {
                DataFormatMigrationAndVersioningEngine.compareSnapshots(older, newer)
            }.onSuccess { cmp ->
                _devState.update { it.copy(snapshotComparison = cmp) }
                _banner.value = UiBanner(cmp.summaryAr)
            }
        }
    }

    fun restoreProjectSnapshot(snapshotId: Long) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري استعادة ملفات اللقطة المحلية…") }
            runCatching {
                repository.restoreProjectSnapshotSafe(pid, snapshotId)
            }.onSuccess { ok ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner(if (ok) "تمت استعادة الإصدار المحلي بنجاح." else "تعذرت الاستعادة.", isError = !ok)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل استعادة اللقطة: ${err.message}", isError = true)
            }
        }
    }

    fun updateSnapshotTag(snapshotId: Long, tag: String) {
        viewModelScope.launch {
            repository.updateSnapshotTagSafe(snapshotId, tag)
            _banner.value = UiBanner("تم تحديث وسم الإصدار إلى $tag.")
        }
    }

    fun startAutonomousPlan(goalAr: String) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تنفيذ خطة التطوير الذاتية متعددة المراحل…") }
            runCatching {
                repository.createAndExecuteAutonomousPlanSafe(pid, goalAr)
            }.onSuccess { tasks ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                val done = tasks.count { it.status == "DONE" }
                _banner.value = UiBanner("اكتملت $done من ${tasks.size} مراحل في الخطة الذاتية.")
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("توقفت الخطة: ${err.message}", isError = true)
            }
        }
    }

    fun resumeAutonomousPlan(planId: String) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري استئناف الخطة المتوقفة…") }
            runCatching {
                repository.resumeAutonomousPlanSafe(pid, planId)
            }.onSuccess {
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("تم استئناف الخطة وإكمال المراحل المتبقية.")
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل استئناف الخطة: ${err.message}", isError = true)
            }
        }
    }

    fun evaluateDeviceResources() {
        viewModelScope.launch {
            runCatching {
                repository.evaluateDeviceAdaptationSafe(cleanCache = true)
            }.onSuccess { plan ->
                _devState.update { it.copy(devicePlan = plan) }
                _banner.value = UiBanner(plan.summaryAr)
            }
        }
    }

    fun runEightStageAiSample(sourceText: String, filePath: String, uiRoleHint: String) {
        val pid = _selectedProjectId.value
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تشغيل خط أنابيب الترجمة الذكي ذي 8 مراحل…") }
            runCatching {
                repository.runEightStageTranslationSampleSafe(
                    projectId = pid,
                    sourceText = sourceText,
                    filePath = filePath,
                    uiRoleHint = uiRoleHint,
                    settings = settings.value
                )
            }.onSuccess { trace ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", eightStageTrace = trace) }
                _banner.value = UiBanner("${trace.verdict.labelAr}: ${trace.finalArabic}")
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل اختبار المراحل الثماني: ${err.message}", isError = true)
            }
        }
    }

    fun recordFeedbackCorrection(
        sourceText: String,
        rejectedTranslation: String,
        correctedArabic: String,
        uiRoleHint: String = ""
    ) {
        viewModelScope.launch {
            runCatching {
                repository.recordTranslationFeedbackSafe(
                    sourceText = sourceText,
                    rejectedTranslation = rejectedTranslation,
                    correctedArabic = correctedArabic,
                    contextHint = uiRoleHint
                )
            }.onSuccess {
                _banner.value = UiBanner("حُفظ تصحيح المستخدم في ذاكرة التعلم وسيُعطى أولوية تلقائية مستقبلاً.")
            }
        }
    }

    fun runTranslationModelBenchmark() {
        viewModelScope.launch {
            _devState.update { it.copy(isBusy = true, busyLabelAr = "جاري تشغيل Benchmark النماذج عبر 6 فئات…") }
            runCatching {
                repository.runTranslationModelBenchmarkSafe(settings.value)
            }.onSuccess { rep ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "", benchmarkReport = rep) }
                _banner.value = UiBanner(rep.summaryAr)
            }.onFailure { err ->
                _devState.update { it.copy(isBusy = false, busyLabelAr = "") }
                _banner.value = UiBanner("فشل Benchmark المحركات: ${err.message}", isError = true)
            }
        }
    }

    // ---- Project Zomboid Autonomous 10-Stage Control Center, Knowledge RAG & Device Health ----

    fun refreshDeviceHealth() {
        _deviceHealth.value = DeviceHealthMonitor.capture(getApplication())
    }

    fun runAutonomousTenStagePipeline(approveDangerous: Boolean) {
        val pid = _selectedProjectId.value ?: run {
            _banner.value = UiBanner("اختر أو استورد مود Project Zomboid أولاً.", isError = true)
            return
        }
        if (autonomousPipelineJob?.isActive == true) return
        autonomousPauseRequested = false
        refreshDeviceHealth()
        autonomousPipelineJob = viewModelScope.launch {
            runCatching {
                repository.runPzAutonomousPipelineSafe(
                    projectId = pid,
                    settings = settings.value,
                    approveDangerousCodeEdits = approveDangerous,
                    isPauseRequested = { autonomousPauseRequested },
                    onSnapshot = { snap ->
                        _autonomousDashboard.value = snap
                        snap.intelligenceReport?.let { _pzIntelReport.value = it }
                    }
                )
            }.onSuccess { finalSnap ->
                _autonomousDashboard.value = finalSnap
                finalSnap.intelligenceReport?.let { _pzIntelReport.value = it }
                _learnedProfile.value = repository.buildLearnedProfileForProject(pid, finalSnap.intelligenceReport?.crossFileDb)
                refreshDeviceHealth()
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner(
                    if (finalSnap.isPaused) "توقفت الخطة الذاتية مؤقتاً عند المرحلة ${finalSnap.currentStageNumber}."
                    else "اكتملت الخطة الذاتية (${finalSnap.translationPercent}% ترجمة · مُصلح=${finalSnap.fixedErrorsCount})."
                )
            }.onFailure { err ->
                if (err !is CancellationException) {
                    _banner.value = UiBanner("تعذر تشغيل الخطة الذاتية: ${err.message}", isError = true)
                }
            }
        }
    }

    fun pauseAutonomousPipeline() {
        autonomousPauseRequested = true
        _banner.value = UiBanner("سيتم إيقاف التشغيل الذاتي بأمان فور انتهاء المرحلة الحالية مع حفظ المنجز.")
    }

    fun runPzModIntelligenceScan() {
        val pid = _selectedProjectId.value ?: run {
            _banner.value = UiBanner("اختر أو استورد موداً أولاً لتشغيل مسح العلاقات.", isError = true)
            return
        }
        viewModelScope.launch {
            _pzHubBusyLabel.value = "جاري فحص العلاقات وبنية AR/ARB عبر ملفات المود…"
            try {
                runCatching {
                    val report = repository.runPzModIntelligenceScan(pid, settings.value.toArabicCodeMode())
                    val learned = repository.buildLearnedProfileForProject(pid, report.crossFileDb)
                    report to learned
                }.onSuccess { (report, learned) ->
                    _pzIntelReport.value = report
                    _learnedProfile.value = learned
                    _banner.value = UiBanner(report.summaryAr)
                }.onFailure { err ->
                    _banner.value = UiBanner("فشل الفحص الذكي لمود PZ: ${err.message}", isError = true)
                }
            } finally {
                _pzHubBusyLabel.value = null
            }
        }
    }

    fun queryPzKnowledgeRag(filePath: String, query: String, version: PzVersionScope = PzVersionScope.BOTH) {
        val result = repository.queryPzKnowledgeRagLocal(filePath, query, version)
        _ragSearchResult.value = result
        _banner.value = UiBanner(
            "RAG (${version.labelAr}): ${result.chunks.size} مرجع · الثقة ${(result.confidenceScore * 100).toInt()}%",
            isError = result.requiresUserSourceVerification
        )
    }

    fun analyzeFileWithGeminiRag(filePath: String, snippet: String, version: PzVersionScope = PzVersionScope.BOTH) {
        viewModelScope.launch {
            _pzHubBusyLabel.value = "جاري استرجاع مراجع PZ وتحليل الكود عبر Gemini AI…"
            try {
                _ragSearchResult.value = repository.queryPzKnowledgeRagLocal(filePath, snippet, version)
                repository.analyzeFileWithGeminiRagSafe(
                    filePath = filePath,
                    snippet = snippet,
                    version = version,
                    modelOption = settings.value.geminiModel()
                ).onSuccess { res ->
                    _lastRagAiAnalysis.value = res
                    _banner.value = UiBanner("تحليل Gemini RAG (${res.modelUsed}): ثقة ${(res.confidenceScore * 100).toInt()}%")
                }.onFailure { err ->
                    _banner.value = UiBanner("تعذر تحليل Gemini RAG: ${err.message}", isError = true)
                }
            } finally {
                _pzHubBusyLabel.value = null
            }
        }
    }

    fun applyLearnedCorrectionsSafely() {
        val pid = _selectedProjectId.value ?: run {
            _banner.value = UiBanner("اختر أو استورد موداً أولاً لتطبيق التصحيحات المكتسبة.", isError = true)
            return
        }
        viewModelScope.launch {
            _pzHubBusyLabel.value = "جاري تطبيق التصحيحات المكتسبة مع حماية المعتمد…"
            try {
                runCatching {
                    val res = repository.applyLearnedCorrectionsSafelyForProject(pid)
                    val refreshed = repository.buildLearnedProfileForProject(pid, _pzIntelReport.value?.crossFileDb)
                    res to refreshed
                }.onSuccess { (res, prof) ->
                    _learnedProfile.value = prof
                    _banner.value = UiBanner(res.summaryAr)
                }.onFailure { err ->
                    _banner.value = UiBanner("تعذر تطبيق التعلم الآمن: ${err.message}", isError = true)
                }
            } finally {
                _pzHubBusyLabel.value = null
            }
        }
    }

    fun revertAutonomousChangeLogBackup(entry: CodeChangeAuditLogEntry) {
        val pid = _selectedProjectId.value ?: return
        viewModelScope.launch {
            val ok = repository.revertAutonomousChangeLogBackupSafe(pid, entry)
            if (ok) {
                _autonomousDashboard.update { snap ->
                    snap.copy(
                        changeLog = snap.changeLog.map {
                            if (it.backupPath == entry.backupPath && it.filePath == entry.filePath) {
                                it.copy(reverted = true)
                            } else it
                        }
                    )
                }
                refreshBrowser()
                refreshGameStructureAndCode()
                _banner.value = UiBanner("تم التراجع واستعادة النسخة الاحتياطية للملف '${entry.filePath}'.")
            } else {
                _banner.value = UiBanner("لا تتوفر نسخة احتياطية صالحة لهذا السجل.", isError = true)
            }
        }
    }

    fun refreshPzKnowledgeEntries() {
        _pzKnowledgeEntries.value = PzKnowledgeBaseEngine.allEntries()
        _pzApiDiffs.value = PzKnowledgeBaseEngine.allApiDiffs()
    }

    // ---- Unified One-Button Autonomous Mission (WorkManager + Checkpoint + Fallback) ----

    fun updateQuickTargetLanguage(targetLang: String, pzArabicCodeMode: String) {
        val updated = settings.value.copy(
            targetLang = targetLang.ifBlank { "ar" },
            pzArabicCodeMode = pzArabicCodeMode.ifBlank { settings.value.pzArabicCodeMode }
        )
        saveSettings(updated)
    }

    fun startUnifiedAutonomousMission() {
        val pid = _selectedProjectId.value ?: run {
            _banner.value = UiBanner("استورد موداً (ZIP أو مجلد) أولاً لتبدأ المعالجة الشاملة.", isError = true)
            return
        }
        if (unifiedMissionState.value.isRunning || unifiedMissionJob?.isActive == true) return
        unifiedStopRequested = false

        viewModelScope.launch {
            val db = AppDatabase.getInstance(getApplication())
            runCatching { BackgroundTranslationController.seedUnifiedQueuedCheckpoint(db, pid) }

            UnifiedMissionRegistry.publish(
                UnifiedMissionRegistry.currentFor(pid).copy(
                    projectId = pid,
                    isRunning = true,
                    isPaused = false,
                    isCompleted = false,
                    currentStageNumber = 1,
                    totalStages = 14,
                    overallPercent = 3,
                    currentStageLabelAr = "1/14 جاري جدولة التحليل والإصلاح والتعريب…",
                    projectStatusAr = "يعمل بالخلفية عبر AI Orchestrator مع حفظ التقدم التلقائي…"
                )
            )

            val enqueued = BackgroundTranslationController.enqueueUnifiedMission(getApplication(), pid)
            if (enqueued) {
                _banner.value = UiBanner("بدأت المعالجة والترجمة الذكية الشاملة بالخلفية — يمكنك متابعة التقدم بحرية.")
            } else {
                // Direct ViewModel execution fallback when WorkManager isn't initialized (e.g. headless unit tests)
                unifiedMissionJob = viewModelScope.launch {
                    runCatching {
                        repository.runUnifiedAutonomousMission(
                            projectId = pid,
                            settings = settings.value,
                            isStopRequested = {
                                unifiedStopRequested ||
                                    db.translationCheckpointDao().getCheckpoint(pid)?.status in setOf(
                                        TranslationCheckpointStatus.PAUSED,
                                        TranslationCheckpointStatus.CANCELLED
                                    )
                            }
                        )
                    }.onSuccess { finalState ->
                        refreshBrowser()
                        refreshGameStructureAndCode()
                        runCatching {
                            _finalVerification.value = repository.runFinalVerification(pid, settings.value.toArabicCodeMode())
                        }
                        _banner.value = UiBanner(
                            finalState.currentStageLabelAr,
                            isError = finalState.failedTranslations > 0 && finalState.succeededTranslations == 0
                        )
                    }.onFailure { err ->
                        if (err !is CancellationException) {
                            _banner.value = UiBanner("تعذر إتمام المهمة الشاملة: ${err.message}", isError = true)
                        }
                    }
                }
            }
        }
    }

    fun pauseUnifiedMission() {
        val pid = _selectedProjectId.value ?: return
        unifiedStopRequested = true
        unifiedMissionJob?.cancel()
        unifiedMissionJob = null
        viewModelScope.launch {
            BackgroundTranslationController.pause(
                getApplication(),
                AppDatabase.getInstance(getApplication()),
                pid
            )
            UnifiedMissionRegistry.publish(
                UnifiedMissionRegistry.currentFor(pid).copy(
                    projectId = pid,
                    isRunning = false,
                    isPaused = true,
                    currentStageLabelAr = "متوقف مؤقتاً — يمكنك الاستكمال في أي وقت",
                    projectStatusAr = "حُفظت جميع الإصلاحات والترجمات المنجزة."
                )
            )
            _banner.value = UiBanner("تم إيقاف المهمة الشاملة مؤقتاً وحفظ نقطة التوقف.")
        }
    }

    fun resumeUnifiedMission() {
        val pid = _selectedProjectId.value ?: return
        unifiedStopRequested = false
        viewModelScope.launch {
            val db = AppDatabase.getInstance(getApplication())
            BackgroundTranslationController.seedUnifiedQueuedCheckpoint(db, pid)
            val enqueued = BackgroundTranslationController.enqueueUnifiedMission(getApplication(), pid)
            if (!enqueued) {
                startUnifiedAutonomousMission()
            } else {
                _banner.value = UiBanner("تم استئناف المهمة الذكية الشاملة من آخر نقطة محفوظة.")
            }
        }
    }

    fun cancelUnifiedMission() {
        val pid = _selectedProjectId.value ?: return
        unifiedStopRequested = true
        unifiedMissionJob?.cancel()
        unifiedMissionJob = null
        viewModelScope.launch {
            BackgroundTranslationController.cancel(
                getApplication(),
                AppDatabase.getInstance(getApplication()),
                pid
            )
            UnifiedMissionRegistry.publish(
                UnifiedMissionRegistry.currentFor(pid).copy(
                    projectId = pid,
                    isRunning = false,
                    isPaused = false,
                    currentStageLabelAr = "تم إلغاء المهمة الشاملة",
                    projectStatusAr = "حُفظت جميع الملفات والترجمات المنجزة حتى لحظة الإلغاء."
                )
            )
            _banner.value = UiBanner("تم إلغاء المهمة الشاملة مع حفظ المنجز.")
        }
    }
}
