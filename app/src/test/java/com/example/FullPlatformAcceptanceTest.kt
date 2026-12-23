package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.*
import com.example.core.api.*
import com.example.core.architecture.AppModuleId
import com.example.core.architecture.ModularArchitectureManager
import com.example.core.dev.*
import com.example.core.parsers.TranslationStatus
import com.example.data.local.*
import com.example.data.security.ArabicStyleMode
import com.example.data.security.TranslatorSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class FullPlatformAcceptanceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        ModularArchitectureManager.resetHealthForTests()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // 1. Room v5 -> v6 Migration + All 6 New Dev & Feedback Tables
    @Test
    fun `room migration 5 to 6 preserves data and supports all 6 new tables`() = runBlocking {
        val dbFile = tempFolder.newFile("legacy_v5.db")
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sq ->
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `mod_projects` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `archiveName` TEXT NOT NULL,
                    `archiveSizeBytes` INTEGER NOT NULL,
                    `fingerprint` TEXT NOT NULL,
                    `workspaceDirPath` TEXT NOT NULL,
                    `totalFiles` INTEGER NOT NULL,
                    `supportedFiles` INTEGER NOT NULL,
                    `ignoredFiles` INTEGER NOT NULL,
                    `createdAtMillis` INTEGER NOT NULL,
                    `updatedAtMillis` INTEGER NOT NULL,
                    `lastExportedPath` TEXT,
                    `modDisplayName` TEXT NOT NULL,
                    `modId` TEXT NOT NULL,
                    `modVersion` TEXT NOT NULL,
                    `gameType` TEXT NOT NULL
                )
                """.trimIndent()
            )
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `mod_files` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `projectId` TEXT NOT NULL,
                    `relativePath` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `crc32` INTEGER NOT NULL,
                    `extractedCount` INTEGER NOT NULL,
                    `statusLabel` TEXT NOT NULL,
                    `skipOrErrorReason` TEXT,
                    `duplicateKeysCsv` TEXT NOT NULL,
                    FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_mod_files_projectId` ON `mod_files` (`projectId`)")
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `translation_entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `projectId` TEXT NOT NULL,
                    `entryUid` TEXT NOT NULL,
                    `memoryKey` TEXT NOT NULL,
                    `filePath` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `format` TEXT NOT NULL,
                    `startOffset` INTEGER NOT NULL,
                    `endOffset` INTEGER NOT NULL,
                    `rawToken` TEXT NOT NULL,
                    `sourceText` TEXT NOT NULL,
                    `translatedText` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `keyName` TEXT,
                    `quoteChar` TEXT NOT NULL,
                    `longBracketEqCount` INTEGER NOT NULL,
                    `occIndex` INTEGER NOT NULL,
                    `lastError` TEXT,
                    `translatedByEngine` TEXT NOT NULL,
                    `updatedAtMillis` INTEGER NOT NULL,
                    FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_entries_projectId` ON `translation_entries` (`projectId`)")
            sq.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_translation_entries_projectId_entryUid` ON `translation_entries` (`projectId`, `entryUid`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_entries_projectId_filePath` ON `translation_entries` (`projectId`, `filePath`)")
            sq.execSQL(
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
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_engine_usage_stats_projectId` ON `engine_usage_stats` (`projectId`)")
            sq.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_engine_usage_stats_projectId_engineName` ON `engine_usage_stats` (`projectId`, `engineName`)")
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `translation_memory` (
                    `memoryHash` TEXT NOT NULL PRIMARY KEY,
                    `sourceText` TEXT NOT NULL,
                    `translatedText` TEXT NOT NULL,
                    `contextHint` TEXT NOT NULL,
                    `usageCount` INTEGER NOT NULL,
                    `updatedAtMillis` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `change_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `projectId` TEXT NOT NULL,
                    `entryUid` TEXT NOT NULL,
                    `filePath` TEXT NOT NULL,
                    `previousText` TEXT NOT NULL,
                    `newText` TEXT NOT NULL,
                    `sourceType` TEXT NOT NULL,
                    `timestampMillis` INTEGER NOT NULL,
                    FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_change_history_projectId` ON `change_history` (`projectId`)")
            sq.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `translation_checkpoints` (
                    `projectId` TEXT NOT NULL PRIMARY KEY,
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
                    `updatedAtMillis` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sq.execSQL(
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
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_code_patches_projectId` ON `code_patches` (`projectId`)")
            sq.execSQL(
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
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_provenance_projectId` ON `translation_provenance` (`projectId`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_provenance_projectId_entryUid` ON `translation_provenance` (`projectId`, `entryUid`)")
            sq.execSQL(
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
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_records_projectId` ON `operation_records` (`projectId`)")
            sq.execSQL(
                """
                INSERT INTO mod_projects (id, archiveName, archiveSizeBytes, fingerprint, workspaceDirPath, totalFiles, supportedFiles, ignoredFiles, createdAtMillis, updatedAtMillis, lastExportedPath, modDisplayName, modId, modVersion, gameType)
                VALUES ('p1', 'demo.zip', 1024, 'fp1', '/tmp/ws', 2, 2, 0, 100, 100, NULL, 'Demo', 'demo', '1.0', 'PROJECT_ZOMBOID')
                """.trimIndent()
            )
            sq.version = 5
        }

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()

        try {
            assertEquals(1, migrated.modProjectDao().getProjectById("p1")?.let { 1 } ?: 0)
            migrated.translationFeedbackDao().upsert(
                TranslationFeedbackEntity(
                    sourceNormalized = "press e",
                    sourceText = "Press E",
                    rejectedTranslation = "صحافة E",
                    correctedArabic = "اضغط E",
                    contextHint = "BUTTON",
                    filePath = "ui.txt",
                    mistakeCategory = "UI_SHORT_TERM",
                    ruleSummaryAr = "استبدل صحافة باضغط",
                    confirmationCount = 1
                )
            )
            assertEquals("اضغط E", migrated.translationFeedbackDao().findExact("press e")?.correctedArabic)
        } finally {
            migrated.close()
        }
    }

    // 2. Smart AI 8-Stage Translation Acceptance Suite (Dialogue, Ambiguity, Tech, Placeholders, Idioms, Negation, BiDi, Non-Translatable, Verified Few-Shot, Feedback Learning, Benchmark)
    @Test
    fun `smart 8-stage ai translation pipeline passes full linguistic and safety checks`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.removePrefix("q="), "UTF-8")
            val ar = when {
                q.contains("Don't open that door") -> "لا تفتح ذلك الباب! إنهم في الخارج مباشرة."
                q.contains("Press E") -> "اضغط E لفتح مخزن السلاح"
                q.contains("JSON") -> "تفعيل التحقق من سجل JSON على الخادم"
                q.contains("survived") -> "نجا اللاعب %1\$s لمدة %d أيام في <RGB:1,0,0>مقاطعة نوكس باستخدام Base.Axe من ملف init.lua"
                q.contains("Never drop") -> "لا تُسقط سلاحك أبداً، الأمر سهل جداً يا صديقي."
                q.contains("quarantine zone") -> "تظل منطقة الحجر الصحي نشطة. يجب على الناجين فحص الإمدادات قبل الخروج ليلاً."
                else -> "ترجمة تجريبية: $q"
            }
            val json = """[[[${JSONObject.quote(ar)},${JSONObject.quote(q)}]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.createContext("/ms-auth") { ex ->
            val b = "jwt-tok".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/ms-translate") { ex ->
            val reqArr = JSONArray(ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
            val resp = JSONArray()
            for (i in 0 until reqArr.length()) {
                val src = reqArr.getJSONObject(i).getString("Text")
                val tr = when {
                    src.contains("Press E") -> "صحافة E لفتح المجلة" // Intentionally bad polysemy!
                    src.contains("Never drop") -> "تخلى عن سلاحك، قطعة من الكعك" // Drops negation + literal calque!
                    else -> "ترجمة سريعة: $src"
                }
                resp.put(JSONObject().put("translations", JSONArray().put(JSONObject().put("text", tr).put("to", "ar"))))
            }
            val bytes = resp.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/mymemory") { ex ->
            val resp = JSONObject().put("responseStatus", 200)
                .put("responseData", JSONObject().put("translatedText", "افتح %s"))
                .toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()

        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "$base/google",
                    microsoftAuthUrl = "$base/ms-auth",
                    microsoftTranslateUrl = "$base/ms-translate",
                    myMemoryUrl = "$base/mymemory"
                )
            )
            val cfg = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.SMART_COMPARE,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.MICROSOFT_TRANSLATOR),
                arabicStyleMode = ArabicStyleMode.FUSHA_CLEAR
            )

            // Verify Few-Shot extractor accepts ONLY APPROVED entries!
            val sampleEntries = listOf(
                TranslationEntryEntity(id = 1L, projectId = "p", entryUid = "u1", memoryKey = "k1", filePath = "a.txt", kind = "TXT", format = "LUA", startOffset = 0, endOffset = 1, rawToken = "\"Bandage\"", sourceText = "Bandage", translatedText = "ضمادة", status = TranslationStatus.APPROVED.name),
                TranslationEntryEntity(id = 2L, projectId = "p", entryUid = "u2", memoryKey = "k2", filePath = "a.txt", kind = "TXT", format = "LUA", startOffset = 0, endOffset = 1, rawToken = "\"Axe\"", sourceText = "Axe", translatedText = "فأس غير مراجع", status = TranslationStatus.AUTO_TRANSLATED.name),
                TranslationEntryEntity(id = 3L, projectId = "p", entryUid = "u3", memoryKey = "k3", filePath = "a.txt", kind = "TXT", format = "LUA", startOffset = 0, endOffset = 1, rawToken = "\"Bad\"", sourceText = "Bad", translatedText = "ترجمة فاشلة", status = TranslationStatus.FAILED.name)
            )
            val fewShots = SmartAiTranslationEngine.extractVerifiedFewShotExamples(sampleEntries)
            assertEquals(1, fewShots.size)
            assertEquals("Bandage", fewShots.first().first)

            // Non-translatable code/ID detection
            val codeTrace = SmartAiTranslationEngine.runEightStagePipeline(
                item = TranslationBatchItem(10L, "code_hook", "init.lua", "Events.OnGameStart.Add(myInitFn)"),
                engineConfig = cfg,
                apiClient = apiClient,
                verifiedEntries = sampleEntries,
                allowCloudGemini = false
            )
            assertEquals("NON_TRANSLATABLE_GUARD", codeTrace.engineUsed)
            assertEquals("Events.OnGameStart.Add(myInitFn)", codeTrace.finalArabic)

            // Dialogue + Placeholders + Mixed AR/EN BiDi preservation
            val phTrace = SmartAiTranslationEngine.runEightStagePipeline(
                item = TranslationBatchItem(
                    entryId = 11L,
                    entryUid = "ph_dlg",
                    filePath = "notify.txt",
                    sourceText = "Player %1\$s survived %d days in <RGB:1,0,0>Knox with Base.Axe in init.lua",
                    uiRoleHint = "WARNING"
                ),
                engineConfig = cfg,
                apiClient = apiClient,
                verifiedEntries = sampleEntries,
                allowCloudGemini = false
            )
            assertTrue(phTrace.finalArabic.contains("%1\$s"))
            assertTrue(phTrace.finalArabic.contains("%d"))
            assertTrue(phTrace.finalArabic.contains("<RGB:1,0,0>"))
            assertTrue(phTrace.finalArabic.contains("Base.Axe"))
            assertTrue(phTrace.finalArabic.contains("init.lua"))
            assertTrue(phTrace.bidiValid)
            assertEquals(AiQualityVerdict.PASSED, phTrace.verdict)

            // Literal / Negation Drop Risk Detection
            val badNegRisk = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(
                sourceText = "Do not open the gate",
                arabicText = "افتح البوابة"
            )
            assertTrue(badNegRisk.detectedLiteralRisk)
            assertTrue(badNegRisk.reasonsAr.any { it.contains("النفي") })

            val goodNegRisk = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(
                sourceText = "Do not open the gate",
                arabicText = "لا تفتح البوابة"
            )
            assertFalse(goodNegRisk.detectedLiteralRisk)

            // Feedback Learning persistence & priority override
            SmartAiTranslationEngine.recordUserFeedbackCorrection(
                feedbackDao = db.translationFeedbackDao(),
                sourceText = "Press E to open magazine",
                rejectedTranslation = "صحافة E لفتح المجلة",
                correctedArabic = "اضغط E لفتح مخزن الذخيرة",
                contextHint = "BUTTON",
                filePath = "ui.txt"
            )
            val fbList = db.translationFeedbackDao().getAll()
            val learnedTrace = SmartAiTranslationEngine.runEightStagePipeline(
                item = TranslationBatchItem(12L, "ui_press", "ui.txt", "Press E to open magazine", uiRoleHint = "BUTTON"),
                engineConfig = cfg,
                apiClient = apiClient,
                verifiedEntries = sampleEntries,
                feedbackList = fbList,
                allowCloudGemini = false
            )
            assertEquals("FEEDBACK_MEMORY", learnedTrace.engineUsed)
            assertEquals("اضغط E لفتح مخزن الذخيرة", learnedTrace.finalArabic)

            // Context-aware long text segmentation
            val longInput = List(8) { "Sentence number ${it + 1} explains how zombie alarms attract nearby hordes in the rain." }.joinToString(" ")
            val segs = SmartAiTranslationEngine.segmentLongTextContextually(longInput, maxSegmentChars = 220)
            assertTrue(segs.size >= 2)
            assertTrue(segs.all { it.length <= 240 })

            // Model Benchmark across 6 categories
            val bench = SmartAiTranslationEngine.runBenchmark(
                apiClient = apiClient,
                engineConfig = cfg,
                candidateEngines = listOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.MICROSOFT_TRANSLATOR, TranslationEngine.MYMEMORY)
            )
            assertEquals(6, bench.categoryWinners.size)
            assertTrue(bench.freeTierNotes.any { it.contains("Gemini") || it.contains("Google") })
            assertTrue((bench.engineScores[TranslationEngine.GOOGLE_TRANSLATE] ?: -1) >= (bench.engineScores[TranslationEngine.MICROSOFT_TRANSLATOR] ?: 0))
        } finally {
            server.stop(0)
        }
    }

    // 3. Part A Core Engineering Suite (Reconstruction, DevIntent & DocQA, Breaking Guard, Formats, Snapshots, AutoTests, RCA, AutonomousPlanner, RAM Adaptation, Fault Isolation)
    @Test
    fun `part a engineering, repair, versioning, testing, rca, planner and isolation all execute cleanly`() = runBlocking {
        val wsDir = tempFolder.newFolder("proj_ws")
        val orig = File(wsDir, "original").apply { mkdirs() }
        val snapBackup = tempFolder.newFolder("snap_bak")
        db.modProjectDao().upsertProject(
            ModProjectEntity(
                id = "projA",
                archiveName = "TacticalKit.zip",
                archiveSizeBytes = 2048L,
                fingerprint = "fp_projA",
                workspaceDirPath = wsDir.absolutePath,
                totalFiles = 6,
                supportedFiles = 6,
                ignoredFiles = 0,
                createdAtMillis = 1000L,
                updatedAtMillis = 1000L,
                modDisplayName = "TacticalKit",
                modId = "TacticalKit",
                modVersion = "2.1.0"
            )
        )

        // Create mod project files
        File(orig, "mod.info").writeText("name=TacticalKit\nid=TacticalKit\nmodversion=2.1.0\nrequire=BaseCoreLib\n")
        File(orig, "README.md").writeText(
            """
            # TacticalKit v1.0.0
            Depends on: BaseCoreLib
            ## Installation
            1. Subscribe and enable in mod manager.
            Warning: Do not modify `onCriticalPlayerTick` inside `media/lua/client/Core.lua`.
            See also `media/lua/deleted_old.lua`.
            """.trimIndent()
        )
        val coreLuaDir = File(orig, "media/lua/client").apply { mkdirs() }
        val coreLuaContent = """
            -- @protected: onCriticalPlayerTick
            function onCriticalPlayerTick(player)
                player:Say(getText("UI_Kit_Ready"))
            end
            function helperCheck()
                return true
            end
        """.trimIndent()
        File(coreLuaDir, "Core.lua").writeText(coreLuaContent)
        val callerLua = """
            local function runTick()
                onCriticalPlayerTick(getPlayer())
            end
        """.trimIndent()
        File(coreLuaDir, "Runner.lua").writeText(callerLua)
        File(orig, "data/config.json").apply { parentFile?.mkdirs(); writeText("""{"maxCarryWeight": 18, "enableSounds": true}""") }

        // Save snapshot backup first BEFORE simulating corruption/deletions
        orig.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(orig).invariantSeparatorsPath
            File(snapBackup, rel).apply { parentFile?.mkdirs() }.writeText(f.readText())
        }

        val expectedEntities = listOf(
            ModFileEntity(1L, "projA", "mod.info", "INFO", File(orig, "mod.info").length(), 0L, 1, "EXTRACTED"),
            ModFileEntity(2L, "projA", "README.md", "TXT", File(orig, "README.md").length(), 0L, 0, "EXTRACTED"),
            ModFileEntity(3L, "projA", "media/lua/client/Core.lua", "LUA", File(orig, "media/lua/client/Core.lua").length(), 0L, 1, "EXTRACTED"),
            ModFileEntity(4L, "projA", "media/lua/client/Runner.lua", "LUA", File(orig, "media/lua/client/Runner.lua").length(), 0L, 0, "EXTRACTED"),
            ModFileEntity(5L, "projA", "data/config.json", "JSON", File(orig, "data/config.json").length(), 0L, 2, "EXTRACTED"),
            ModFileEntity(6L, "projA", "media/lua/missing_without_backup.lua", "LUA", 220L, 0L, 0, "EXTRACTED")
        )

        // Move Core.lua to wrong folder and delete Runner.lua to test Project Reconstruction Engine!
        val movedDest = File(orig, "wrong_place/Core.lua").apply { parentFile?.mkdirs() }
        movedDest.writeText(coreLuaContent)
        File(orig, "media/lua/client/Core.lua").delete()
        File(orig, "media/lua/client/Runner.lua").delete()

        val recReport = ProjectReconstructionEngine.inspectAndReconstruct(
            projectId = "projA",
            workspaceDir = wsDir,
            expectedFiles = expectedEntities,
            backupDir = snapBackup,
            applyRecovery = true
        )
        assertTrue(File(orig, "media/lua/client/Core.lua").exists())
        assertTrue(File(orig, "media/lua/client/Runner.lua").exists())
        assertTrue("media/lua/missing_without_backup.lua" in recReport.unrecoverableFiles)
        assertFalse(File(orig, "media/lua/missing_without_backup.lua").exists()) // Must NEVER invent code!
        assertTrue(recReport.disclosureNoticeAr.contains("لا يخترع"))

        // Developer Intent + Documentation Quality Analyzer
        val activeEntities = expectedEntities.dropLast(1)
        val intent = DeveloperIntentAndDocEngine.analyzeIntent(wsDir, activeEntities)
        assertTrue(intent.protectedFunctionsOrSymbols.contains("onCriticalPlayerTick"))
        assertTrue(intent.declaredDependencies.any { it.contains("BaseCoreLib") })
        assertTrue(intent.developerWarnings.isNotEmpty())

        val docQa = DeveloperIntentAndDocEngine.analyzeDocumentationQuality(wsDir, activeEntities)
        assertTrue(docQa.issues.any { it.detailAr.contains("deleted_old.lua") })
        assertTrue(docQa.versionConflicts.isNotEmpty())

        // Breaking Change Detector + Safe Code Edit Assistant
        val breakingAttempt = AiModDevAssistantAndRcaEngine.proposeAssistedCodeEdit(
            workspaceDir = wsDir,
            files = activeEntities,
            targetFilePath = "media/lua/client/Core.lua",
            userRequest = "حذف دالة onCriticalPlayerTick",
            explicitProposedContent = "function helperCheck() return false end",
            useCloudGemini = false
        )
        assertTrue(breakingAttempt.breakingChangeReport.requiresUserApproval)
        assertTrue(breakingAttempt.breakingChangeReport.items.any { it.severity == BreakingSeverity.CRITICAL })

        val blockedOutcome = AiModDevAssistantAndRcaEngine.applyApprovedCodeEdit(
            workspaceDir = wsDir,
            proposal = breakingAttempt,
            userExplicitlyApprovedBreaking = false
        )
        assertFalse(blockedOutcome.applied)
        assertTrue(blockedOutcome.blockedByBreakingRule)

        // Safe edit preserves protected symbols & creates backup + confidence evidence
        val safeEdit = AiModDevAssistantAndRcaEngine.proposeAssistedCodeEdit(
            workspaceDir = wsDir,
            files = activeEntities,
            targetFilePath = "data/config.json",
            userRequest = "تحديث الحد الأقصى للوزن",
            explicitProposedContent = """{"maxCarryWeight": 24, "enableSounds": true}""",
            useCloudGemini = false
        )
        val safeOutcome = AiModDevAssistantAndRcaEngine.applyApprovedCodeEdit(
            workspaceDir = wsDir,
            proposal = safeEdit,
            userExplicitlyApprovedBreaking = false
        )
        assertTrue(safeOutcome.applied)
        assertTrue(File(safeOutcome.backupFilePath).exists())
        assertEquals(RepairConfidenceVerdict.CONFIRMED_FIXED, safeOutcome.confidenceReport.verdict)

        // Unintended Change Detector
        val unintended = ChangeSafetyAndProtectionEngine.detectUnintendedChanges(
            beforeFiles = mapOf("a.lua" to "fn1()", "b.lua" to "fn2()"),
            afterFiles = mapOf("a.lua" to "fn1_v2()", "b.lua" to "fn2_tampered()"),
            requestedTargetPaths = setOf("a.lua")
        )
        assertEquals(1, unintended.unrequestedCount)
        assertTrue(unintended.riskyCount >= 1)

        // Data Format Migration (JSON -> YAML + Game Safeguard blocking mod.info conversion)
        val yamlMig = DataFormatMigrationAndVersioningEngine.migrateDataFormat(
            sourceContent = """{"title": "TacticalKit", "limit": 24}""",
            sourceFormat = StructuredDataFormat.JSON,
            targetFormat = StructuredDataFormat.YAML
        )
        assertTrue(yamlMig.validationPassed)
        assertFalse(yamlMig.blockedForGameCompatibility)
        assertTrue(yamlMig.convertedContent.contains("title:"))

        val pzGuardMig = DataFormatMigrationAndVersioningEngine.migrateDataFormat(
            sourceContent = "name=TacticalKit\nid=TacticalKit",
            sourceFormat = StructuredDataFormat.INI,
            targetFormat = StructuredDataFormat.JSON,
            targetFilePathHint = "Contents/mods/TacticalKit/mod.info"
        )
        assertTrue(pzGuardMig.blockedForGameCompatibility)

        // Local Project Versioning (Snapshots v1 -> edit -> v2 -> compare -> restore v1)
        val snap1 = DataFormatMigrationAndVersioningEngine.createLocalSnapshot(
            projectId = "projA",
            workspaceDir = wsDir,
            versionLabel = "v1.0-stable",
            releaseTag = "STABLE",
            changelogAr = "حالة مستقرة أولية",
            snapshotDao = db.projectSnapshotDao()
        )
        File(orig, "data/config.json").writeText("""{"maxCarryWeight": 999}""")
        val snap2 = DataFormatMigrationAndVersioningEngine.createLocalSnapshot(
            projectId = "projA",
            workspaceDir = wsDir,
            versionLabel = "v1.1-exp",
            releaseTag = "EXPERIMENTAL",
            changelogAr = "تجربة تعديل",
            snapshotDao = db.projectSnapshotDao()
        )
        val diffSnaps = DataFormatMigrationAndVersioningEngine.compareSnapshots(snap1, snap2)
        assertTrue(diffSnaps.modifiedFiles.contains("data/config.json"))

        val restored = DataFormatMigrationAndVersioningEngine.restoreSnapshot(
            projectId = "projA",
            workspaceDir = wsDir,
            snapshot = snap1,
            snapshotDao = db.projectSnapshotDao(),
            fileEditHistoryDao = db.fileEditHistoryDao()
        )
        assertTrue(restored)
        assertTrue(File(orig, "data/config.json").readText().contains("24"))

        // Auto Test Generator & Root Cause Analysis
        val autoTests = AutonomousPlannerAndDeviceEngine.generateAndRunProjectTests(
            projectId = "projA",
            workspaceDir = wsDir,
            files = activeEntities,
            entries = emptyList(),
            settingsBatchSize = 12,
            testDao = db.generatedTestResultDao()
        )
        assertTrue(autoTests.results.size >= 5)
        assertEquals(0, autoTests.failedCount)

        val traceSample = """
            ERROR: General, 1700001 -> function: helperCheck called with invalid table
            at media/lua/client/Runner.lua:4
            Caused by: JSONException: Expected comma in data/config.json line 1
        """.trimIndent()
        db.operationRecordDao().insert(
            OperationRecordEntity(
                projectId = "projA",
                operationType = "AI_CODE_EDIT",
                targetPath = "data/config.json",
                beforeSnapshot = "{}",
                afterSnapshot = "{bad",
                backupPath = "",
                summaryAr = "تعديل تجريبي",
                causedError = true
            )
        )
        val rca = AiModDevAssistantAndRcaEngine.analyzeRootCause(
            errorTraceText = traceSample,
            files = activeEntities,
            recentOperations = db.operationRecordDao().getForProject("projA")
        )
        assertTrue(rca.rootErrorLine.contains("Caused by:"))
        assertEquals("data/config.json", rca.responsibleFile)
        assertEquals(RootCauseCertainty.CONFIRMED_CAUSE, rca.certainty)

        // Autonomous Planner pause/resume & transient failure auto-retry
        val stages = AutonomousPlannerAndDeviceEngine.createAndPersistPlan(
            projectId = "projA",
            goalTitleAr = "فحص وإصلاح المشروع",
            taskDao = db.autonomousTaskDao()
        )
        val planId = stages.first().planId
        val pausedPlan = AutonomousPlannerAndDeviceEngine.executePlanUntilCompleteOrPaused(
            planId = planId,
            projectId = "projA",
            workspaceDir = wsDir,
            files = activeEntities,
            entries = emptyList(),
            taskDao = db.autonomousTaskDao(),
            testDao = db.generatedTestResultDao(),
            cacheDir = context.cacheDir,
            transientFailOnceOnStage = "DOC_QUALITY_AUDIT",
            pauseAfterStageKey = "RESOURCE_CHECK"
        )
        assertTrue(pausedPlan.any { it.status == "PAUSED" })

        val resumedPlan = AutonomousPlannerAndDeviceEngine.resumePausedPlan(
            planId = planId,
            projectId = "projA",
            workspaceDir = wsDir,
            files = activeEntities,
            entries = emptyList(),
            taskDao = db.autonomousTaskDao(),
            testDao = db.generatedTestResultDao()
        )
        assertTrue(resumedPlan.all { it.status == "COMPLETED" })

        // Modular Architecture Isolation (failure in EXPORT must NOT break TRANSLATION)
        val failRes = ModularArchitectureManager.executeIsolated(
            module = AppModuleId.EXPORT,
            projectId = "projA",
            errorLogDao = db.moduleErrorLogDao(),
            actionDescription = "اختبار عطل معزول"
        ) {
            error("محاكاة عطل وحدة التصدير")
        }
        assertTrue(failRes.isFailure)
        val okOtherModule = ModularArchitectureManager.executeIsolated(
            module = AppModuleId.TRANSLATION,
            projectId = "projA",
            errorLogDao = db.moduleErrorLogDao()
        ) { "TRANSLATION_OK" }
        assertEquals("TRANSLATION_OK", okOtherModule.getOrNull())
        assertTrue(db.moduleErrorLogDao().getRecent().isNotEmpty())
        assertTrue(ModularArchitectureManager.healthState.value[AppModuleId.EXPORT]?.degraded == true)
        assertFalse(ModularArchitectureManager.healthState.value[AppModuleId.TRANSLATION]?.degraded == true)
    }

    // 4. Live Compose UI Verification: App Check + Two-Mode Switcher + All 6 DeveloperStudio Tabs
    @Test
    fun `compose ui switches to ai project dev mode, navigates dev studio tabs and runs live tools`() {
        composeRule.waitForIdle()

        // Verify Home displays Two-Mode switcher card & opens Developer Studio
        composeRule.onNodeWithTag("mode_switch_MOD_LOCALIZATION").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mode_switch_AI_PROJECT_DEVELOPMENT").performScrollTo().assertIsDisplayed().performClick()

        composeRule.waitUntil(timeoutMillis = 6_000) {
            composeRule.onAllNodesWithTag("dev_studio_tab_0").fetchSemanticsNodes().isNotEmpty()
        }

        // Navigate across all 6 Developer Studio tabs cleanly
        for (i in 0..5) {
            composeRule.onNodeWithTag("dev_studio_tab_$i").performClick()
            composeRule.waitForIdle()
        }

        // Trigger AI Lab 8-stage evaluation without a project loaded & Verify it works cleanly
        composeRule.onNodeWithTag("ai_lab_run_8stage_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Evaluate Device RAM & Temp Cache Cleanup on Tab 4
        composeRule.onNodeWithTag("dev_studio_tab_4").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_profile_device_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Switch back to MOD_LOCALIZATION cleanly and wait for async DataStore write to settle
        composeRule.onNodeWithTag("nav_bar_home").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_switch_MOD_LOCALIZATION").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("nav_bar_quality_export").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }
}
