package com.example.data.repository

import android.net.Uri
import com.example.core.advanced.BehaviorAndDependencyEngine
import com.example.core.advanced.ContextAndConstraintEngine
import com.example.core.advanced.CrossFileConflictItem
import com.example.core.advanced.CrossFileConflictResolverEngine
import com.example.core.advanced.DuplicateCluster
import com.example.core.advanced.DynamicStringDiscoveryEngine
import com.example.core.advanced.DynamicStringDiscoveryItem
import com.example.core.advanced.ExternalDependencyReport
import com.example.core.advanced.FormatFingerprintItem
import com.example.core.advanced.FuzzSuiteReport
import com.example.core.advanced.GameRuleProfile
import com.example.core.advanced.GameRuleProfileRegistry
import com.example.core.advanced.IntegrityGuardReport
import com.example.core.advanced.LicenseFindingItem
import com.example.core.advanced.LocalizationPreviewSandbox
import com.example.core.advanced.MixedLanguageCodeAnalyzer
import com.example.core.advanced.MixedLanguageSegment
import com.example.core.advanced.ModBehaviorAndDependencyReport
import com.example.core.advanced.ModLoadOrderEngine
import com.example.core.advanced.ModLoadOrderReport
import com.example.core.advanced.ModUpdateAndDiffEngine
import com.example.core.advanced.ModUpdateIntelligenceReport
import com.example.core.advanced.MultiFormatReportExporter
import com.example.core.advanced.ParserFuzzTestingEngine
import com.example.core.advanced.PreviewSandboxReport
import com.example.core.advanced.ReconstructedSourceContext
import com.example.core.advanced.ReleasePackageVerificationReport
import com.example.core.advanced.ReleasePackageVerifier
import com.example.core.advanced.ResourceProfileSnapshot
import com.example.core.advanced.RuntimeDiagnosticsReport
import com.example.core.advanced.RuntimeLogDiagnosticsEngine
import com.example.core.advanced.SecurityAndResourceEngines
import com.example.core.advanced.TerminologyConsistencyMonitor
import com.example.core.advanced.TerminologyTermCluster
import com.example.core.advanced.ToneAnalysisReport
import com.example.core.advanced.TranslationEvidenceCheckerEngine
import com.example.core.advanced.TranslationEvidenceReport
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslationStatus
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportReport
import com.example.core.zip.ZipEngine
import com.example.data.local.ModProjectEntity
import com.example.data.local.OperationRecordEntity
import com.example.data.local.TranslationProvenanceEntity
import com.example.data.security.ArabicStyleMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

data class ModUpdateComparisonOutcome(
    val newProject: ModProjectEntity,
    val diffReport: ModUpdateIntelligenceReport
)

data class DepsAndLicensesBundle(
    val externalDeps: ExternalDependencyReport,
    val licenses: List<LicenseFindingItem>
)

suspend fun ModTranslatorRepository.analyzeLoadOrder(projectId: String): ModLoadOrderReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    ModLoadOrderEngine.analyze(File(project.workspaceDirPath), files, entries)
}

suspend fun ModTranslatorRepository.compareWithUpdatedZipUri(
    oldProjectId: String,
    newZipUri: Uri,
    onProgress: (AnalysisProgress) -> Unit = {}
): ModUpdateComparisonOutcome = withContext(Dispatchers.IO) {
    val tempZip = File(context.cacheDir, "update_${UUID.randomUUID()}.zip")
    try {
        val stream = context.contentResolver.openInputStream(newZipUri)
            ?: throw IllegalStateException("تعذر فتح حزمة التحديث المختارة.")
        ZipEngine.copyStreamToFile(stream, tempZip)
        val display = newZipUri.lastPathSegment?.substringAfterLast('/') ?: "mod_v2.zip"
        compareWithUpdatedZipFile(oldProjectId, tempZip, display, onProgress)
    } finally {
        tempZip.delete()
    }
}

suspend fun ModTranslatorRepository.compareWithUpdatedZipFile(
    oldProjectId: String,
    newZipFile: File,
    archiveName: String,
    onProgress: (AnalysisProgress) -> Unit = {}
): ModUpdateComparisonOutcome = withContext(Dispatchers.IO) {
    val oldProject = projectDao.getProjectById(oldProjectId) ?: throw IllegalStateException("المشروع القديم غير موجود.")
    val oldFiles = fileDao.getFilesForProject(oldProjectId)
    val oldEntries = entryDao.getEntriesForProject(oldProjectId)

    val newProject = importZipFileInternal(newZipFile, archiveName, onProgress)
    val newFiles = fileDao.getFilesForProject(newProject.id)
    val newEntries = entryDao.getEntriesForProject(newProject.id)

    val diffReport = ModUpdateAndDiffEngine.compareProjects(
        oldProject = oldProject,
        oldFiles = oldFiles,
        oldEntries = oldEntries,
        newProject = newProject,
        newFiles = newFiles,
        newEntries = newEntries
    )

    // Preserve unchanged translations selectively; clear flipped entries so they get re-translated cleanly
    val oldByKey = oldEntries.associateBy { it.memoryKey }
    val updatedEntities = newEntries.mapNotNull { ne ->
        val preserved = diffReport.preservedTranslationsMap[ne.memoryKey]
        when {
            preserved != null && ne.translatedText != preserved -> {
                val oldStatus = oldByKey[ne.memoryKey]?.status ?: TranslationStatus.AUTO_TRANSLATED.name
                ne.copy(
                    translatedText = preserved,
                    status = if (oldStatus == TranslationStatus.APPROVED.name) TranslationStatus.APPROVED.name else TranslationStatus.AUTO_TRANSLATED.name,
                    translatedByEngine = "UPDATE_PRESERVED",
                    updatedAtMillis = System.currentTimeMillis()
                )
            }
            ne.memoryKey in diffReport.retranslateKeys && ne.translatedText.isNotBlank() -> {
                ne.copy(
                    translatedText = "",
                    status = TranslationStatus.PENDING.name,
                    lastError = "يتطلب إعادة ترجمة بسبب تغير المعنى أو النص في التحديث",
                    updatedAtMillis = System.currentTimeMillis()
                )
            }
            else -> null
        }
    }
    if (updatedEntities.isNotEmpty()) {
        entryDao.updateEntries(updatedEntities)
    }
    operationDao.insert(
        OperationRecordEntity(
            projectId = newProject.id,
            operationType = "MOD_UPDATE_MERGE",
            targetPath = archiveName,
            beforeSnapshot = oldProject.modVersion.ifBlank { oldProject.archiveName },
            afterSnapshot = newProject.modVersion.ifBlank { newProject.archiveName },
            summaryAr = "دمج تحديث المود: ${diffReport.summaryAr}"
        )
    )
    ModUpdateComparisonOutcome(newProject, diffReport)
}

suspend fun ModTranslatorRepository.analyzeBehaviorAndGraph(projectId: String): ModBehaviorAndDependencyReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    BehaviorAndDependencyEngine.analyze(File(project.workspaceDirPath), files)
}

suspend fun ModTranslatorRepository.scanDynamicStrings(projectId: String): List<DynamicStringDiscoveryItem> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    DynamicStringDiscoveryEngine.scanWorkspace(File(project.workspaceDirPath), files)
}

suspend fun ModTranslatorRepository.scanMixedLanguages(projectId: String): List<MixedLanguageSegment> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    MixedLanguageCodeAnalyzer.scanWorkspace(File(project.workspaceDirPath), files)
}

suspend fun ModTranslatorRepository.detectCrossFileConflicts(projectId: String): List<CrossFileConflictItem> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    CrossFileConflictResolverEngine.analyze(File(project.workspaceDirPath), files, entries)
}

suspend fun ModTranslatorRepository.applySafeConflictResolution(
    projectId: String,
    conflict: CrossFileConflictItem
): Int = withContext(Dispatchers.IO) {
    require(!conflict.isHighRisk && conflict.canApplySafely && conflict.approvedTranslation.isNotBlank()) {
        "هذا التعارض عالي المخاطر أو يحتاج مراجعة يدوية ولا يُطبق آلياً."
    }
    val entries = entryDao.getEntriesForProject(projectId)
    val targets = entries.filter {
        it.sourceText.trim().equals(conflict.symbolOrKey.trim(), ignoreCase = false) &&
            it.translatedText.trim() != conflict.approvedTranslation.trim()
    }
    for (t in targets) {
        updateManualTranslation(t.id, conflict.approvedTranslation, TranslationStatus.APPROVED, "CONFLICT_RESOLVE")
    }
    targets.size
}

suspend fun ModTranslatorRepository.reconstructContexts(projectId: String): Map<Long, ReconstructedSourceContext> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: return@withContext emptyMap()
    val entries = entryDao.getEntriesForProject(projectId)
    ContextAndConstraintEngine.reconstructContextForProject(File(project.workspaceDirPath), entries)
}

suspend fun ModTranslatorRepository.detectDuplicateClusters(projectId: String): List<DuplicateCluster> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
    val entries = entryDao.getEntriesForProject(projectId)
    val ctx = ContextAndConstraintEngine.reconstructContextForProject(File(project.workspaceDirPath), entries)
    ContextAndConstraintEngine.detectDuplicateClusters(entries, ctx)
}

suspend fun ModTranslatorRepository.analyzeToneConsistency(
    projectId: String,
    styleMode: ArabicStyleMode
): ToneAnalysisReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val entries = entryDao.getEntriesForProject(projectId)
    val ctx = ContextAndConstraintEngine.reconstructContextForProject(File(project.workspaceDirPath), entries)
    ContextAndConstraintEngine.analyzeToneConsistency(entries, ctx, styleMode)
}

suspend fun ModTranslatorRepository.analyzeRuntimeLog(projectId: String, logText: String): RuntimeDiagnosticsReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    RuntimeLogDiagnosticsEngine.analyzeLogText(logText, files, entries, File(project.workspaceDirPath))
}

suspend fun ModTranslatorRepository.evaluateTranslationEvidence(
    projectId: String,
    mode: PzArabicCodeMode = PzArabicCodeMode.AUTO
): TranslationEvidenceReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    val workspace = File(project.workspaceDirPath)
    val lang = PzLanguageDetector.analyze(files.map { it.relativePath }, workspace, mode)
    TranslationEvidenceCheckerEngine.evaluate(workspace, files, entries, lang.resolvedArabicCode)
}

suspend fun ModTranslatorRepository.buildTerminologyClusters(projectId: String): List<TerminologyTermCluster> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
    val entries = entryDao.getEntriesForProject(projectId)
    val ctx = ContextAndConstraintEngine.reconstructContextForProject(File(project.workspaceDirPath), entries)
    TerminologyConsistencyMonitor.buildClusters(entries, ctx)
}

suspend fun ModTranslatorRepository.applyApprovedTerminology(
    projectId: String,
    cluster: TerminologyTermCluster,
    preferredArabic: String
): Int = withContext(Dispatchers.IO) {
    if (preferredArabic.isBlank()) return@withContext 0
    val entries = entryDao.getEntriesForProject(projectId)
    val idSet = cluster.matchingEntryIds.toSet()
    var count = 0
    for (e in entries) {
        if (e.id in idSet && e.translatedText.trim() != preferredArabic.trim()) {
            updateManualTranslation(e.id, preferredArabic.trim(), TranslationStatus.APPROVED, "TERM_UNIFY")
            count++
        }
    }
    count
}

suspend fun ModTranslatorRepository.inspectHiddenAndUnknownFormats(projectId: String): List<FormatFingerprintItem> = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
    val files = fileDao.getFilesForProject(projectId)
    SecurityAndResourceEngines.scanUnknownFormatsAndHiddenResources(File(project.workspaceDirPath), files)
}

suspend fun ModTranslatorRepository.scanExternalDepsAndLicenses(projectId: String): DepsAndLicensesBundle = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val workspace = File(project.workspaceDirPath)
    DepsAndLicensesBundle(
        externalDeps = SecurityAndResourceEngines.scanExternalDependencies(workspace, files),
        licenses = SecurityAndResourceEngines.analyzeLicenses(workspace, files)
    )
}

suspend fun ModTranslatorRepository.buildIntegritySnapshot(projectId: String): IntegrityGuardReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    SecurityAndResourceEngines.inspectIntegrity(File(project.workspaceDirPath), files)
}

suspend fun ModTranslatorRepository.buildPreviewSandbox(projectId: String): PreviewSandboxReport = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val entries = entryDao.getEntriesForProject(projectId)
    val ctx = ContextAndConstraintEngine.reconstructContextForProject(File(project.workspaceDirPath), entries)
    LocalizationPreviewSandbox.generate(entries, ctx)
}

suspend fun ModTranslatorRepository.profileAndCleanResources(
    projectId: String?,
    cleanTempCache: Boolean
): Pair<ResourceProfileSnapshot, Int> = withContext(Dispatchers.IO) {
    val deleted = if (cleanTempCache) SecurityAndResourceEngines.cleanTempCacheFiles(context.cacheDir) else 0
    val files = if (projectId != null) fileDao.getFilesForProject(projectId) else emptyList()
    SecurityAndResourceEngines.profileResources(context.cacheDir, files) to deleted
}

suspend fun ModTranslatorRepository.runParserFuzzSuite(): FuzzSuiteReport = withContext(Dispatchers.IO) {
    ParserFuzzTestingEngine.runFullSuite(context.cacheDir)
}

suspend fun ModTranslatorRepository.verifyReleasePackageZip(
    projectId: String,
    zipFile: File,
    options: ExportOptions,
    resolvedArabicCode: String
): ReleasePackageVerificationReport = withContext(Dispatchers.IO) {
    val files = fileDao.getFilesForProject(projectId)
    ReleasePackageVerifier.verifyZipPackage(
        zipFile = zipFile,
        expectedOriginalFiles = files.map { it.relativePath },
        expectedArabicCode = resolvedArabicCode,
        requireArabicFolder = options.createArabicFolder,
        requireLanguageTxt = options.generateLanguageTxt
    )
}

suspend fun ModTranslatorRepository.buildHtmlProjectReport(
    projectId: String,
    lastExportReport: ExportReport?,
    evidenceReport: TranslationEvidenceReport?,
    releaseVerification: ReleasePackageVerificationReport?
): String = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    val comp = buildComprehensiveReport(projectId, lastExportReport)
    MultiFormatReportExporter.buildHtmlReport(project, files, entries, comp, evidenceReport, releaseVerification)
}

suspend fun ModTranslatorRepository.buildPdfProjectReport(
    projectId: String,
    lastExportReport: ExportReport?,
    evidenceReport: TranslationEvidenceReport?,
    releaseVerification: ReleasePackageVerificationReport?
): ByteArray = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    val comp = buildComprehensiveReport(projectId, lastExportReport)
    MultiFormatReportExporter.buildPdfBytes(project, files, entries, comp, evidenceReport, releaseVerification)
}

suspend fun ModTranslatorRepository.buildExtendedJsonReport(
    projectId: String,
    lastExportReport: ExportReport?,
    evidenceReport: TranslationEvidenceReport?,
    releaseVerification: ReleasePackageVerificationReport?,
    integrityReport: IntegrityGuardReport?
): String = withContext(Dispatchers.IO) {
    val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
    val files = fileDao.getFilesForProject(projectId)
    val entries = entryDao.getEntriesForProject(projectId)
    val comp = buildComprehensiveReport(projectId, lastExportReport)
    MultiFormatReportExporter.buildExtendedJsonReport(project, files, entries, comp, evidenceReport, releaseVerification, integrityReport)
}

suspend fun ModTranslatorRepository.listGameProfiles(): List<GameRuleProfile> = withContext(Dispatchers.Default) {
    GameRuleProfileRegistry.allProfiles()
}
