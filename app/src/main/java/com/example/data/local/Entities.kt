package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "mod_projects")
data class ModProjectEntity(
    @PrimaryKey val id: String,
    val archiveName: String,
    val archiveSizeBytes: Long,
    val fingerprint: String,
    val workspaceDirPath: String,
    val totalFiles: Int,
    val supportedFiles: Int,
    val ignoredFiles: Int,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val lastExportedPath: String? = null,
    val modDisplayName: String = "",
    val modId: String = "",
    val modVersion: String = "",
    val gameType: String = "PROJECT_ZOMBOID"
)

@Entity(
    tableName = "mod_files",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class ModFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val relativePath: String,
    val kind: String,
    val sizeBytes: Long,
    val crc32: Long,
    val extractedCount: Int,
    val statusLabel: String,
    val skipOrErrorReason: String? = null,
    val duplicateKeysCsv: String = ""
)

@Entity(
    tableName = "translation_entries",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("projectId"),
        Index(value = ["projectId", "entryUid"], unique = true),
        Index(value = ["projectId", "filePath"])
    ]
)
data class TranslationEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val entryUid: String,
    val memoryKey: String,
    val filePath: String,
    val kind: String,
    val format: String,
    val startOffset: Int,
    val endOffset: Int,
    val rawToken: String,
    val sourceText: String,
    val translatedText: String = "",
    val status: String,
    val keyName: String? = null,
    val quoteChar: String = "\"",
    val longBracketEqCount: Int = 0,
    val occIndex: Int = 0,
    val lastError: String? = null,
    val translatedByEngine: String = "",
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "engine_usage_stats",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("projectId"),
        Index(value = ["projectId", "engineName"], unique = true)
    ]
)
data class EngineUsageStatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val engineName: String,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val acceptedCount: Int = 0,
    val wonComparisonCount: Int = 0,
    val totalLatencyMs: Long = 0L,
    val lastError: String? = null,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "translation_memory")
data class TranslationMemoryEntity(
    @PrimaryKey val memoryHash: String,
    val sourceText: String,
    val translatedText: String,
    val contextHint: String = "",
    val usageCount: Int = 1,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "change_history",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class ChangeHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val entryUid: String,
    val filePath: String,
    val previousText: String,
    val newText: String,
    val sourceType: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "translation_checkpoints")
data class TranslationCheckpointEntity(
    @PrimaryKey val projectId: String,
    val status: String,
    val retryFailedOnly: Boolean = false,
    val targetEntryIdsCsv: String = "",
    val totalQueued: Int = 0,
    val processedCount: Int = 0,
    val succeededCount: Int = 0,
    val failedCount: Int = 0,
    val needsReviewCount: Int = 0,
    val memoryHitsCount: Int = 0,
    val stringsPerMinute: Double = 0.0,
    val estimatedRemainingSeconds: Long = 0L,
    val lastProcessedEntryId: Long = 0L,
    val statusMessage: String = "",
    val lastError: String? = null,
    val startedAtMillis: Long = 0L,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "code_patches",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class CodePatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val filePath: String,
    val issueType: String,
    val summaryAr: String,
    val backupPath: String,
    val beforeContent: String,
    val afterContent: String,
    val diffPreview: String,
    val reverted: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "translation_provenance",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId"), Index(value = ["projectId", "entryUid"])]
)
data class TranslationProvenanceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val entryUid: String,
    val filePath: String,
    val sourceText: String,
    val translatedText: String,
    val engineOrOrigin: String,
    val contextSummary: String,
    val editedManually: Boolean,
    val qaPassed: Boolean,
    val modVersion: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "operation_records",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class OperationRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val operationType: String,
    val targetPath: String,
    val entryId: Long = 0L,
    val entryUid: String = "",
    val beforeSnapshot: String,
    val afterSnapshot: String,
    val backupPath: String = "",
    val summaryAr: String,
    val reverted: Boolean = false,
    val causedError: Boolean = false,
    val errorDetail: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "project_snapshots",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class ProjectSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val versionLabel: String,
    val releaseTag: String, // STABLE or EXPERIMENTAL
    val summaryAr: String,
    val changelogAr: String,
    val fileChecksumsJson: String,
    val snapshotDirPath: String,
    val fileCount: Int,
    val totalBytes: Long,
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "file_edit_history",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId"), Index(value = ["projectId", "filePath"])]
)
data class FileEditHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val filePath: String,
    val snapshotId: Long? = null,
    val operationSummaryAr: String,
    val beforeHash: String,
    val afterHash: String,
    val diffPreview: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "generated_test_results",
    foreignKeys = [
        ForeignKey(
            entity = ModProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class GeneratedTestResultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val suiteName: String,
    val testName: String,
    val category: String,
    val passed: Boolean,
    val durationMs: Long,
    val evidenceDetailAr: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "autonomous_tasks")
data class AutonomousTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val planId: String,
    val projectId: String,
    val goalTitleAr: String,
    val stageOrder: Int,
    val stageKey: String,
    val stageTitleAr: String,
    val dependenciesCsv: String = "",
    val parallelGroup: String = "",
    val status: String, // PENDING, RUNNING, PAUSED, COMPLETED, FAILED
    val retryCount: Int = 0,
    val maxRetries: Int = 3,
    val outputSummaryAr: String = "",
    val lastError: String? = null,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "translation_feedback_memory")
data class TranslationFeedbackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceNormalized: String,
    val sourceText: String,
    val rejectedTranslation: String,
    val correctedArabic: String,
    val contextHint: String = "",
    val filePath: String = "",
    val mistakeCategory: String = "GENERAL",
    val ruleSummaryAr: String = "",
    val confirmationCount: Int = 1,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "module_error_logs")
data class ModuleErrorLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val moduleId: String,
    val projectId: String? = null,
    val severity: String, // INFO, WARNING, ERROR
    val messageAr: String,
    val exceptionType: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "repair_outcomes",
    indices = [
        Index(value = ["issueSignature"]),
        Index(value = ["projectId"])
    ]
)
data class RepairOutcomeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val filePath: String,
    val issueSignature: String,
    val strategyName: String,
    val succeeded: Boolean,
    val causedRegression: Boolean = false,
    val rolledBack: Boolean = false,
    val detailAr: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

