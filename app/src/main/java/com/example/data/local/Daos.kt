package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ModProjectDao {
    @Query("SELECT * FROM mod_projects ORDER BY updatedAtMillis DESC")
    fun observeAllProjects(): Flow<List<ModProjectEntity>>

    @Query("SELECT * FROM mod_projects WHERE id = :projectId LIMIT 1")
    fun observeProject(projectId: String): Flow<ModProjectEntity?>

    @Query("SELECT * FROM mod_projects WHERE id = :projectId LIMIT 1")
    suspend fun getProjectById(projectId: String): ModProjectEntity?

    @Query("SELECT * FROM mod_projects WHERE fingerprint = :fingerprint ORDER BY updatedAtMillis DESC LIMIT 1")
    suspend fun getLatestByFingerprint(fingerprint: String): ModProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ModProjectEntity)

    @Update
    suspend fun updateProject(project: ModProjectEntity)

    @Query("UPDATE mod_projects SET updatedAtMillis = :updatedAt WHERE id = :projectId")
    suspend fun touchProject(projectId: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE mod_projects SET lastExportedPath = :exportPath, updatedAtMillis = :updatedAt WHERE id = :projectId")
    suspend fun markExported(projectId: String, exportPath: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM mod_projects WHERE id = :projectId")
    suspend fun deleteProject(projectId: String)
}

@Dao
interface ModFileDao {
    @Query("SELECT * FROM mod_files WHERE projectId = :projectId ORDER BY relativePath ASC")
    fun observeFilesForProject(projectId: String): Flow<List<ModFileEntity>>

    @Query("SELECT * FROM mod_files WHERE projectId = :projectId ORDER BY relativePath ASC")
    suspend fun getFilesForProject(projectId: String): List<ModFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiles(files: List<ModFileEntity>)

    @Query("DELETE FROM mod_files WHERE projectId = :projectId")
    suspend fun deleteFilesForProject(projectId: String)
}

@Dao
interface TranslationEntryDao {
    @Query("SELECT * FROM translation_entries WHERE projectId = :projectId ORDER BY id ASC")
    fun observeEntriesForProject(projectId: String): Flow<List<TranslationEntryEntity>>

    @Query("SELECT * FROM translation_entries WHERE projectId = :projectId ORDER BY id ASC")
    suspend fun getEntriesForProject(projectId: String): List<TranslationEntryEntity>

    @Query("SELECT * FROM translation_entries WHERE id = :id LIMIT 1")
    suspend fun getEntryById(id: Long): TranslationEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntries(entries: List<TranslationEntryEntity>)

    @Update
    suspend fun updateEntry(entry: TranslationEntryEntity)

    @Update
    suspend fun updateEntries(entries: List<TranslationEntryEntity>)

    @Query("UPDATE translation_entries SET translatedText = :translated, status = :status, lastError = :lastError, translatedByEngine = :translatedByEngine, updatedAtMillis = :updatedAt WHERE id = :id")
    suspend fun updateTranslationState(
        id: Long,
        translated: String,
        status: String,
        lastError: String?,
        translatedByEngine: String = "",
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE translation_entries SET translatedText = '', status = 'PENDING', translatedByEngine = '', lastError = NULL, updatedAtMillis = :updatedAt WHERE projectId = :projectId")
    suspend fun clearAllTranslations(projectId: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM translation_entries WHERE projectId = :projectId")
    suspend fun deleteEntriesForProject(projectId: String)
}

@Dao
interface EngineUsageStatDao {
    @Query("SELECT * FROM engine_usage_stats WHERE projectId = :projectId ORDER BY wonComparisonCount DESC, successCount DESC")
    fun observeForProject(projectId: String): Flow<List<EngineUsageStatEntity>>

    @Query("SELECT * FROM engine_usage_stats WHERE projectId = :projectId ORDER BY wonComparisonCount DESC, successCount DESC")
    suspend fun getForProject(projectId: String): List<EngineUsageStatEntity>

    @Query("SELECT * FROM engine_usage_stats WHERE projectId = :projectId AND engineName = :engineName LIMIT 1")
    suspend fun find(projectId: String, engineName: String): EngineUsageStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(stat: EngineUsageStatEntity)

    @Query("DELETE FROM engine_usage_stats WHERE projectId = :projectId")
    suspend fun clearForProject(projectId: String)
}

@Dao
interface TranslationMemoryDao {
    @Query("SELECT * FROM translation_memory ORDER BY updatedAtMillis DESC")
    fun observeAllMemory(): Flow<List<TranslationMemoryEntity>>

    @Query("SELECT * FROM translation_memory")
    suspend fun getAllMemory(): List<TranslationMemoryEntity>

    @Query("SELECT * FROM translation_memory WHERE memoryHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): TranslationMemoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: TranslationMemoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<TranslationMemoryEntity>)

    @Query("DELETE FROM translation_memory")
    suspend fun clearAll()
}

@Dao
interface ChangeHistoryDao {
    @Query("SELECT * FROM change_history WHERE projectId = :projectId ORDER BY timestampMillis DESC LIMIT 200")
    fun observeHistory(projectId: String): Flow<List<ChangeHistoryEntity>>

    @Query("SELECT * FROM change_history ORDER BY timestampMillis DESC LIMIT 100")
    fun observeAllHistory(): Flow<List<ChangeHistoryEntity>>

    @Query("SELECT * FROM change_history WHERE projectId = :projectId AND entryUid = :entryUid ORDER BY id DESC LIMIT 1")
    suspend fun getLatestForEntry(projectId: String, entryUid: String): ChangeHistoryEntity?

    @Insert
    suspend fun insert(event: ChangeHistoryEntity)

    @Insert
    suspend fun insertAll(events: List<ChangeHistoryEntity>)
}

@Dao
interface TranslationCheckpointDao {
    @Query("SELECT * FROM translation_checkpoints WHERE projectId = :projectId LIMIT 1")
    fun observeCheckpoint(projectId: String): Flow<TranslationCheckpointEntity?>

    @Query("SELECT * FROM translation_checkpoints WHERE projectId = :projectId LIMIT 1")
    suspend fun getCheckpoint(projectId: String): TranslationCheckpointEntity?

    @Query("SELECT * FROM translation_checkpoints WHERE status IN ('RUNNING', 'PAUSED') ORDER BY updatedAtMillis DESC")
    suspend fun getActiveCheckpoints(): List<TranslationCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: TranslationCheckpointEntity)

    @Query("UPDATE translation_checkpoints SET status = :status, statusMessage = :statusMessage, updatedAtMillis = :updatedAt WHERE projectId = :projectId")
    suspend fun updateStatus(
        projectId: String,
        status: String,
        statusMessage: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM translation_checkpoints WHERE projectId = :projectId")
    suspend fun deleteCheckpoint(projectId: String)
}

@Dao
interface CodePatchDao {
    @Query("SELECT * FROM code_patches WHERE projectId = :projectId ORDER BY timestampMillis DESC")
    fun observePatches(projectId: String): Flow<List<CodePatchEntity>>

    @Query("SELECT * FROM code_patches WHERE projectId = :projectId ORDER BY timestampMillis DESC")
    suspend fun getPatches(projectId: String): List<CodePatchEntity>

    @Query("SELECT * FROM code_patches WHERE id = :patchId LIMIT 1")
    suspend fun getPatchById(patchId: Long): CodePatchEntity?

    @Insert
    suspend fun insertPatch(patch: CodePatchEntity): Long

    @Query("UPDATE code_patches SET reverted = :reverted WHERE id = :patchId")
    suspend fun markReverted(patchId: Long, reverted: Boolean = true)
}

@Dao
interface TranslationProvenanceDao {
    @Query("SELECT * FROM translation_provenance WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC LIMIT 300")
    fun observeProvenance(projectId: String): Flow<List<TranslationProvenanceEntity>>

    @Query("SELECT * FROM translation_provenance WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForProject(projectId: String): List<TranslationProvenanceEntity>

    @Query("SELECT * FROM translation_provenance WHERE projectId = :projectId AND entryUid = :entryUid ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForEntry(projectId: String, entryUid: String): List<TranslationProvenanceEntity>

    @Insert
    suspend fun insertAll(records: List<TranslationProvenanceEntity>)

    @Insert
    suspend fun insert(record: TranslationProvenanceEntity): Long
}

@Dao
interface OperationRecordDao {
    @Query("SELECT * FROM operation_records WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC LIMIT 200")
    fun observeOperations(projectId: String): Flow<List<OperationRecordEntity>>

    @Query("SELECT * FROM operation_records WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForProject(projectId: String): List<OperationRecordEntity>

    @Query("SELECT * FROM operation_records WHERE id = :operationId LIMIT 1")
    suspend fun getById(operationId: Long): OperationRecordEntity?

    @Insert
    suspend fun insert(record: OperationRecordEntity): Long

    @Insert
    suspend fun insertAll(records: List<OperationRecordEntity>)

    @Query("UPDATE operation_records SET reverted = :reverted WHERE id = :operationId")
    suspend fun markReverted(operationId: Long, reverted: Boolean = true)

    @Query("UPDATE operation_records SET causedError = :causedError, errorDetail = :detail WHERE id = :operationId")
    suspend fun markError(operationId: Long, causedError: Boolean, detail: String)
}

@Dao
interface ProjectSnapshotDao {
    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId ORDER BY createdAtMillis DESC, id DESC")
    fun observeSnapshots(projectId: String): Flow<List<ProjectSnapshotEntity>>

    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId ORDER BY createdAtMillis DESC, id DESC")
    suspend fun getSnapshots(projectId: String): List<ProjectSnapshotEntity>

    @Query("SELECT * FROM project_snapshots WHERE id = :snapshotId LIMIT 1")
    suspend fun getSnapshotById(snapshotId: Long): ProjectSnapshotEntity?

    @Insert
    suspend fun insert(snapshot: ProjectSnapshotEntity): Long

    @Query("UPDATE project_snapshots SET releaseTag = :tag WHERE id = :snapshotId")
    suspend fun updateTag(snapshotId: Long, tag: String)
}

@Dao
interface FileEditHistoryDao {
    @Query("SELECT * FROM file_edit_history WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC LIMIT 200")
    fun observeForProject(projectId: String): Flow<List<FileEditHistoryEntity>>

    @Query("SELECT * FROM file_edit_history WHERE projectId = :projectId AND filePath = :filePath ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForFile(projectId: String, filePath: String): List<FileEditHistoryEntity>

    @Insert
    suspend fun insert(item: FileEditHistoryEntity): Long
}

@Dao
interface GeneratedTestResultDao {
    @Query("SELECT * FROM generated_test_results WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC")
    fun observeForProject(projectId: String): Flow<List<GeneratedTestResultEntity>>

    @Query("SELECT * FROM generated_test_results WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForProject(projectId: String): List<GeneratedTestResultEntity>

    @Insert
    suspend fun insertAll(results: List<GeneratedTestResultEntity>)

    @Query("DELETE FROM generated_test_results WHERE projectId = :projectId")
    suspend fun clearForProject(projectId: String)
}

@Dao
interface AutonomousTaskDao {
    @Query("SELECT * FROM autonomous_tasks WHERE projectId = :projectId ORDER BY stageOrder ASC, id ASC")
    fun observeForProject(projectId: String): Flow<List<AutonomousTaskEntity>>

    @Query("SELECT * FROM autonomous_tasks WHERE planId = :planId ORDER BY stageOrder ASC")
    suspend fun getPlanStages(planId: String): List<AutonomousTaskEntity>

    @Query("SELECT * FROM autonomous_tasks WHERE status IN ('PENDING', 'RUNNING', 'PAUSED') ORDER BY updatedAtMillis DESC")
    suspend fun getIncompleteStages(): List<AutonomousTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(stages: List<AutonomousTaskEntity>)

    @Update
    suspend fun updateStage(stage: AutonomousTaskEntity)

    @Query("UPDATE autonomous_tasks SET status = :status, updatedAtMillis = :now WHERE planId = :planId AND status IN ('PENDING', 'RUNNING')")
    suspend fun updatePlanActiveStatus(planId: String, status: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM autonomous_tasks WHERE projectId = :projectId")
    suspend fun clearForProject(projectId: String)
}

@Dao
interface TranslationFeedbackDao {
    @Query("SELECT * FROM translation_feedback_memory ORDER BY confirmationCount DESC, updatedAtMillis DESC LIMIT 300")
    fun observeAll(): Flow<List<TranslationFeedbackEntity>>

    @Query("SELECT * FROM translation_feedback_memory ORDER BY confirmationCount DESC, updatedAtMillis DESC")
    suspend fun getAll(): List<TranslationFeedbackEntity>

    @Query("SELECT * FROM translation_feedback_memory WHERE sourceNormalized = :norm LIMIT 1")
    suspend fun findExact(norm: String): TranslationFeedbackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TranslationFeedbackEntity): Long
}

@Dao
interface ModuleErrorLogDao {
    @Query("SELECT * FROM module_error_logs ORDER BY timestampMillis DESC, id DESC LIMIT 120")
    fun observeRecent(): Flow<List<ModuleErrorLogEntity>>

    @Query("SELECT * FROM module_error_logs ORDER BY timestampMillis DESC, id DESC LIMIT 120")
    suspend fun getRecent(): List<ModuleErrorLogEntity>

    @Insert
    suspend fun insert(log: ModuleErrorLogEntity): Long

    @Query("DELETE FROM module_error_logs")
    suspend fun clearAll()
}

@Dao
interface RepairOutcomeDao {
    @Query("SELECT * FROM repair_outcomes ORDER BY timestampMillis DESC, id DESC LIMIT 300")
    fun observeRecent(): Flow<List<RepairOutcomeEntity>>

    @Query("SELECT * FROM repair_outcomes ORDER BY timestampMillis DESC, id DESC LIMIT 300")
    suspend fun getAllRecent(): List<RepairOutcomeEntity>

    @Query("SELECT * FROM repair_outcomes WHERE issueSignature = :issueSignature ORDER BY timestampMillis DESC, id DESC LIMIT 50")
    suspend fun getForSignature(issueSignature: String): List<RepairOutcomeEntity>

    @Query("SELECT * FROM repair_outcomes WHERE projectId = :projectId ORDER BY timestampMillis DESC, id DESC LIMIT 150")
    suspend fun getForProject(projectId: String): List<RepairOutcomeEntity>

    @Insert
    suspend fun insert(outcome: RepairOutcomeEntity): Long

    @Insert
    suspend fun insertAll(outcomes: List<RepairOutcomeEntity>)
}

