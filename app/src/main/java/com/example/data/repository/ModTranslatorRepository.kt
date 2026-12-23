package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.example.core.api.BatchEntryPersistUpdate
import com.example.core.api.EngineAttemptRecord
import com.example.core.api.EngineConfig
import com.example.core.api.EngineTestResult
import com.example.core.api.HighSpeedProgressSnapshot
import com.example.core.api.HighSpeedRunSummary
import com.example.core.api.HighSpeedTranslationOrchestrator
import com.example.core.api.PreloadedTranslationCache
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.arabic.ArabicGameAuditReport
import com.example.core.arabic.ArabicPzShaper
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.CodeIssue
import com.example.core.code.CodePatchResult
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.exchange.ComprehensiveProjectReport
import com.example.core.exchange.CsvAndBackupEngine
import com.example.core.exchange.CsvImportSummary
import com.example.core.exchange.MemoryImportSummary
import com.example.core.exchange.SessionRestoreSummary
import com.example.core.files.BrowserNode
import com.example.core.files.DiffLine
import com.example.core.files.FileTextSearchHit
import com.example.core.files.ModFileBrowserEngine
import com.example.core.games.GameStructureAnalysis
import com.example.core.games.GameStructureRegistry
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LocalizationAuditResult
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.FinalModVerificationReport
import com.example.core.qa.FinalModVerifier
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.core.qa.QualityReport
import com.example.core.universal.EngineMessageBus
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.MultiLayerAndAdaptiveEngine
import com.example.core.universal.StressTestResult
import com.example.core.universal.StressTestingEngine
import com.example.core.universal.UniversalLocalizationOrchestrator
import com.example.core.universal.UniversalOrchestrationReport
import com.example.core.zip.DemoModGenerator
import com.example.core.zip.ExtractedZipEntryMeta
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportReport
import com.example.core.zip.ExportTranslationItem
import com.example.core.zip.ZipEngine
import com.example.core.zip.ZipExporter
import com.example.data.local.AppDatabase
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.CodePatchEntity
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationMemoryEntity
import com.example.data.security.SecureConfigStore
import com.example.data.security.TranslatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

data class AnalysisProgress(
    val stageLabel: String,
    val processed: Int,
    val total: Int,
    val currentFile: String
)

class ModTranslatorRepository(
    internal val context: Context,
    internal val db: AppDatabase = AppDatabase.getInstance(context),
    val configStore: SecureConfigStore = SecureConfigStore(context),
    val apiClient: TranslationApiClient = TranslationApiClient()
) {
    internal val projectDao = db.modProjectDao()
    internal val fileDao = db.modFileDao()
    internal val entryDao = db.translationEntryDao()
    private val engineStatDao = db.engineUsageStatDao()
    private val memoryDao = db.translationMemoryDao()
    private val historyDao = db.changeHistoryDao()
    private val checkpointDao = db.translationCheckpointDao()
    internal val codePatchDao = db.codePatchDao()
    internal val provenanceDao = db.translationProvenanceDao()
    internal val operationDao = db.operationRecordDao()

    fun observeAllProjects(): Flow<List<ModProjectEntity>> = projectDao.observeAllProjects()
    fun observeProject(projectId: String): Flow<ModProjectEntity?> = projectDao.observeProject(projectId)
    fun observeFiles(projectId: String): Flow<List<ModFileEntity>> = fileDao.observeFilesForProject(projectId)
    fun observeEntries(projectId: String): Flow<List<TranslationEntryEntity>> = entryDao.observeEntriesForProject(projectId)
    fun observeEngineStats(projectId: String): Flow<List<EngineUsageStatEntity>> = engineStatDao.observeForProject(projectId)
    fun observeMemory(): Flow<List<TranslationMemoryEntity>> = memoryDao.observeAllMemory()
    fun observeHistory(projectId: String): Flow<List<ChangeHistoryEntity>> = historyDao.observeHistory(projectId)
    fun observeAllHistory(): Flow<List<ChangeHistoryEntity>> = historyDao.observeAllHistory()
    fun observeCheckpoint(projectId: String): Flow<TranslationCheckpointEntity?> = checkpointDao.observeCheckpoint(projectId)
    fun observeCodePatches(projectId: String): Flow<List<CodePatchEntity>> = codePatchDao.observePatches(projectId)
    fun observeProvenance(projectId: String): Flow<List<com.example.data.local.TranslationProvenanceEntity>> = provenanceDao.observeProvenance(projectId)
    fun observeOperations(projectId: String): Flow<List<com.example.data.local.OperationRecordEntity>> = operationDao.observeOperations(projectId)
    fun observeSnapshots(projectId: String) = db.projectSnapshotDao().observeSnapshots(projectId)
    fun observeFileEditHistory(projectId: String) = db.fileEditHistoryDao().observeForProject(projectId)
    fun observeGeneratedTests(projectId: String) = db.generatedTestResultDao().observeForProject(projectId)
    fun observeAutonomousTasks(projectId: String) = db.autonomousTaskDao().observeForProject(projectId)
    fun observeFeedbackMemory() = db.translationFeedbackDao().observeAll()
    fun observeModuleErrorLogs() = db.moduleErrorLogDao().observeRecent()
    val settingsFlow: Flow<TranslatorSettings> = configStore.settingsFlow

    suspend fun importZipFromUri(
        uri: Uri,
        onProgress: (AnalysisProgress) -> Unit
    ): ModProjectEntity = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "mod_${System.currentTimeMillis()}.zip"
        val tempZip = File(context.cacheDir, "import_${UUID.randomUUID()}.zip")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف ZIP المختار.")
            ZipEngine.copyStreamToFile(stream, tempZip)
            importZipFileInternal(tempZip, displayName, onProgress)
        } finally {
            tempZip.delete()
        }
    }

    suspend fun importFolderFromTreeUri(
        treeUri: Uri,
        onProgress: (AnalysisProgress) -> Unit
    ): ModProjectEntity = withContext(Dispatchers.IO) {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val rootName = resolveDocumentDisplayName(rootDocUri)
            ?: rootDocId.substringAfterLast('/').substringAfterLast(':').ifBlank { "PZ_Mod_Folder" }

        val projectId = UUID.randomUUID().toString()
        val workspaceDir = File(context.filesDir, "projects/$projectId/original")
        workspaceDir.mkdirs()

        onProgress(AnalysisProgress("جاري فحص مجلد المود والمجلدات الفرعية…", 0, 1, rootName))

        val collected = mutableListOf<ExtractedZipEntryMeta>()
        var totalSizeBytes = 0L

        fun traverse(docId: String, relPrefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val childId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val rawName = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
                    val safeName = rawName.replace('\\', '/').substringAfterLast('/')
                    if (safeName.isBlank() || safeName == "." || safeName == "..") continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                    val childRel = if (relPrefix.isEmpty()) safeName else "$relPrefix/$safeName"

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        traverse(childId, childRel)
                    } else {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val dest = File(workspaceDir, childRel)
                        dest.parentFile?.mkdirs()
                        context.contentResolver.openInputStream(fileUri)?.use { input ->
                            dest.outputStream().buffered(32 * 1024).use { out ->
                                input.copyTo(out)
                            }
                        } ?: throw IllegalStateException("تعذر قراءة الملف من المجلد: $childRel")
                        val size = dest.length()
                        totalSizeBytes += size
                        val crc = ZipEngine.computeFileCrc32(dest)
                        collected.add(
                            ExtractedZipEntryMeta(
                                relativePath = childRel,
                                sizeBytes = size,
                                compressedBytes = size,
                                crc32 = crc
                            )
                        )
                        onProgress(AnalysisProgress("استيراد ملفات المجلد…", collected.size, collected.size + 1, childRel))
                    }
                }
            }
        }

        traverse(rootDocId, "")
        require(collected.isNotEmpty()) { "المجلد المختار فارغ ولا يحتوي على أي ملفات مود." }

        val fpDigest = MessageDigest.getInstance("SHA-256")
        fpDigest.update(rootName.toByteArray(StandardCharsets.UTF_8))
        collected.sortedBy { it.relativePath }.forEach {
            fpDigest.update("${it.relativePath}:${it.sizeBytes}:${it.crc32}".toByteArray(StandardCharsets.UTF_8))
        }
        val fingerprint = fpDigest.digest().joinToString("") { "%02x".format(it) }.take(16)

        finalizeWorkspaceImport(
            projectId = projectId,
            archiveName = rootName,
            archiveSizeBytes = totalSizeBytes,
            fingerprint = fingerprint,
            workspaceDir = workspaceDir,
            extractedMetas = collected,
            onProgress = onProgress
        )
    }

    suspend fun importDemoMod(
        onProgress: (AnalysisProgress) -> Unit
    ): ModProjectEntity = withContext(Dispatchers.IO) {
        val tempZip = File(context.cacheDir, "PZ_Mod_Demo.zip")
        try {
            DemoModGenerator.createDemoModZip(tempZip)
            importZipFileInternal(tempZip, "PZ_Mod_Demo.zip", onProgress)
        } finally {
            tempZip.delete()
        }
    }

    suspend fun importZipFileInternal(
        zipFile: File,
        archiveName: String,
        onProgress: (AnalysisProgress) -> Unit
    ): ModProjectEntity = withContext(Dispatchers.IO) {
        val projectId = UUID.randomUUID().toString()
        val projectRoot = File(context.filesDir, "projects/$projectId")
        val workspaceDir = File(projectRoot, "original")

        onProgress(AnalysisProgress("جاري فحص ضغط الأرشيف والتحقق الأمني…", 0, 1, archiveName))
        val zipResult = ZipEngine.extractArchive(
            archiveFile = zipFile,
            archiveName = archiveName,
            targetWorkspaceDir = workspaceDir
        ) { done, total, current ->
            onProgress(AnalysisProgress("استخراج الملفات من الأرشيف…", done, total, current))
        }

        if (zipFile.length() <= 128L * 1024L * 1024L) {
            runCatching {
                projectRoot.mkdirs()
                zipFile.copyTo(File(projectRoot, "source_archive.zip"), overwrite = true)
            }
        }

        finalizeWorkspaceImport(
            projectId = projectId,
            archiveName = archiveName,
            archiveSizeBytes = zipResult.archiveSizeBytes,
            fingerprint = zipResult.fingerprint,
            workspaceDir = workspaceDir,
            extractedMetas = zipResult.entries,
            onProgress = onProgress
        )
    }

    private suspend fun finalizeWorkspaceImport(
        projectId: String,
        archiveName: String,
        archiveSizeBytes: Long,
        fingerprint: String,
        workspaceDir: File,
        extractedMetas: List<ExtractedZipEntryMeta>,
        onProgress: (AnalysisProgress) -> Unit
    ): ModProjectEntity {
        val modInfo = ModInfoExtractor.extractFromWorkspace(workspaceDir, extractedMetas.map { it.relativePath })

        // Check if an existing project has the same fingerprint so we can recover existing translations if user re-imports
        val existingSameFingerprint = projectDao.getLatestByFingerprint(fingerprint)
        val priorTranslationsMap: Map<String, TranslationEntryEntity> = if (existingSameFingerprint != null) {
            entryDao.getEntriesForProject(existingSameFingerprint.id).associateBy { it.memoryKey }
        } else {
            emptyMap()
        }
        val memoryMap = memoryDao.getAllMemory().associateBy { it.memoryHash }

        val fileEntities = mutableListOf<ModFileEntity>()
        val entryEntities = mutableListOf<TranslationEntryEntity>()
        var supportedCount = 0
        var ignoredCount = 0
        var analyzedSoFar = 0

        for (chunk in extractedMetas.chunked(6)) {
            val chunkResults = coroutineScope {
                chunk.map { meta ->
                    async(Dispatchers.Default) {
                        val localFile = File(workspaceDir, meta.relativePath)
                        meta to FileAnalyzer.analyzeFile(meta.relativePath, localFile, meta.crc32)
                    }
                }.awaitAll()
            }
            for ((meta, resultPair) in chunkResults) {
                analyzedSoFar++
                onProgress(AnalysisProgress("تحليل بنية الملفات واستخراج النصوص…", analyzedSoFar, extractedMetas.size, meta.relativePath))
                val (report, extracted) = resultPair

                if (report.kind == FileKind.BINARY || report.kind == FileKind.UNSUPPORTED_TEXT || report.statusLabel == "متجاهل") {
                    ignoredCount++
                } else {
                    supportedCount++
                }

                fileEntities.add(
                    ModFileEntity(
                        projectId = projectId,
                        relativePath = report.path,
                        kind = report.kind.name,
                        sizeBytes = report.sizeBytes,
                        crc32 = report.crc32,
                        extractedCount = report.extractedCount,
                        statusLabel = report.statusLabel,
                        skipOrErrorReason = report.skipOrErrorReason,
                        duplicateKeysCsv = report.duplicateKeys.joinToString(", ")
                    )
                )

                for (item in extracted) {
                    val prior = priorTranslationsMap[item.memoryKey]
                    val mem = memoryMap[hashSource(item.sourceText)]
                    val restoredText = when {
                        prior != null && prior.translatedText.isNotBlank() -> prior.translatedText
                        mem != null && mem.translatedText.isNotBlank() &&
                            !PlaceholderProtector.hasMismatch(item.sourceText, mem.translatedText) -> mem.translatedText
                        else -> ""
                    }
                    val restoredStatus = when {
                        prior != null && prior.translatedText.isNotBlank() -> prior.status
                        restoredText.isNotBlank() -> TranslationStatus.AUTO_TRANSLATED.name
                        else -> TranslationStatus.PENDING.name
                    }
                    entryEntities.add(
                        TranslationEntryEntity(
                            projectId = projectId,
                            entryUid = item.id,
                            memoryKey = item.memoryKey,
                            filePath = item.filePath,
                            kind = item.kind.name,
                            format = item.format.name,
                            startOffset = item.startOffset,
                            endOffset = item.endOffset,
                            rawToken = item.rawToken,
                            sourceText = item.sourceText,
                            translatedText = restoredText,
                            status = restoredStatus,
                            keyName = item.keyName,
                            quoteChar = item.quoteChar.toString(),
                            longBracketEqCount = item.longBracketEqCount,
                            occIndex = item.occIndex
                        )
                    )
                }
            }
        }

        val gameStructure = GameStructureRegistry.detect(extractedMetas.map { it.relativePath }, workspaceDir)
        val now = System.currentTimeMillis()
        val project = ModProjectEntity(
            id = projectId,
            archiveName = archiveName,
            archiveSizeBytes = archiveSizeBytes,
            fingerprint = fingerprint,
            workspaceDirPath = workspaceDir.absolutePath,
            totalFiles = extractedMetas.size,
            supportedFiles = supportedCount,
            ignoredFiles = ignoredCount,
            createdAtMillis = now,
            updatedAtMillis = now,
            modDisplayName = modInfo.modName,
            modId = modInfo.modId,
            modVersion = modInfo.modVersion,
            gameType = gameStructure.gameType.name
        )

        projectDao.upsertProject(project)
        fileDao.insertFiles(fileEntities)
        entryDao.insertEntries(entryEntities)
        return project
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId)
        if (project != null) {
            File(project.workspaceDirPath).parentFile?.deleteRecursively()
        }
        projectDao.deleteProject(projectId)
    }

    suspend fun updateManualTranslation(
        entryId: Long,
        newTranslation: String,
        newStatus: TranslationStatus? = null,
        sourceType: String = "MANUAL"
    ) = withContext(Dispatchers.IO) {
        val current = entryDao.getEntryById(entryId) ?: return@withContext
        val (resolvedStatus, resolvedError) = evaluateStatusWithQa(current, newTranslation, newStatus)
        val attributedEngine = sourceType.ifBlank { current.translatedByEngine }

        entryDao.updateTranslationState(
            id = entryId,
            translated = newTranslation,
            status = resolvedStatus.name,
            lastError = resolvedError,
            translatedByEngine = attributedEngine
        )
        projectDao.touchProject(current.projectId)

        if (current.translatedText != newTranslation) {
            historyDao.insert(
                ChangeHistoryEntity(
                    projectId = current.projectId,
                    entryUid = current.entryUid,
                    filePath = current.filePath,
                    previousText = current.translatedText,
                    newText = newTranslation,
                    sourceType = sourceType
                )
            )
            if (!sourceType.startsWith("UNDO") && sourceType != "OPERATION_UNDO") {
                val proj = projectDao.getProjectById(current.projectId)
                val role = com.example.core.advanced.ContextAndConstraintEngine.classifyUiRole(current)
                operationDao.insert(
                    com.example.data.local.OperationRecordEntity(
                        projectId = current.projectId,
                        operationType = "ENTRY_EDIT",
                        targetPath = current.filePath,
                        entryId = current.id,
                        entryUid = current.entryUid,
                        beforeSnapshot = current.translatedText,
                        afterSnapshot = newTranslation,
                        summaryAr = "تعديل [${current.filePath}] (${role.labelAr}): ${current.sourceText.take(35)}",
                        causedError = resolvedStatus == TranslationStatus.NEEDS_REVIEW || resolvedStatus == TranslationStatus.FAILED,
                        errorDetail = resolvedError.orEmpty()
                    )
                )
                provenanceDao.insert(
                    com.example.data.local.TranslationProvenanceEntity(
                        projectId = current.projectId,
                        entryUid = current.entryUid,
                        filePath = current.filePath,
                        sourceText = current.sourceText,
                        translatedText = newTranslation,
                        engineOrOrigin = attributedEngine,
                        contextSummary = "${role.labelAr} · ${current.keyName ?: current.filePath}",
                        editedManually = sourceType == "MANUAL",
                        qaPassed = resolvedError == null,
                        modVersion = proj?.modVersion.orEmpty()
                    )
                )
            }
        }

        if (newTranslation.isNotBlank() && resolvedStatus == TranslationStatus.AUTO_TRANSLATED) {
            memoryDao.upsert(
                TranslationMemoryEntity(
                    memoryHash = hashSource(current.sourceText),
                    sourceText = current.sourceText,
                    translatedText = newTranslation,
                    contextHint = current.filePath
                )
            )
        }
    }

    private fun evaluateStatusWithQa(
        entry: TranslationEntryEntity,
        newTranslation: String,
        explicitStatus: TranslationStatus?
    ): Pair<TranslationStatus, String?> {
        if (newTranslation.isBlank()) {
            val st = explicitStatus ?: TranslationStatus.PENDING
            return st to null
        }
        if (explicitStatus == TranslationStatus.APPROVED ||
            explicitStatus == TranslationStatus.SKIPPED ||
            explicitStatus == TranslationStatus.FAILED ||
            explicitStatus == TranslationStatus.REJECTED
        ) {
            return explicitStatus to null
        }
        val eval = QualityAssuranceEngine.evaluateEntryQuality(
            item = QaInputItem(
                id = entry.id,
                entryUid = entry.entryUid,
                filePath = entry.filePath,
                sourceText = entry.sourceText,
                translatedText = newTranslation,
                status = explicitStatus ?: TranslationStatus.AUTO_TRANSLATED
            ),
            keepUntranslatedTerms = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS.toSet()
        )
        return if (eval.passed) {
            (explicitStatus ?: TranslationStatus.AUTO_TRANSLATED) to null
        } else {
            TranslationStatus.NEEDS_REVIEW to (eval.primaryReason ?: "يحتاج مراجعة جودة الترجمة")
        }
    }

    suspend fun setEntryStatus(entryId: Long, status: TranslationStatus) = withContext(Dispatchers.IO) {
        val current = entryDao.getEntryById(entryId) ?: return@withContext
        val error = if (status == TranslationStatus.REJECTED) "مرفوض يدوياً للمراجعة" else current.lastError
        entryDao.updateTranslationState(
            id = entryId,
            translated = if (status == TranslationStatus.REJECTED) "" else current.translatedText,
            status = status.name,
            lastError = error,
            translatedByEngine = current.translatedByEngine
        )
        if (status == TranslationStatus.APPROVED && current.translatedText.isNotBlank()) {
            memoryDao.upsert(
                TranslationMemoryEntity(
                    memoryHash = hashSource(current.sourceText),
                    sourceText = current.sourceText,
                    translatedText = current.translatedText,
                    contextHint = current.filePath
                )
            )
        }
        projectDao.touchProject(current.projectId)
    }

    suspend fun clearProjectTranslations(projectId: String) = withContext(Dispatchers.IO) {
        entryDao.clearAllTranslations(projectId)
        engineStatDao.clearForProject(projectId)
        projectDao.touchProject(projectId)
    }

    suspend fun markEntryNeedsReview(
        entryId: Long,
        translation: String,
        reason: String,
        translatedByEngine: String = ""
    ) = withContext(Dispatchers.IO) {
        val current = entryDao.getEntryById(entryId) ?: return@withContext
        entryDao.updateTranslationState(
            id = entryId,
            translated = translation,
            status = TranslationStatus.NEEDS_REVIEW.name,
            lastError = reason,
            translatedByEngine = translatedByEngine.ifBlank { current.translatedByEngine }
        )
        projectDao.touchProject(current.projectId)
    }

    suspend fun markEntryFailed(
        entryId: Long,
        errorMessage: String,
        translatedByEngine: String = ""
    ) = withContext(Dispatchers.IO) {
        val current = entryDao.getEntryById(entryId) ?: return@withContext
        entryDao.updateTranslationState(
            id = entryId,
            translated = current.translatedText,
            status = TranslationStatus.FAILED.name,
            lastError = errorMessage,
            translatedByEngine = translatedByEngine.ifBlank { current.translatedByEngine }
        )
        projectDao.touchProject(current.projectId)
    }

    suspend fun recordEngineAttempts(
        projectId: String,
        attempts: List<EngineAttemptRecord>,
        winningEngines: Collection<TranslationEngine> = emptyList()
    ) = withContext(Dispatchers.IO) {
        if (attempts.isEmpty() && winningEngines.isEmpty()) return@withContext
        val winsByEngine = winningEngines.groupingBy { it.name }.eachCount()
        val grouped = attempts.groupBy { it.engine.name }
        val allNames = (grouped.keys + winsByEngine.keys).distinct()
        val now = System.currentTimeMillis()
        for (name in allNames) {
            val recs = grouped[name].orEmpty()
            val addSucc = recs.count { it.succeeded }
            val addFail = recs.count { !it.succeeded }
            val addAccepted = recs.count { it.acceptedQuality }
            val addLat = recs.sumOf { it.latencyMs }
            val addWins = winsByEngine[name] ?: 0
            val lastErr = recs.lastOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
            val existing = engineStatDao.find(projectId, name)
            engineStatDao.upsert(
                EngineUsageStatEntity(
                    id = existing?.id ?: 0L,
                    projectId = projectId,
                    engineName = name,
                    successCount = (existing?.successCount ?: 0) + addSucc,
                    failureCount = (existing?.failureCount ?: 0) + addFail,
                    acceptedCount = (existing?.acceptedCount ?: 0) + addAccepted,
                    wonComparisonCount = (existing?.wonComparisonCount ?: 0) + addWins,
                    totalLatencyMs = (existing?.totalLatencyMs ?: 0L) + addLat,
                    lastError = lastErr ?: existing?.lastError,
                    updatedAtMillis = now
                )
            )
        }
    }

    suspend fun preloadTranslationCache(): PreloadedTranslationCache = withContext(Dispatchers.IO) {
        val memMap = memoryDao.getAllMemory()
            .filter { it.translatedText.isNotBlank() }
            .associate { it.memoryHash to it.translatedText }
        val fbMap = db.translationFeedbackDao().getAll()
            .filter { it.correctedArabic.isNotBlank() }
            .associate { it.sourceNormalized to it.correctedArabic }
        PreloadedTranslationCache(
            memoryByHash = memMap,
            feedbackByNormalizedSource = fbMap
        )
    }

    suspend fun applyTranslationBatchTransaction(
        projectId: String,
        updates: List<BatchEntryPersistUpdate>,
        attempts: List<EngineAttemptRecord> = emptyList(),
        winningEngines: Collection<TranslationEngine> = emptyList()
    ) = withContext(Dispatchers.IO) {
        if (updates.isEmpty() && attempts.isEmpty() && winningEngines.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val proj = projectDao.getProjectById(projectId)
        val modVersion = proj?.modVersion.orEmpty()

        db.withTransaction {
            if (updates.isNotEmpty()) {
                val updatedEntries = ArrayList<TranslationEntryEntity>(updates.size)
                val historyItems = mutableListOf<ChangeHistoryEntity>()
                val memItems = LinkedHashMap<String, TranslationMemoryEntity>()
                val provenanceItems = mutableListOf<com.example.data.local.TranslationProvenanceEntity>()

                for (u in updates) {
                    val cur = u.entry
                    val attributedEngine = u.engineName.ifBlank { cur.translatedByEngine }
                    updatedEntries.add(
                        cur.copy(
                            translatedText = u.newTranslation,
                            status = u.newStatus.name,
                            lastError = u.lastError,
                            translatedByEngine = attributedEngine,
                            updatedAtMillis = now
                        )
                    )
                    if (cur.translatedText != u.newTranslation && u.newTranslation.isNotBlank()) {
                        historyItems.add(
                            ChangeHistoryEntity(
                                projectId = projectId,
                                entryUid = cur.entryUid,
                                filePath = cur.filePath,
                                previousText = cur.translatedText,
                                newText = u.newTranslation,
                                sourceType = attributedEngine,
                                timestampMillis = now
                            )
                        )
                        provenanceItems.add(
                            com.example.data.local.TranslationProvenanceEntity(
                                projectId = projectId,
                                entryUid = cur.entryUid,
                                filePath = cur.filePath,
                                sourceText = cur.sourceText,
                                translatedText = u.newTranslation,
                                engineOrOrigin = attributedEngine,
                                contextSummary = cur.keyName ?: cur.filePath,
                                editedManually = false,
                                qaPassed = u.newStatus == TranslationStatus.AUTO_TRANSLATED,
                                modVersion = modVersion,
                                timestampMillis = now
                            )
                        )
                    }
                    if (u.newTranslation.isNotBlank() && u.newStatus == TranslationStatus.AUTO_TRANSLATED) {
                        val h = hashSource(cur.sourceText)
                        memItems[h] = TranslationMemoryEntity(
                            memoryHash = h,
                            sourceText = cur.sourceText,
                            translatedText = u.newTranslation,
                            contextHint = cur.filePath,
                            updatedAtMillis = now
                        )
                    }
                }

                entryDao.updateEntries(updatedEntries)
                if (historyItems.isNotEmpty()) historyDao.insertAll(historyItems)
                if (provenanceItems.isNotEmpty()) provenanceDao.insertAll(provenanceItems)
                if (memItems.isNotEmpty()) memoryDao.upsertAll(memItems.values.toList())
                projectDao.touchProject(projectId, now)
            }

            if (attempts.isNotEmpty() || winningEngines.isNotEmpty()) {
                recordEngineAttempts(projectId, attempts, winningEngines)
            }
        }
    }

    suspend fun detectIncrementalChangedFiles(projectId: String): Set<String> = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext emptySet()
        val workspaceDir = File(project.workspaceDirPath)
        if (!workspaceDir.exists()) return@withContext emptySet()
        val indexed = fileDao.getFilesForProject(projectId).associateBy { it.relativePath }
        val changed = linkedSetOf<String>()
        val rootPath = workspaceDir.canonicalFile.toPath()

        for ((relPath, meta) in indexed) {
            val f = File(workspaceDir, relPath)
            if (!f.exists()) {
                changed.add(relPath)
            } else {
                val diskCrc = ZipEngine.computeFileCrc32(f)
                if (diskCrc != meta.crc32) {
                    changed.add(relPath)
                }
            }
        }
        workspaceDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = rootPath.relativize(f.canonicalFile.toPath()).toString().replace('\\', '/')
            if (rel !in indexed && !rel.startsWith(".backup")) {
                changed.add(rel)
            }
        }
        changed
    }

    suspend fun filterChangedFilesCandidates(
        projectId: String,
        candidates: List<TranslationEntryEntity>,
        onlyChangedFiles: Boolean
    ): List<TranslationEntryEntity> = withContext(Dispatchers.IO) {
        if (!onlyChangedFiles || candidates.isEmpty()) return@withContext candidates
        val diskChanged = detectIncrementalChangedFiles(projectId)
        if (diskChanged.isNotEmpty()) {
            resyncWorkspaceIndex(projectId)
            val refreshed = entryDao.getEntriesForProject(projectId)
            val changedCandidates = refreshed.filter { e ->
                e.filePath in diskChanged &&
                    e.status != TranslationStatus.APPROVED.name &&
                    e.status != TranslationStatus.SKIPPED.name &&
                    (e.translatedText.isBlank() ||
                        e.status == TranslationStatus.FAILED.name ||
                        e.status == TranslationStatus.PENDING.name ||
                        e.status == TranslationStatus.NEEDS_REVIEW.name)
            }
            return@withContext changedCandidates
        }
        val allEntries = entryDao.getEntriesForProject(projectId)
        val byFile = allEntries.groupBy { it.filePath }
        val incompleteFiles = byFile.filterValues { fileEntries ->
            fileEntries.any {
                it.status == TranslationStatus.PENDING.name ||
                    it.status == TranslationStatus.FAILED.name ||
                    it.status == TranslationStatus.NEEDS_REVIEW.name ||
                    it.translatedText.isBlank()
            }
        }.keys
        if (incompleteFiles.isNotEmpty() && incompleteFiles.size < byFile.size) {
            return@withContext candidates.filter { it.filePath in incompleteFiles }
        }
        candidates
    }

    suspend fun translateEntriesHighSpeed(
        projectId: String,
        candidates: List<TranslationEntryEntity>,
        settings: TranslatorSettings,
        engineConfig: EngineConfig = settings.toEngineConfig(),
        isStopRequested: suspend () -> Boolean = { false },
        onProgress: suspend (HighSpeedProgressSnapshot) -> Unit = {}
    ): HighSpeedRunSummary {
        val project = projectDao.getProjectById(projectId)
            ?: throw IllegalStateException("المشروع غير موجود: $projectId")
        val allEntries = entryDao.getEntriesForProject(projectId)
        val cache = preloadTranslationCache()
        return HighSpeedTranslationOrchestrator.runParallelTranslation(
            context = context,
            projectId = projectId,
            workspaceDirPath = project.workspaceDirPath,
            candidates = candidates,
            cache = cache,
            hashFn = ::hashSource,
            apiClient = apiClient,
            engineConfig = engineConfig,
            batchSizeSetting = settings.batchSize,
            delayBetweenBatchesMs = settings.delayBetweenBatchesMs,
            timeoutSeconds = settings.timeoutSeconds,
            maxRetries = settings.maxRetries,
            protectedProperNouns = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS,
            isStopRequested = isStopRequested,
            persistBatch = { updates, stats, winners ->
                applyTranslationBatchTransaction(projectId, updates, stats, winners)
            },
            onProgress = onProgress,
            allProjectEntries = allEntries
        )
    }

    suspend fun translateSingleEntryWithGoogle(
        entryId: Long,
        timeoutSeconds: Int,
        maxRetries: Int,
        settings: TranslatorSettings = TranslatorSettings()
    ): Result<String> = withContext(Dispatchers.IO) {
        val entry = entryDao.getEntryById(entryId)
            ?: return@withContext Result.failure(IllegalStateException("النص غير موجود."))
        val proj = projectDao.getProjectById(entry.projectId)
        val ctx = proj?.let {
            com.example.core.advanced.ContextAndConstraintEngine.reconstructContextForProject(
                File(it.workspaceDirPath),
                listOf(entry)
            )[entryId]
        }
        val cfg = settings.toEngineConfig()
        val outcome = apiClient.translateBatchWithRetry(
            batch = listOf(
                TranslationBatchItem(
                    entryId = entry.id,
                    entryUid = entry.entryUid,
                    filePath = entry.filePath,
                    sourceText = entry.sourceText,
                    contextHint = ctx?.semanticHintForEngine.orEmpty(),
                    uiRoleHint = ctx?.uiRole?.name.orEmpty()
                )
            ),
            timeoutSeconds = timeoutSeconds,
            maxRetries = maxRetries,
            engineConfig = cfg
        )
        recordEngineAttempts(entry.projectId, outcome.engineAttemptStats, outcome.winningEngines.values)
        val accepted = outcome.accepted[entryId]
        val review = outcome.needsReview[entryId]
        val usedEngine = outcome.winningEngines[entryId] ?: outcome.reviewEngines[entryId] ?: cfg.engine
        when {
            accepted != null -> {
                updateManualTranslation(entryId, accepted, TranslationStatus.AUTO_TRANSLATED, usedEngine.name)
                Result.success("تمت الترجمة عبر ${usedEngine.labelAr} بنجاح.")
            }
            review != null -> {
                entryDao.updateTranslationState(
                    id = entryId,
                    translated = review.first,
                    status = TranslationStatus.NEEDS_REVIEW.name,
                    lastError = review.second,
                    translatedByEngine = usedEngine.name
                )
                Result.failure(IllegalStateException("الترجمة تحتاج مراجعة: ${review.second}"))
            }
            else -> {
                val err = outcome.errorMessage ?: "فشلت ترجمة النص عبر ${usedEngine.labelAr}."
                entryDao.updateTranslationState(
                    id = entryId,
                    translated = entry.translatedText,
                    status = TranslationStatus.FAILED.name,
                    lastError = err,
                    translatedByEngine = usedEngine.name
                )
                Result.failure(IllegalStateException(err))
            }
        }
    }

    suspend fun batchFindAndReplace(
        projectId: String,
        findText: String,
        replaceText: String,
        matchCase: Boolean,
        wholeWord: Boolean,
        targetEntryIds: Set<Long>? = null
    ): Int = withContext(Dispatchers.IO) {
        if (findText.isEmpty()) return@withContext 0
        val entries = entryDao.getEntriesForProject(projectId)
        val regex = if (wholeWord) {
            val opts = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex("""(?<![\p{L}\p{N}_])${Regex.escape(findText)}(?![\p{L}\p{N}_])""", opts)
        } else {
            val opts = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex(Regex.escape(findText), opts)
        }

        val updates = mutableListOf<Pair<Long, String>>()
        for (entry in entries) {
            if (targetEntryIds != null && entry.id !in targetEntryIds) continue
            if (entry.translatedText.isBlank()) continue
            val replaced = regex.replace(entry.translatedText) { replaceText }
            if (replaced != entry.translatedText) {
                updates.add(entry.id to replaced)
            }
        }
        applyBatchTextUpdates(projectId, updates, "FIND_REPLACE")
        updates.size
    }

    suspend fun undoLastEntryEdit(projectId: String, entryId: Long): Boolean = withContext(Dispatchers.IO) {
        val entry = entryDao.getEntryById(entryId) ?: return@withContext false
        val latest = historyDao.getLatestForEntry(projectId, entry.entryUid) ?: return@withContext false
        updateManualTranslation(
            entryId = entryId,
            newTranslation = latest.previousText,
            sourceType = "UNDO"
        )
        true
    }

    suspend fun testTranslationEngine(settings: TranslatorSettings): EngineTestResult = withContext(Dispatchers.IO) {
        apiClient.testEngineConnection(
            config = settings.toEngineConfig(),
            timeoutSeconds = settings.timeoutSeconds
        )
    }

    suspend fun runArabicGameAudit(projectId: String): ArabicGameAuditReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId)
            ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        ArabicPzShaper.inspectArabicGameSupport(
            workspaceDir = File(project.workspaceDirPath),
            relativePaths = files.map { it.relativePath },
            entries = entries.map { Triple(it.id, it.filePath, it.translatedText) }
        )
    }

    suspend fun findMemoryHit(sourceText: String): String? = withContext(Dispatchers.IO) {
        memoryDao.findByHash(hashSource(sourceText))?.translatedText?.takeIf { it.isNotBlank() }
    }

    suspend fun runQualityInspection(projectId: String): QualityReport = withContext(Dispatchers.IO) {
        val entries = entryDao.getEntriesForProject(projectId)
        val inputs = entries.map { e ->
            QaInputItem(
                id = e.id,
                entryUid = e.entryUid,
                filePath = e.filePath,
                sourceText = e.sourceText,
                translatedText = e.translatedText,
                status = runCatching { TranslationStatus.valueOf(e.status) }.getOrDefault(TranslationStatus.PENDING)
            )
        }
        QualityAssuranceEngine.inspect(
            items = inputs,
            keepUntranslatedTerms = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS.toSet()
        )
    }

    suspend fun runLocalizationAudit(projectId: String): LocalizationAuditResult = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId)
            ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val workspace = File(project.workspaceDirPath)
        val pairs = files.map { it.relativePath to File(workspace, it.relativePath) }
        FileAnalyzer.auditLocalization(pairs)
    }

    suspend fun exportCsvString(projectId: String): String = withContext(Dispatchers.IO) {
        CsvAndBackupEngine.exportCsv(entryDao.getEntriesForProject(projectId))
    }

    suspend fun importCsvString(projectId: String, csvText: String): CsvImportSummary = withContext(Dispatchers.IO) {
        val parsed = CsvAndBackupEngine.parseCsv(csvText)
        val current = entryDao.getEntriesForProject(projectId)
        val summary = CsvAndBackupEngine.applyCsv(parsed, current)
        applyBatchTextUpdates(projectId, summary.appliedUpdates, "CSV_IMPORT")
        summary
    }

    suspend fun exportMemoryJsonString(projectId: String): String = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        CsvAndBackupEngine.exportTranslationMemoryJson(project.archiveName, entryDao.getEntriesForProject(projectId))
    }

    suspend fun importMemoryJsonString(projectId: String, jsonText: String): MemoryImportSummary = withContext(Dispatchers.IO) {
        val current = entryDao.getEntriesForProject(projectId)
        val summary = CsvAndBackupEngine.parseAndMatchMemoryJson(jsonText, current)
        applyBatchTextUpdates(projectId, summary.appliedUpdates, "MEMORY")
        summary
    }

    suspend fun exportSessionBackupJsonString(projectId: String): String = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        CsvAndBackupEngine.exportSessionBackupJson(project, entryDao.getEntriesForProject(projectId))
    }

    suspend fun restoreSessionBackupJsonString(projectId: String, jsonText: String): SessionRestoreSummary = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val current = entryDao.getEntriesForProject(projectId)
        val summary = CsvAndBackupEngine.parseAndValidateSessionBackup(jsonText, project, current)
        applyBatchTextUpdates(projectId, summary.appliedUpdates, "SESSION_RESTORE")
        summary
    }

    private suspend fun applyBatchTextUpdates(
        projectId: String,
        updates: List<Pair<Long, String>>,
        sourceType: String
    ) {
        if (updates.isEmpty()) return
        val existingMap = entryDao.getEntriesForProject(projectId).associateBy { it.id }
        val toUpdate = mutableListOf<TranslationEntryEntity>()
        val history = mutableListOf<ChangeHistoryEntity>()
        val memories = mutableListOf<TranslationMemoryEntity>()

        val keepSet = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS.toSet()

        for ((id, newText) in updates) {
            val old = existingMap[id] ?: continue
            val eval = if (newText.isNotBlank()) {
                QualityAssuranceEngine.evaluateEntryQuality(
                    item = QaInputItem(old.id, old.entryUid, old.filePath, old.sourceText, newText, TranslationStatus.AUTO_TRANSLATED),
                    keepUntranslatedTerms = keepSet
                )
            } else null
            val status = when {
                newText.isBlank() -> TranslationStatus.PENDING.name
                eval != null && !eval.passed -> TranslationStatus.NEEDS_REVIEW.name
                else -> TranslationStatus.AUTO_TRANSLATED.name
            }
            val errMsg = eval?.takeIf { !it.passed }?.primaryReason
            toUpdate.add(
                old.copy(
                    translatedText = newText,
                    status = status,
                    lastError = errMsg,
                    translatedByEngine = sourceType.ifBlank { old.translatedByEngine },
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            history.add(
                ChangeHistoryEntity(
                    projectId = projectId,
                    entryUid = old.entryUid,
                    filePath = old.filePath,
                    previousText = old.translatedText,
                    newText = newText,
                    sourceType = sourceType
                )
            )
            if (newText.isNotBlank() && status == TranslationStatus.AUTO_TRANSLATED.name) {
                memories.add(
                    TranslationMemoryEntity(
                        memoryHash = hashSource(old.sourceText),
                        sourceText = old.sourceText,
                        translatedText = newText,
                        contextHint = old.filePath
                    )
                )
            }
        }
        entryDao.updateEntries(toUpdate)
        historyDao.insertAll(history)
        if (memories.isNotEmpty()) memoryDao.upsertAll(memories)
        val opRecords = updates.mapNotNull { (id, newText) ->
            val old = existingMap[id] ?: return@mapNotNull null
            if (old.translatedText == newText) return@mapNotNull null
            com.example.data.local.OperationRecordEntity(
                projectId = projectId,
                operationType = "ENTRY_EDIT",
                targetPath = old.filePath,
                entryId = old.id,
                entryUid = old.entryUid,
                beforeSnapshot = old.translatedText,
                afterSnapshot = newText,
                summaryAr = "عملية [$sourceType] على ${old.filePath}"
            )
        }
        if (opRecords.isNotEmpty()) operationDao.insertAll(opRecords)
        projectDao.touchProject(projectId)
    }

    suspend fun exportProjectZip(
        projectId: String,
        options: ExportOptions
    ): ExportReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)

        val exportItems = entries.map { e ->
            ExportTranslationItem(
                filePath = e.filePath,
                kind = FileKind.valueOf(e.kind),
                format = StringFormat.valueOf(e.format),
                startOffset = e.startOffset,
                endOffset = e.endOffset,
                rawToken = e.rawToken,
                sourceText = e.sourceText,
                translatedText = e.translatedText,
                quoteChar = e.quoteChar.firstOrNull() ?: '"'
            )
        }

        val outName = project.archiveName.removeSuffix(".zip").removeSuffix(".ZIP") + "_AR.zip"
        val outFile = File(context.cacheDir, "exports/$outName")
        val report = ZipExporter.exportProject(
            originalWorkspaceDir = File(project.workspaceDirPath),
            originalFiles = files.map { it.relativePath },
            items = exportItems,
            outputZipFile = outFile,
            options = options,
            placeholderChecker = { src, dst -> PlaceholderProtector.hasMismatch(src, dst) }
        )
        projectDao.markExported(projectId, outFile.absolutePath)
        report
    }

    suspend fun inspectLanguageProfile(
        projectId: String,
        mode: PzArabicCodeMode = PzArabicCodeMode.AUTO
    ): PzLanguageProfile = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        PzLanguageDetector.analyze(
            relativePaths = files.map { it.relativePath },
            workspaceDir = File(project.workspaceDirPath),
            mode = mode
        )
    }

    suspend fun buildComprehensiveReport(
        projectId: String,
        lastExportReport: ExportReport?
    ): ComprehensiveProjectReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        val qaReport = runQualityInspection(projectId)
        val settingsMode = runCatching { configStore.settingsFlow.first().toArabicCodeMode() }
            .getOrDefault(PzArabicCodeMode.AUTO)
        val langProfile = PzLanguageDetector.analyze(
            relativePaths = files.map { it.relativePath },
            workspaceDir = File(project.workspaceDirPath),
            mode = settingsMode
        )

        var existingArKeys = 0
        val workspace = File(project.workspaceDirPath)
        for (f in files) {
            if (TranslateTxtParser.isArabicTranslatePath(f.relativePath)) {
                val txt = runCatching { FileAnalyzer.decodeUtf8Strict(File(workspace, f.relativePath).readBytes()) }.getOrNull()
                if (txt != null) {
                    existingArKeys += TranslateTxtParser.parseKeysWithDuplicates(txt).first.size
                }
            }
        }

        val zipSummary = if (lastExportReport != null) {
            "تم إنشاء ZIP (${lastExportReport.outputFileCount} ملفاً، المعيار ${lastExportReport.resolvedArabicCode}، language.txt: ${lastExportReport.languageTxtFilesCount}) والتحقق من CRC32 بنجاح (الاختبار داخل اللعبة مطلوب بشكل مستقل)."
        } else {
            "لم يتم إنشاء ZIP بعد."
        }

        val engineStats = engineStatDao.getForProject(projectId)
        CsvAndBackupEngine.buildComprehensiveReport(
            project = project,
            files = files,
            entries = entries,
            qaReport = qaReport,
            lastExportSummary = zipSummary,
            newArKeys = lastExportReport?.mergedKeysAdded ?: entries.count { it.kind == FileKind.TRANSLATE.name && it.translatedText.isNotBlank() },
            existingArKeys = existingArKeys,
            conflictsCount = lastExportReport?.arConflictsCount ?: 0,
            languageProfileSummary = langProfile.detectionSummaryAr,
            diffAuditSummary = lastExportReport?.diffAuditSummary.orEmpty(),
            engineUsageStats = engineStats
        )
    }

    // ---- Game Structure, Code Repair, Final Verification & File Browser ----

    suspend fun analyzeGameStructure(projectId: String): GameStructureAnalysis = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        GameStructureRegistry.detect(files.map { it.relativePath }, File(project.workspaceDirPath))
    }

    suspend fun inspectProjectCode(projectId: String, mode: PzArabicCodeMode): CodeAnalysisReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val workspaceDir = File(project.workspaceDirPath)
        val langProfile = PzLanguageDetector.analyze(files.map { it.relativePath }, workspaceDir, mode)
        LuaCodeRepairEngine.inspectProjectCode(workspaceDir, files.map { it.relativePath }, langProfile.resolvedArabicCode)
    }

    suspend fun applyCodeIssueFix(projectId: String, issue: CodeIssue, mode: PzArabicCodeMode): CodePatchEntity = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val workspaceDir = File(project.workspaceDirPath)
        val langProfile = PzLanguageDetector.analyze(files.map { it.relativePath }, workspaceDir, mode)
        val patchResult = LuaCodeRepairEngine.applySafeRepair(
            workspaceDir = workspaceDir,
            relativePaths = files.map { it.relativePath },
            issue = issue,
            resolvedArabicCode = langProfile.resolvedArabicCode
        )
        val entity = persistCodePatchResult(projectId, patchResult)
        resyncWorkspaceIndex(projectId)
        entity
    }

    suspend fun applyAllCodeFixes(projectId: String, mode: PzArabicCodeMode): List<CodePatchEntity> = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val workspaceDir = File(project.workspaceDirPath)
        val langProfile = PzLanguageDetector.analyze(files.map { it.relativePath }, workspaceDir, mode)
        val results = LuaCodeRepairEngine.applyAllSafeRepairs(
            workspaceDir = workspaceDir,
            relativePaths = files.map { it.relativePath },
            resolvedArabicCode = langProfile.resolvedArabicCode
        )
        val saved = results.map { persistCodePatchResult(projectId, it) }
        if (saved.isNotEmpty()) {
            resyncWorkspaceIndex(projectId)
        }
        saved
    }

    private suspend fun persistCodePatchResult(projectId: String, patch: CodePatchResult): CodePatchEntity {
        val draft = CodePatchEntity(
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
        val insertedId = codePatchDao.insertPatch(draft)
        operationDao.insert(
            com.example.data.local.OperationRecordEntity(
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
        return draft.copy(id = insertedId)
    }

    suspend fun revertCodePatch(projectId: String, patchId: Long): Boolean = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext false
        val patch = codePatchDao.getPatchById(patchId) ?: return@withContext false
        if (patch.projectId != projectId || patch.reverted) return@withContext false
        val workspaceDir = File(project.workspaceDirPath)
        val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, patch.filePath)
        if (patch.beforeContent.isEmpty() && patch.backupPath.isBlank()) {
            if (target.exists()) target.delete()
        } else {
            target.parentFile?.mkdirs()
            target.writeText(patch.beforeContent, StandardCharsets.UTF_8)
        }
        codePatchDao.markReverted(patchId, true)
        resyncWorkspaceIndex(projectId)
        true
    }

    suspend fun revertSingleOperation(projectId: String, operationId: Long): Boolean = withContext(Dispatchers.IO) {
        val op = operationDao.getById(operationId) ?: return@withContext false
        if (op.projectId != projectId || op.reverted) return@withContext false
        when (op.operationType) {
            "ENTRY_EDIT" -> {
                val targetEntry = entryDao.getEntriesForProject(projectId)
                    .firstOrNull { it.entryUid == op.entryUid || (op.entryId > 0L && it.id == op.entryId) }
                    ?: return@withContext false
                val restoredStatus = if (op.beforeSnapshot.isBlank()) TranslationStatus.PENDING.name else TranslationStatus.AUTO_TRANSLATED.name
                entryDao.updateTranslationState(
                    id = targetEntry.id,
                    translated = op.beforeSnapshot,
                    status = restoredStatus,
                    lastError = null,
                    translatedByEngine = "OPERATION_UNDO"
                )
                operationDao.markReverted(operationId, true)
                projectDao.touchProject(projectId)
                true
            }
            "CODE_FIX", "FILE_EDIT" -> {
                val project = projectDao.getProjectById(projectId) ?: return@withContext false
                val workspaceDir = File(project.workspaceDirPath)
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, op.targetPath)
                if (op.beforeSnapshot.isEmpty() && op.backupPath.isBlank()) {
                    if (target.exists()) target.delete()
                } else {
                    target.parentFile?.mkdirs()
                    target.writeText(op.beforeSnapshot, StandardCharsets.UTF_8)
                }
                if (op.entryId > 0L && op.operationType == "CODE_FIX") {
                    codePatchDao.markReverted(op.entryId, true)
                }
                operationDao.markReverted(operationId, true)
                resyncWorkspaceIndex(projectId)
                true
            }
            else -> false
        }
    }

    suspend fun runFinalVerification(projectId: String, mode: PzArabicCodeMode): FinalModVerificationReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        val patches = codePatchDao.getPatches(projectId)
        val langProfile = PzLanguageDetector.analyze(files.map { it.relativePath }, File(project.workspaceDirPath), mode)
        FinalModVerifier.verify(
            project = project,
            files = files,
            entries = entries,
            codePatches = patches,
            resolvedArabicCode = langProfile.resolvedArabicCode
        )
    }

    suspend fun runUniversalOrchestrator(
        projectId: String,
        mode: LocalizationPipelineMode,
        arabicCodeMode: PzArabicCodeMode,
        runStressTest: Boolean = false
    ): UniversalOrchestrationReport = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val files = fileDao.getFilesForProject(projectId)
        val entries = entryDao.getEntriesForProject(projectId)
        val memory = memoryDao.getAllMemory()
        val history = historyDao.observeHistory(projectId).first()
        UniversalLocalizationOrchestrator.runFullPipeline(
            project = project,
            files = files,
            entries = entries,
            memory = memory,
            history = history,
            mode = mode,
            arabicCodeMode = arabicCodeMode,
            runStressTest = runStressTest
        )
    }

    suspend fun runAdaptiveOfflinePreparation(
        projectId: String,
        mode: LocalizationPipelineMode,
        arabicCodeMode: PzArabicCodeMode
    ): Pair<Int, UniversalOrchestrationReport> = withContext(Dispatchers.IO) {
        val entries = entryDao.getEntriesForProject(projectId)
        val memory = memoryDao.getAllMemory()
        val history = historyDao.observeHistory(projectId).first()
        val (plan, _) = MultiLayerAndAdaptiveEngine.execute(entries, memory, history, EngineMessageBus())

        var appliedCount = 0
        for ((entryId, translated) in plan.exactMemoryMatches) {
            updateManualTranslation(entryId, translated, TranslationStatus.AUTO_TRANSLATED, "MEMORY")
            appliedCount++
        }
        for ((entryId, pair) in plan.fuzzyMemoryMatches) {
            if (entryId !in plan.exactMemoryMatches) {
                updateManualTranslation(entryId, pair.first, TranslationStatus.NEEDS_REVIEW, "ADAPTIVE_FUZZY")
                appliedCount++
            }
        }
        val report = runUniversalOrchestrator(projectId, mode, arabicCodeMode, runStressTest = false)
        appliedCount to report
    }

    suspend fun runStressBenchmark(): StressTestResult = withContext(Dispatchers.Default) {
        StressTestingEngine.runBenchmark(iterations = 60).first
    }

    suspend fun resyncWorkspaceIndex(projectId: String) = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext
        val workspaceDir = File(project.workspaceDirPath)
        if (!workspaceDir.exists()) return@withContext
        val rootPath = workspaceDir.canonicalFile.toPath()
        val diskFiles = workspaceDir.walkTopDown().filter { it.isFile }.toList()

        val existingEntriesByMemKey = entryDao.getEntriesForProject(projectId).associateBy { it.memoryKey }
        val memoryMap = memoryDao.getAllMemory().associateBy { it.memoryHash }
        val newFileEntities = mutableListOf<ModFileEntity>()
        val newEntryEntities = mutableListOf<TranslationEntryEntity>()
        var supportedCount = 0
        var ignoredCount = 0

        for (file in diskFiles) {
            val rel = rootPath.relativize(file.canonicalFile.toPath()).toString().replace('\\', '/')
            val crc = ZipEngine.computeFileCrc32(file)
            val (report, extracted) = FileAnalyzer.analyzeFile(rel, file, crc)
            if (report.kind == FileKind.BINARY || report.kind == FileKind.UNSUPPORTED_TEXT || report.statusLabel == "متجاهل") {
                ignoredCount++
            } else {
                supportedCount++
            }
            newFileEntities.add(
                ModFileEntity(
                    projectId = projectId,
                    relativePath = report.path,
                    kind = report.kind.name,
                    sizeBytes = report.sizeBytes,
                    crc32 = report.crc32,
                    extractedCount = report.extractedCount,
                    statusLabel = report.statusLabel,
                    skipOrErrorReason = report.skipOrErrorReason,
                    duplicateKeysCsv = report.duplicateKeys.joinToString(", ")
                )
            )
            for (item in extracted) {
                val prior = existingEntriesByMemKey[item.memoryKey]
                val validPrior = prior?.takeIf { it.sourceText == item.sourceText }
                val mem = memoryMap[hashSource(item.sourceText)]
                val restoredText = when {
                    validPrior != null && validPrior.translatedText.isNotBlank() -> validPrior.translatedText
                    mem != null && mem.translatedText.isNotBlank() &&
                        !PlaceholderProtector.hasMismatch(item.sourceText, mem.translatedText) -> mem.translatedText
                    else -> ""
                }
                val restoredStatus = when {
                    validPrior != null -> validPrior.status
                    restoredText.isNotBlank() -> TranslationStatus.AUTO_TRANSLATED.name
                    else -> TranslationStatus.PENDING.name
                }
                newEntryEntities.add(
                    TranslationEntryEntity(
                        projectId = projectId,
                        entryUid = item.id,
                        memoryKey = item.memoryKey,
                        filePath = item.filePath,
                        kind = item.kind.name,
                        format = item.format.name,
                        startOffset = item.startOffset,
                        endOffset = item.endOffset,
                        rawToken = item.rawToken,
                        sourceText = item.sourceText,
                        translatedText = restoredText,
                        status = restoredStatus,
                        keyName = item.keyName,
                        quoteChar = item.quoteChar.toString(),
                        longBracketEqCount = item.longBracketEqCount,
                        occIndex = item.occIndex,
                        lastError = prior?.lastError
                    )
                )
            }
        }

        fileDao.deleteFilesForProject(projectId)
        fileDao.insertFiles(newFileEntities)
        entryDao.deleteEntriesForProject(projectId)
        entryDao.insertEntries(newEntryEntities)
        projectDao.updateProject(
            project.copy(
                totalFiles = diskFiles.size,
                supportedFiles = supportedCount,
                ignoredFiles = ignoredCount,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun listWorkspaceDirectory(projectId: String, subDir: String, onlyLanguageFiles: Boolean): List<BrowserNode> = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
        ModFileBrowserEngine.listWorkspaceDirectory(File(project.workspaceDirPath), subDir, onlyLanguageFiles)
    }

    suspend fun readWorkspaceFile(projectId: String, relPath: String): String = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        ModFileBrowserEngine.readWorkspaceText(File(project.workspaceDirPath), relPath)
    }

    suspend fun saveWorkspaceFileWithBackup(projectId: String, relPath: String, content: String): String? = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val workspace = File(project.workspaceDirPath)
        val before = runCatching { ModFileBrowserEngine.readWorkspaceText(workspace, relPath) }.getOrDefault("")
        val bkp = ModFileBrowserEngine.saveWorkspaceTextWithBackup(workspace, relPath, content)
        val diff = ModFileBrowserEngine.computeLineDiff(before, content)
            .filter { it.kind != com.example.core.files.DiffKind.EQUAL }
            .take(15)
            .joinToString("\n") { d ->
                when (d.kind) {
                    com.example.core.files.DiffKind.REMOVED -> "- ${d.content}"
                    com.example.core.files.DiffKind.ADDED -> "+ ${d.content}"
                    else -> d.content
                }
            }
        codePatchDao.insertPatch(
            CodePatchEntity(
                projectId = projectId,
                filePath = relPath,
                issueType = "MANUAL_FILE_EDIT",
                summaryAr = "تعديل يدوي وحفظ الملف $relPath مع نسخة احتياطية.",
                backupPath = bkp?.absolutePath.orEmpty(),
                beforeContent = before,
                afterContent = content,
                diffPreview = diff.ifBlank { "لا توجد تغييرات." }
            )
        )
        resyncWorkspaceIndex(projectId)
        bkp?.absolutePath
    }

    suspend fun restoreWorkspaceFileBackup(projectId: String, relPath: String): Boolean = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext false
        val ok = ModFileBrowserEngine.restoreLatestBackup(File(project.workspaceDirPath), relPath)
        if (ok) resyncWorkspaceIndex(projectId)
        ok
    }

    suspend fun createWorkspaceFolder(projectId: String, parentSubDir: String, folderName: String) = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        ModFileBrowserEngine.createWorkspaceFolder(File(project.workspaceDirPath), parentSubDir, folderName)
        Unit
    }

    suspend fun copyWorkspaceFiles(projectId: String, relPaths: List<String>, destSubDir: String): Int = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val count = ModFileBrowserEngine.copyWorkspaceItems(File(project.workspaceDirPath), relPaths, destSubDir)
        resyncWorkspaceIndex(projectId)
        count
    }

    suspend fun moveWorkspaceFiles(projectId: String, relPaths: List<String>, destSubDir: String): Int = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val count = ModFileBrowserEngine.moveWorkspaceItems(File(project.workspaceDirPath), relPaths, destSubDir)
        resyncWorkspaceIndex(projectId)
        count
    }

    suspend fun replaceWorkspaceFileFromUri(projectId: String, targetRelPath: String, uri: Uri) = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: throw IllegalStateException("المشروع غير موجود.")
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("تعذر قراءة الملف المختار للاستبدال.")
        ModFileBrowserEngine.replaceWorkspaceFileBytes(File(project.workspaceDirPath), targetRelPath, bytes)
        resyncWorkspaceIndex(projectId)
    }

    suspend fun searchInsideWorkspace(projectId: String, query: String, onlyLanguageFiles: Boolean): List<FileTextSearchHit> = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
        ModFileBrowserEngine.searchInsideWorkspaceFiles(File(project.workspaceDirPath), query, onlyLanguageFiles)
    }

    suspend fun getSourceArchiveFile(projectId: String): File? = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext null
        val root = File(project.workspaceDirPath).parentFile ?: return@withContext null
        File(root, "source_archive.zip").takeIf { it.exists() && it.length() > 0L }
    }

    suspend fun listSourceZipEntries(projectId: String, subDir: String, onlyLanguageFiles: Boolean): List<BrowserNode> = withContext(Dispatchers.IO) {
        val zipFile = getSourceArchiveFile(projectId) ?: return@withContext emptyList()
        ModFileBrowserEngine.listZipEntries(zipFile, subDir, onlyLanguageFiles)
    }

    suspend fun readSourceZipEntry(projectId: String, entryPath: String): String = withContext(Dispatchers.IO) {
        val zipFile = getSourceArchiveFile(projectId) ?: throw IllegalStateException("أرشيف ZIP المصدر غير محفوظ محلياً لهذا المشروع.")
        ModFileBrowserEngine.readZipEntryPreview(zipFile, entryPath)
    }

    suspend fun searchSourceZip(projectId: String, query: String, onlyLanguageFiles: Boolean): List<FileTextSearchHit> = withContext(Dispatchers.IO) {
        val zipFile = getSourceArchiveFile(projectId) ?: return@withContext emptyList()
        ModFileBrowserEngine.searchInsideZip(zipFile, query, onlyLanguageFiles)
    }

    suspend fun computeWorkspaceFileDiff(projectId: String, relPath: String): List<DiffLine> = withContext(Dispatchers.IO) {
        val project = projectDao.getProjectById(projectId) ?: return@withContext emptyList()
        val workspaceDir = File(project.workspaceDirPath)
        val currentText = runCatching { ModFileBrowserEngine.readWorkspaceText(workspaceDir, relPath) }.getOrDefault("")
        val backupRoot = File(workspaceDir.parentFile ?: workspaceDir, "backups")
        val earliestBackup = if (backupRoot.exists()) {
            backupRoot.listFiles()
                ?.filter { it.isDirectory && File(it, relPath).exists() }
                ?.minByOrNull { it.name }
                ?.let { File(it, relPath) }
        } else null
        val originalText = if (earliestBackup != null) {
            FileAnalyzer.decodeModTextWithFallback(earliestBackup.readBytes())
        } else {
            val patch = codePatchDao.getPatches(projectId).lastOrNull { it.filePath == relPath && !it.reverted }
            patch?.beforeContent ?: currentText
        }
        ModFileBrowserEngine.computeLineDiff(originalText, currentText)
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun resolveDocumentDisplayName(docUri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()
    }

    companion object {
        fun hashSource(source: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(source.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}
