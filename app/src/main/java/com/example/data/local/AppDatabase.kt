package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ModProjectEntity::class,
        ModFileEntity::class,
        TranslationEntryEntity::class,
        EngineUsageStatEntity::class,
        TranslationMemoryEntity::class,
        ChangeHistoryEntity::class,
        TranslationCheckpointEntity::class,
        CodePatchEntity::class,
        TranslationProvenanceEntity::class,
        OperationRecordEntity::class,
        ProjectSnapshotEntity::class,
        FileEditHistoryEntity::class,
        GeneratedTestResultEntity::class,
        AutonomousTaskEntity::class,
        TranslationFeedbackEntity::class,
        ModuleErrorLogEntity::class,
        RepairOutcomeEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun modProjectDao(): ModProjectDao
    abstract fun modFileDao(): ModFileDao
    abstract fun translationEntryDao(): TranslationEntryDao
    abstract fun engineUsageStatDao(): EngineUsageStatDao
    abstract fun translationMemoryDao(): TranslationMemoryDao
    abstract fun changeHistoryDao(): ChangeHistoryDao
    abstract fun translationCheckpointDao(): TranslationCheckpointDao
    abstract fun codePatchDao(): CodePatchDao
    abstract fun translationProvenanceDao(): TranslationProvenanceDao
    abstract fun operationRecordDao(): OperationRecordDao
    abstract fun projectSnapshotDao(): ProjectSnapshotDao
    abstract fun fileEditHistoryDao(): FileEditHistoryDao
    abstract fun generatedTestResultDao(): GeneratedTestResultDao
    abstract fun autonomousTaskDao(): AutonomousTaskDao
    abstract fun translationFeedbackDao(): TranslationFeedbackDao
    abstract fun moduleErrorLogDao(): ModuleErrorLogDao
    abstract fun repairOutcomeDao(): RepairOutcomeDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mod_projects ADD COLUMN modDisplayName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE mod_projects ADD COLUMN modId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE mod_projects ADD COLUMN modVersion TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mod_projects ADD COLUMN gameType TEXT NOT NULL DEFAULT 'PROJECT_ZOMBOID'")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `translation_checkpoints` (
                        `projectId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `retryFailedOnly` INTEGER NOT NULL,
                        `targetEntryIdsCsv` TEXT NOT NULL,
                        `totalQueued` INTEGER NOT NULL,
                        `processedCount` INTEGER NOT NULL,
                        `succeededCount` INTEGER NOT NULL,
                        `failedCount` INTEGER NOT NULL,
                        `needsReviewCount` INTEGER NOT NULL,
                        `memoryHitsCount` INTEGER NOT NULL,
                        `stringsPerMinute` REAL NOT NULL,
                        `estimatedRemainingSeconds` INTEGER NOT NULL,
                        `lastProcessedEntryId` INTEGER NOT NULL,
                        `statusMessage` TEXT NOT NULL,
                        `lastError` TEXT,
                        `startedAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `code_patches` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `issueType` TEXT NOT NULL,
                        `summaryAr` TEXT NOT NULL,
                        `backupPath` TEXT NOT NULL,
                        `beforeContent` TEXT NOT NULL,
                        `afterContent` TEXT NOT NULL,
                        `diffPreview` TEXT NOT NULL,
                        `reverted` INTEGER NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_code_patches_projectId` ON `code_patches` (`projectId`)")
            }
        }

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE translation_entries ADD COLUMN translatedByEngine TEXT NOT NULL DEFAULT ''")
                db.execSQL("DROP TABLE IF EXISTS `glossary_terms`")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `engine_usage_stats` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `engineName` TEXT NOT NULL,
                        `successCount` INTEGER NOT NULL,
                        `failureCount` INTEGER NOT NULL,
                        `acceptedCount` INTEGER NOT NULL,
                        `wonComparisonCount` INTEGER NOT NULL,
                        `totalLatencyMs` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `updatedAtMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_engine_usage_stats_projectId` ON `engine_usage_stats` (`projectId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_engine_usage_stats_projectId_engineName` ON `engine_usage_stats` (`projectId`, `engineName`)")
            }
        }

        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `translation_provenance` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `entryUid` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `sourceText` TEXT NOT NULL,
                        `translatedText` TEXT NOT NULL,
                        `engineOrOrigin` TEXT NOT NULL,
                        `contextSummary` TEXT NOT NULL,
                        `editedManually` INTEGER NOT NULL,
                        `qaPassed` INTEGER NOT NULL,
                        `modVersion` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_provenance_projectId` ON `translation_provenance` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_provenance_projectId_entryUid` ON `translation_provenance` (`projectId`, `entryUid`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `operation_records` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `operationType` TEXT NOT NULL,
                        `targetPath` TEXT NOT NULL,
                        `entryId` INTEGER NOT NULL,
                        `entryUid` TEXT NOT NULL,
                        `beforeSnapshot` TEXT NOT NULL,
                        `afterSnapshot` TEXT NOT NULL,
                        `backupPath` TEXT NOT NULL,
                        `summaryAr` TEXT NOT NULL,
                        `reverted` INTEGER NOT NULL,
                        `causedError` INTEGER NOT NULL,
                        `errorDetail` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_records_projectId` ON `operation_records` (`projectId`)")
            }
        }

        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `versionLabel` TEXT NOT NULL,
                        `releaseTag` TEXT NOT NULL,
                        `summaryAr` TEXT NOT NULL,
                        `changelogAr` TEXT NOT NULL,
                        `fileChecksumsJson` TEXT NOT NULL,
                        `snapshotDirPath` TEXT NOT NULL,
                        `fileCount` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `createdAtMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_snapshots_projectId` ON `project_snapshots` (`projectId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_edit_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `snapshotId` INTEGER,
                        `operationSummaryAr` TEXT NOT NULL,
                        `beforeHash` TEXT NOT NULL,
                        `afterHash` TEXT NOT NULL,
                        `diffPreview` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_edit_history_projectId` ON `file_edit_history` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_edit_history_projectId_filePath` ON `file_edit_history` (`projectId`, `filePath`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `generated_test_results` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `suiteName` TEXT NOT NULL,
                        `testName` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `passed` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `evidenceDetailAr` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_generated_test_results_projectId` ON `generated_test_results` (`projectId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `autonomous_tasks` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `planId` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `goalTitleAr` TEXT NOT NULL,
                        `stageOrder` INTEGER NOT NULL,
                        `stageKey` TEXT NOT NULL,
                        `stageTitleAr` TEXT NOT NULL,
                        `dependenciesCsv` TEXT NOT NULL,
                        `parallelGroup` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        `maxRetries` INTEGER NOT NULL,
                        `outputSummaryAr` TEXT NOT NULL,
                        `lastError` TEXT,
                        `updatedAtMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `translation_feedback_memory` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sourceNormalized` TEXT NOT NULL,
                        `sourceText` TEXT NOT NULL,
                        `rejectedTranslation` TEXT NOT NULL,
                        `correctedArabic` TEXT NOT NULL,
                        `contextHint` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `mistakeCategory` TEXT NOT NULL,
                        `ruleSummaryAr` TEXT NOT NULL,
                        `confirmationCount` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `module_error_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `moduleId` TEXT NOT NULL,
                        `projectId` TEXT,
                        `severity` TEXT NOT NULL,
                        `messageAr` TEXT NOT NULL,
                        `exceptionType` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `repair_outcomes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `issueSignature` TEXT NOT NULL,
                        `strategyName` TEXT NOT NULL,
                        `succeeded` INTEGER NOT NULL,
                        `causedRegression` INTEGER NOT NULL,
                        `rolledBack` INTEGER NOT NULL,
                        `detailAr` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_repair_outcomes_issueSignature` ON `repair_outcomes` (`issueSignature`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_repair_outcomes_projectId` ON `repair_outcomes` (`projectId`)")
            }
        }

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "ai_mod_translator.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
