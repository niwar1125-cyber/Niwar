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
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.example.core.arabic.ArabicPzShaper
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.files.DiffKind
import com.example.core.files.ModFileBrowserEngine
import com.example.core.games.GameStructureRegistry
import com.example.core.games.GameType
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.FinalModVerifier
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.TranslationProgressCalculator
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportTranslationItem
import com.example.core.zip.ZipExporter
import com.example.data.local.AppDatabase
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationMemoryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.workers.BackgroundTranslationWorker
import com.example.workers.TranslationCheckpointStatus
import com.sun.net.httpserver.HttpServer
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class ModUpgradeSystemsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var tempWorkspaceRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempWorkspaceRoot = File(context.cacheDir, "upgrade_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempWorkspaceRoot.deleteRecursively()
    }

    @Test
    fun `room MIGRATION_2_3 preserves v2 project rows and adds checkpoints and code_patches`() {
        val dbFile = File(tempWorkspaceRoot, "v2_migration_test.db")
        val sqlDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqlDb.execSQL(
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
                `modDisplayName` TEXT NOT NULL DEFAULT '',
                `modId` TEXT NOT NULL DEFAULT '',
                `modVersion` TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        sqlDb.execSQL(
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
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_mod_files_projectId` ON `mod_files` (`projectId`)")
        sqlDb.execSQL(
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
                `updatedAtMillis` INTEGER NOT NULL,
                FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_entries_projectId` ON `translation_entries` (`projectId`)")
        sqlDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_translation_entries_projectId_entryUid` ON `translation_entries` (`projectId`, `entryUid`)")
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_translation_entries_projectId_filePath` ON `translation_entries` (`projectId`, `filePath`)")
        sqlDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `glossary_terms` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `sourceTerm` TEXT NOT NULL,
                `targetTerm` TEXT NOT NULL,
                `contextDescription` TEXT NOT NULL,
                `termType` TEXT NOT NULL,
                `priority` INTEGER NOT NULL,
                `keepUntranslated` INTEGER NOT NULL,
                `updatedAtMillis` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_glossary_terms_sourceTerm` ON `glossary_terms` (`sourceTerm`)")
        sqlDb.execSQL(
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
        sqlDb.execSQL(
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
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_change_history_projectId` ON `change_history` (`projectId`)")
        sqlDb.execSQL(
            """
            INSERT INTO mod_projects (id, archiveName, archiveSizeBytes, fingerprint, workspaceDirPath, totalFiles, supportedFiles, ignoredFiles, createdAtMillis, updatedAtMillis, modDisplayName, modId, modVersion)
            VALUES ('legacy_p1', 'LegacyMod.zip', 1024, 'fp_v2', '/tmp/legacy', 3, 2, 1, 1000, 2000, 'Legacy Mod', 'legacy_mod', '1.0')
            """.trimIndent()
        )
        sqlDb.version = 2
        sqlDb.close()

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()

        runBlocking {
            val loaded = migratedDb.modProjectDao().getProjectById("legacy_p1")
            assertNotNull(loaded)
            assertEquals("LegacyMod.zip", loaded?.archiveName)
            assertEquals("PROJECT_ZOMBOID", loaded?.gameType)
            assertTrue(migratedDb.engineUsageStatDao().getForProject("legacy_p1").isEmpty())
        }
        migratedDb.close()
    }

    @Test
    fun `file browser engine supports direct zip browse, workspace ops, backup, diff and rollback`() {
        val projDir = File(tempWorkspaceRoot, "proj")
        val origDir = File(projDir, "original").apply { mkdirs() }
        val enFile = File(origDir, "media/lua/shared/Translate/EN/UI_EN.txt").apply {
            parentFile?.mkdirs()
            writeText("UI_EN = {\n    UI_Hello = \"Hello\",\n}\n", StandardCharsets.UTF_8)
        }
        assertTrue(enFile.exists())

        // Zip browse & search without extraction
        val zipFile = File(projDir, "source_archive.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("media/lua/shared/Translate/EN/UI_EN.txt"))
            zos.write("UI_EN = { UI_ZipHit = \"Emergency Exit\" }".toByteArray())
            zos.closeEntry()
        }
        val zipRoot = ModFileBrowserEngine.listZipEntries(zipFile, "")
        assertEquals(1, zipRoot.size)
        assertTrue(zipRoot.first().isDirectory)
        val zipHits = ModFileBrowserEngine.searchInsideZip(zipFile, "Emergency")
        assertEquals(1, zipHits.size)
        assertTrue(ModFileBrowserEngine.readZipEntryPreview(zipFile, "media/lua/shared/Translate/EN/UI_EN.txt").contains("Emergency Exit"))

        // Create folder, copy, move, edit with backup, LCS diff & restore
        ModFileBrowserEngine.createWorkspaceFolder(origDir, "media/lua/shared/Translate", "AR")
        ModFileBrowserEngine.copyWorkspaceItems(origDir, listOf("media/lua/shared/Translate/EN/UI_EN.txt"), "media/lua/shared/Translate/AR")
        val copied = File(origDir, "media/lua/shared/Translate/AR/UI_EN.txt")
        assertTrue(copied.exists())

        val beforeTxt = ModFileBrowserEngine.readWorkspaceText(origDir, "media/lua/shared/Translate/EN/UI_EN.txt")
        val modifiedTxt = beforeTxt.replace("Hello", "Hello Survivor")
        val backupFile = ModFileBrowserEngine.saveWorkspaceTextWithBackup(origDir, "media/lua/shared/Translate/EN/UI_EN.txt", modifiedTxt)
        assertNotNull(backupFile)

        val diff = ModFileBrowserEngine.computeLineDiff(beforeTxt, modifiedTxt)
        assertTrue(diff.any { it.kind == DiffKind.ADDED && it.content.contains("Hello Survivor") })
        assertTrue(diff.any { it.kind == DiffKind.REMOVED && it.content.contains("\"Hello\"") })

        val restored = ModFileBrowserEngine.restoreLatestBackup(origDir, "media/lua/shared/Translate/EN/UI_EN.txt")
        assertTrue(restored)
        assertEquals(beforeTxt, ModFileBrowserEngine.readWorkspaceText(origDir, "media/lua/shared/Translate/EN/UI_EN.txt"))

        val traversal = runCatching { ModFileBrowserEngine.resolveSafeWorkspaceFile(origDir, "../../etc/passwd") }
        assertTrue(traversal.isFailure)
    }

    @Test
    fun `game structure registry detects PZ Build 42, Unity, and Generic mods accurately`() {
        val pzWs = File(tempWorkspaceRoot, "pz42").apply { mkdirs() }
        File(pzWs, "42/media/lua/shared/Translate/EN").mkdirs()
        val pzAnalysis = GameStructureRegistry.detect(
            listOf("mod.info", "42/media/lua/shared/Translate/EN/UI_EN.txt", "42/media/lua/client/Test.lua"),
            pzWs
        )
        assertEquals(GameType.PROJECT_ZOMBOID, pzAnalysis.gameType)
        assertTrue(pzAnalysis.isBuild42)

        val unityWs = File(tempWorkspaceRoot, "unity").apply { mkdirs() }
        val unityAnalysis = GameStructureRegistry.detect(
            listOf("BepInEx/plugins/Mod/Localization/en.json", "manifest.json"),
            unityWs
        )
        assertEquals(GameType.UNITY_LOC_MOD, unityAnalysis.gameType)

        val genericWs = File(tempWorkspaceRoot, "generic").apply { mkdirs() }
        val genericAnalysis = GameStructureRegistry.detect(
            listOf("strings/main.ini", "data/items.xml"),
            genericWs
        )
        assertEquals(GameType.GENERIC_JSON_INI_MOD, genericAnalysis.gameType)
    }

    @Test
    fun `lua code repair engine fixes BOM, language txt, table mismatch, missing getText and preserves functions with rollback`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ModTranslatorRepository(context, db)
            val projDir = File(tempWorkspaceRoot, "repair_proj")
            val wsDir = File(projDir, "original").apply { mkdirs() }

            val luaPath = "media/lua/client/ModPanel.lua"
            val luaFile = File(wsDir, luaPath).apply { parentFile?.mkdirs() }
            val originalLua = """
                require "ISUI/ISPanel"
                function buildModPanel()
                    local lbl = getText("UI_Missing_Header")
                    player:Say("Direct Hardcoded Warning")
                    return lbl
                end
            """.trimIndent()
            // Prepend UTF-8 BOM
            luaFile.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + originalLua.toByteArray(StandardCharsets.UTF_8))

            val enPath = "media/lua/shared/Translate/EN/UI_EN.txt"
            File(wsDir, enPath).apply {
                parentFile?.mkdirs()
                writeText("UI_EN = {\n    UI_Existing = \"Ready\",\n}\n", StandardCharsets.UTF_8)
            }

            val arPath = "media/lua/shared/Translate/AR/UI_AR.txt"
            File(wsDir, arPath).apply {
                parentFile?.mkdirs()
                writeText("UI_EN = {\n    UI_Existing = \"جاهز\",\n}\n", StandardCharsets.UTF_8)
            }

            val project = ModProjectEntity(
                id = "repair_1",
                archiveName = "RepairTest.zip",
                archiveSizeBytes = 500,
                fingerprint = "fp_rep",
                workspaceDirPath = wsDir.absolutePath,
                totalFiles = 3,
                supportedFiles = 3,
                ignoredFiles = 0,
                createdAtMillis = 100,
                updatedAtMillis = 100
            )
            db.modProjectDao().upsertProject(project)
            db.modFileDao().insertFiles(
                listOf(
                    ModFileEntity(projectId = project.id, relativePath = luaPath, kind = "LUA", sizeBytes = luaFile.length(), crc32 = 1, extractedCount = 1, statusLabel = "محلّل"),
                    ModFileEntity(projectId = project.id, relativePath = enPath, kind = "TRANSLATE", sizeBytes = 40, crc32 = 2, extractedCount = 1, statusLabel = "محلّل"),
                    ModFileEntity(projectId = project.id, relativePath = arPath, kind = "TRANSLATE", sizeBytes = 40, crc32 = 3, extractedCount = 1, statusLabel = "محلّل")
                )
            )

            val initialReport = repo.inspectProjectCode(project.id, PzArabicCodeMode.AUTO)
            assertTrue(initialReport.issues.any { it.type == CodeIssueType.UTF8_BOM_PRESENT })
            assertTrue(initialReport.issues.any { it.type == CodeIssueType.MISSING_LANGUAGE_TXT })
            assertTrue(initialReport.issues.any { it.type == CodeIssueType.TRANSLATE_TABLE_MISMATCH })
            assertTrue(initialReport.issues.any { it.type == CodeIssueType.MISSING_GETTEXT_KEY })
            assertTrue(initialReport.issues.any { it.type == CodeIssueType.HARDCODED_UI_STRING })

            val patches = repo.applyAllCodeFixes(project.id, PzArabicCodeMode.AUTO)
            assertTrue(patches.size >= 4)

            // Verify BOM removed, language.txt created, AR table renamed, getText keys added, function preserved
            val patchedLuaBytes = luaFile.readBytes()
            assertFalse(patchedLuaBytes.size >= 3 && patchedLuaBytes[0] == 0xEF.toByte())
            val patchedLua = patchedLuaBytes.toString(StandardCharsets.UTF_8)
            assertTrue(patchedLua.contains("function buildModPanel()"))
            assertTrue(patchedLua.contains("require \"ISUI/ISPanel\""))
            assertTrue(patchedLua.contains("getText(\"UI_Auto_"))
            assertTrue(File(wsDir, "media/lua/shared/Translate/AR/language.txt").exists())
            assertTrue(File(wsDir, arPath).readText().contains("UI_AR = {"))
            assertTrue(File(wsDir, enPath).readText().contains("UI_Missing_Header"))

            // Rollback first patch and verify revert flag
            val firstPatch = db.codePatchDao().getPatches(project.id).first()
            assertTrue(repo.revertCodePatch(project.id, firstPatch.id))
            val reloaded = db.codePatchDao().getPatchById(firstPatch.id)
            assertTrue(reloaded?.reverted == true)
        } finally {
            db.close()
        }
    }

    @Test
    fun `progress calculator computes exact formula and final verifier checks 9 criteria`() {
        val wsDir = File(tempWorkspaceRoot, "verify_ws").apply { mkdirs() }
        File(wsDir, "media/lua/shared/Translate/EN/UI_EN.txt").apply {
            parentFile?.mkdirs()
            writeText("UI_EN = { UI_Title = \"Safe\" }", StandardCharsets.UTF_8)
        }
        File(wsDir, "media/lua/shared/Translate/AR/language.txt").apply {
            parentFile?.mkdirs()
            writeText("text = Arabic,\ncharset = UTF-8,\n", StandardCharsets.UTF_8)
        }
        val project = ModProjectEntity(
            id = "p_metrics",
            archiveName = "M.zip",
            archiveSizeBytes = 100,
            fingerprint = "fp_m",
            workspaceDirPath = wsDir.absolutePath,
            totalFiles = 2,
            supportedFiles = 2,
            ignoredFiles = 0,
            createdAtMillis = 100,
            updatedAtMillis = 100
        )
        val entries = listOf(
            TranslationEntryEntity(1, "p_metrics", "u1", "k1", "UI_EN.txt", "TRANSLATE", "LUA_SHORT", 0, 1, "\"Safe\"", "Safe", "آمن", TranslationStatus.AUTO_TRANSLATED.name),
            TranslationEntryEntity(2, "p_metrics", "u2", "k2", "UI_EN.txt", "TRANSLATE", "LUA_SHORT", 2, 3, "\"Run\"", "Run", "", TranslationStatus.PENDING.name),
            TranslationEntryEntity(3, "p_metrics", "u3", "k3", "UI_EN.txt", "TRANSLATE", "LUA_SHORT", 4, 5, "\"Skip\"", "Skip", "", TranslationStatus.SKIPPED.name),
            TranslationEntryEntity(4, "p_metrics", "u4", "k4", "UI_EN.txt", "TRANSLATE", "LUA_SHORT", 6, 7, "\"Bad\"", "Bad", "", TranslationStatus.FAILED.name)
        )
        val metrics = TranslationProgressCalculator.calculate(project, emptyList(), entries, null)
        // 1 translatedSuccess out of 3 translatable (4 total - 1 skipped) = 33.33%
        assertEquals(3, metrics.translatableStrings)
        assertEquals(1, metrics.translatedSuccessCount)
        assertEquals(1, metrics.failedCount)
        assertEquals(1, metrics.untranslatedCount)
        assertTrue(metrics.completionPercent in 33.0f..34.0f)

        val report = FinalModVerifier.verify(project, emptyList(), entries, emptyList())
        assertEquals(9, report.totalChecks)
        assertTrue(report.requiresInGameTest)
        assertTrue(report.checks.any { it.id == "untranslated" && !it.passed })
    }

    @Test
    fun `background worker completes from memory and preserves pre-approved entries`() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val pid = "bg_worker_${UUID.randomUUID()}"
        val ws = File(tempWorkspaceRoot, "bg_ws").apply { mkdirs() }
        db.modProjectDao().upsertProject(
            ModProjectEntity(
                id = pid,
                archiveName = "BgTest.zip",
                archiveSizeBytes = 100,
                fingerprint = "fp_bg",
                workspaceDirPath = ws.absolutePath,
                totalFiles = 1,
                supportedFiles = 1,
                ignoredFiles = 0,
                createdAtMillis = 100,
                updatedAtMillis = 100
            )
        )
        val approvedSource = "Already Approved Term"
        val pendingSource = "MemoryCachedItem_${UUID.randomUUID()}"
        val memKey = "mem_${UUID.randomUUID()}"
        db.translationMemoryDao().upsert(
            TranslationMemoryEntity(
                memoryHash = ModTranslatorRepository.hashSource(pendingSource),
                sourceText = pendingSource,
                translatedText = "عنصر من الذاكرة"
            )
        )
        db.translationEntryDao().insertEntries(
            listOf(
                TranslationEntryEntity(
                    projectId = pid,
                    entryUid = "uid_app",
                    memoryKey = "m1",
                    filePath = "UI_EN.txt",
                    kind = "TRANSLATE",
                    format = "LUA_SHORT",
                    startOffset = 0,
                    endOffset = 1,
                    rawToken = "\"$approvedSource\"",
                    sourceText = approvedSource,
                    translatedText = "مصطلح معتمد مسبقاً",
                    status = TranslationStatus.APPROVED.name
                ),
                TranslationEntryEntity(
                    projectId = pid,
                    entryUid = "uid_pend",
                    memoryKey = memKey,
                    filePath = "UI_EN.txt",
                    kind = "TRANSLATE",
                    format = "LUA_SHORT",
                    startOffset = 2,
                    endOffset = 3,
                    rawToken = "\"$pendingSource\"",
                    sourceText = pendingSource,
                    translatedText = "",
                    status = TranslationStatus.PENDING.name
                )
            )
        )

        try {
            val worker = TestListenableWorkerBuilder<BackgroundTranslationWorker>(context)
                .setInputData(workDataOf(BackgroundTranslationWorker.KEY_PROJECT_ID to pid))
                .build()
            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)

            val cp = db.translationCheckpointDao().getCheckpoint(pid)
            assertEquals(TranslationCheckpointStatus.COMPLETED, cp?.status)
            assertEquals(1, cp?.memoryHitsCount)

            val updatedEntries = db.translationEntryDao().getEntriesForProject(pid)
            val appEntry = updatedEntries.first { it.entryUid == "uid_app" }
            val pendEntry = updatedEntries.first { it.entryUid == "uid_pend" }
            assertEquals("مصطلح معتمد مسبقاً", appEntry.translatedText)
            assertEquals(TranslationStatus.APPROVED.name, appEntry.status)
            assertEquals("عنصر من الذاكرة", pendEntry.translatedText)
        } finally {
            db.modProjectDao().deleteProject(pid)
            db.translationCheckpointDao().deleteCheckpoint(pid)
        }
    }

    @Test
    fun `compose ui exposes new file browser, code repair, final check, and ui language switcher`() {
        composeRule.waitForIdle()
        // Navigate to Settings and check UI Language chips
        composeRule.onNodeWithTag("topbar_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ui_lang_en_chip").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ui_lang_ar_chip").performScrollTo().assertIsDisplayed()

        // Navigate back Home, load Demo Mod, open Files -> Browser & Code Repair tabs
        composeRule.onNodeWithTag("topbar_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("load_demo_mod_button").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("goto_files_analysis_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("goto_files_analysis_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_files_browser").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("browser_search_input").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_files_code_repair").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inspect_code_button").assertIsDisplayed()

        // Check Final Verification in Quality & Export
        composeRule.onNodeWithTag("nav_bar_quality_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_final_verification_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `cheat menu lua strings externalize to Translate AR getText, mod info never reverses, and pre-shaped forms unshape cleanly`() {
        val ws = File(tempWorkspaceRoot, "cheat_menu_ws").apply { mkdirs() }
        val modInfoPath = "CheatMenu/42/mod.info"
        val luaPath = "CheatMenu/42/media/lua/client/ISUICheatMenu.lua"
        val modInfoContent = "name=Cheat Menu\nid=CheatMenuPZ\ndescription=Cheat Menu (Singleplayer) with FresherWater theme\n"
        val luaContent = """
            require("ISUI/ISCollapsableWindow")
            function ISUICheatMenu:createChildren()
                self:setTitle("Cheat Menu 1.36.1")
                local spawnBtn = ISButton:new(0, 0, 80, 20, "Spawn", self, self.onSpawn)
                spawnBtn:setTooltip("Hotkey: Insert")
                local label = "Melee weapons"
                local map = { ["InternalKey"] = "Ignored" }
                getTexture("media/ui/icon.png")
                local item = "Base.Axe"
            end
        """.trimIndent()

        File(ws, modInfoPath).apply { parentFile?.mkdirs(); writeText(modInfoContent, java.nio.charset.StandardCharsets.UTF_8) }
        File(ws, luaPath).apply { parentFile?.mkdirs(); writeText(luaContent, java.nio.charset.StandardCharsets.UTF_8) }

        val (_, modInfoExtracted) = FileAnalyzer.analyzeFile(modInfoPath, File(ws, modInfoPath), 1L)
        val (_, luaExtracted) = FileAnalyzer.analyzeFile(luaPath, File(ws, luaPath), 2L)

        val luaTexts = luaExtracted.map { it.sourceText }
        assertTrue(luaTexts.contains("Cheat Menu 1.36.1"))
        assertTrue(luaTexts.contains("Spawn"))
        assertTrue(luaTexts.contains("Hotkey: Insert"))
        assertTrue(luaTexts.contains("Melee weapons"))
        assertFalse(luaTexts.contains("media/ui/icon.png"))
        assertFalse(luaTexts.contains("Base.Axe"))
        assertFalse(luaTexts.contains("Ignored"))

        // Verify unshapeToStandardArabic recovers Presentation Forms-B back to clean logical Arabic
        val preShaped = ArabicPzShaper.shapeArabicLetters("قائمة الغش")
        assertTrue(preShaped.any { it in '\uFE70'..'\uFEFF' })
        assertEquals("قائمة الغش", ArabicPzShaper.unshapeToStandardArabic(preShaped))

        val items = mutableListOf<ExportTranslationItem>()
        for (e in modInfoExtracted) {
            items += ExportTranslationItem(
                filePath = e.filePath,
                kind = e.kind,
                format = e.format,
                startOffset = e.startOffset,
                endOffset = e.endOffset,
                rawToken = e.rawToken,
                sourceText = e.sourceText,
                translatedText = if (e.keyName == "name") "قائمة الغش" else "قائمة الغش (لاعب واحد) مع مظهر FresherWater",
                quoteChar = e.quoteChar
            )
        }
        for (e in luaExtracted) {
            val ar = when (e.sourceText) {
                "Cheat Menu 1.36.1" -> preShaped + " 1.36.1" // Deliberately pass pre-shaped text to verify auto-unshaping when shapeArabicForGame=false
                "Spawn" -> "توليد"
                "Hotkey: Insert" -> "مفتاح الاختصار: Insert"
                else -> "أسلحة الاشتباك"
            }
            items += ExportTranslationItem(
                filePath = e.filePath,
                kind = e.kind,
                format = e.format,
                startOffset = e.startOffset,
                endOffset = e.endOffset,
                rawToken = e.rawToken,
                sourceText = e.sourceText,
                translatedText = ar,
                quoteChar = e.quoteChar
            )
        }

        val outZip = File(tempWorkspaceRoot, "cheat_menu_ar.zip")
        val report = ZipExporter.exportProject(
            originalWorkspaceDir = ws,
            originalFiles = listOf(modInfoPath, luaPath),
            items = items,
            outputZipFile = outZip,
            options = ExportOptions(
                allowPartial = true,
                createArabicFolder = true,
                shapeArabicForGame = false,
                externalizeLuaStringsToTranslate = true
            ),
            placeholderChecker = PlaceholderProtector::hasMismatch
        )
        assertTrue(report.zipIntegrityVerified)
        assertEquals(4, report.externalizedLuaKeysCount)

        java.util.zip.ZipFile(outZip).use { zf ->
            val exportedLua = zf.getInputStream(zf.getEntry(luaPath)).bufferedReader(java.nio.charset.StandardCharsets.UTF_8).readText()
            // Must contain pure ASCII getText("UI_PZMod_...") and NO raw Arabic bytes inside .lua!
            assertTrue(exportedLua.contains("getText(\"UI_PZMod_"))
            assertFalse(exportedLua.any { it in '\u0600'..'\u06FF' || it in '\uFE70'..'\uFEFF' })
            assertTrue(LuaParser.validateSyntax(exportedLua).isSuccess)

            val uiArEntry = zf.getEntry("CheatMenu/42/media/lua/shared/Translate/AR/UI_AR.txt")
            assertNotNull(uiArEntry)
            val uiArText = zf.getInputStream(uiArEntry).bufferedReader(java.nio.charset.StandardCharsets.UTF_8).readText()
            assertTrue(uiArText.contains("UI_AR = {"))
            assertTrue(uiArText.contains("قائمة الغش 1.36.1"))
            assertTrue(uiArText.contains("توليد"))
            assertFalse("Presentation Forms-B must be normalized to standard UTF-8 Arabic", uiArText.any { it in '\uFE70'..'\uFEFF' })

            assertNotNull(zf.getEntry("CheatMenu/42/media/lua/shared/Translate/EN/UI_EN.txt"))
            assertNotNull(zf.getEntry("CheatMenu/42/media/lua/shared/Translate/AR/language.txt"))

            // mod.info must remain normal logical RTL Arabic (never reversed!)
            val exportedModInfo = zf.getInputStream(zf.getEntry(modInfoPath)).bufferedReader(java.nio.charset.StandardCharsets.UTF_8).readText()
            assertTrue(exportedModInfo.contains("description=قائمة الغش (لاعب واحد) مع مظهر FresherWater"))
            assertFalse(exportedModInfo.contains("ةمئاق"))
        }

        // Also confirm mod.info is protected even if shapeArabicForGame=true!
        val outZipShaped = File(tempWorkspaceRoot, "cheat_menu_shaped_guard.zip")
        ZipExporter.exportProject(
            originalWorkspaceDir = ws,
            originalFiles = listOf(modInfoPath, luaPath),
            items = items,
            outputZipFile = outZipShaped,
            options = ExportOptions(
                allowPartial = true,
                createArabicFolder = true,
                shapeArabicForGame = true,
                visualRtlForGame = true,
                externalizeLuaStringsToTranslate = true
            ),
            placeholderChecker = PlaceholderProtector::hasMismatch
        )
        java.util.zip.ZipFile(outZipShaped).use { zf ->
            val exportedModInfo = zf.getInputStream(zf.getEntry(modInfoPath)).bufferedReader(java.nio.charset.StandardCharsets.UTF_8).readText()
            assertTrue(exportedModInfo.contains("description=قائمة الغش (لاعب واحد)"))
            assertFalse(exportedModInfo.any { it in '\uFE70'..'\uFEFF' })
        }
    }

    @Test
    fun `translation api client cancels blocked http calls immediately and cleans markers invisible chars and question marks`() = runBlocking {
        // 1. Slow HTTP server that holds connection open for 6 seconds: cancelling job must abort in < 1.2s
        val slowServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        slowServer.executor = Executors.newCachedThreadPool()
        slowServer.createContext("/slow") { exchange ->
            try {
                Thread.sleep(6000)
                val body = """[[["مرحباً","Hello"]]]""".toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } catch (_: Throwable) {
            }
        }
        slowServer.start()
        try {
            val slowUrl = "http://127.0.0.1:${slowServer.address.port}/slow"
            val api = TranslationApiClient(primaryUrl = slowUrl, fallbackUrl = slowUrl)
            var caughtCancellation = false
            val startedMs = System.currentTimeMillis()
            val job = launch(Dispatchers.IO) {
                try {
                    api.translateBatchWithRetry(
                        batch = listOf(TranslationBatchItem(1L, "u1", "a.txt", "Open door")),
                        timeoutSeconds = 15,
                        maxRetries = 2
                    )
                } catch (_: CancellationException) {
                    caughtCancellation = true
                }
            }
            delay(180)
            job.cancel()
            job.join()
            val elapsedMs = System.currentTimeMillis() - startedMs
            assertTrue("Expected fast cancellation (<1500ms), took ${elapsedMs}ms", elapsedMs < 1500)
            assertTrue("Expected CancellationException to propagate cleanly", caughtCancellation)
        } finally {
            slowServer.stop(0)
        }

        // 2. Sanitization test: Arabic-Indic batch separator [[٩١٨٢٠]], ALM \u061C, NBSP \u00A0, and ?? ?? fallback retry
        val mockServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mockServer.createContext("/primary") { exchange ->
            // Primary returns corrupted "?? ??" for item 2 and Arabic-Indic separator + invisible \u061C + \u00A0
            val text = "مرحباً\u061C [ PH_٠ ]\u00A0[[٩١٨٢٠]]?? ??"
            val quoted = org.json.JSONObject.quote(text)
            val body = """[[[$quoted,"src"]]]""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        mockServer.createContext("/fallback") { exchange ->
            val text = "أغلق الباب"
            val quoted = org.json.JSONObject.quote(text)
            val body = """[[[$quoted,"src"]]]""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        mockServer.start()
        try {
            val port = mockServer.address.port
            val api = TranslationApiClient(
                primaryUrl = "http://127.0.0.1:$port/primary",
                fallbackUrl = "http://127.0.0.1:$port/fallback"
            )
            val outcome = api.translateBatchWithRetry(
                batch = listOf(
                    TranslationBatchItem(10L, "u10", "UI_EN.txt", "Hello %1\$s"),
                    TranslationBatchItem(11L, "u11", "UI_EN.txt", "Close door")
                ),
                timeoutSeconds = 5,
                maxRetries = 1
            )
            val item10 = outcome.accepted[10L]
            assertNotNull("Expected item 10 accepted cleanly", item10)
            assertTrue(item10!!.contains("%1\$s"))
            assertFalse("Must strip ALM U+061C", item10.contains('\u061C'))
            assertFalse("Must normalize NBSP U+00A0", item10.contains('\u00A0'))
            assertEquals("أغلق الباب", outcome.accepted[11L])
        } finally {
            mockServer.stop(0)
        }

        // 3. Direct PlaceholderProtector and ArabicPzShaper hygiene checks
        assertEquals("مرحباً %1\$s هنا {0}", PlaceholderProtector.restoreMarkers("مرحباً [ PH_٠ ] هنا 【PH-1】", listOf("%1\$s", "{0}")))
        assertEquals("قائمة الغش", ArabicPzShaper.unshapeToStandardArabic("\u061C\u200Fقائمة\u00A0الغش\u200B"))
    }

    @Test
    fun `lua parser extracts strings inside nested calls, tabs, buttons, and drawText while keeping exclusions intact`() {
        val lua = """
            function CheatMenuWindow:createChildren()
                local win = ISCollapsableWindow:new(getCore():getScreenWidth() / 2, 50, 600, 400, "Cheat Menu 1.36.1")
                local delBtn = ISButton:new(self:getWidth() - 120, 10, 100, 20, "Delete tool", self, self.onDelete)
                self.tabs:addTab("Items", self.itemsPanel)
                self:drawText("Clean up (radius)", 10, self:getHeight() - 30, 1, 1, 1, 1, UIFont.Small)
                local label = ISLabel:new(10, 10, 20, "Ground items", 1, 1, 1, 1, UIFont.Small, true)
                local ignored = getText("UI_Already_Localized")
                local tex = ISButton:new(0, 0, 20, 20, "", self, nil, getTexture("media/ui/del.png"))
                Events.OnKeyPressed.Add(function(key)
                    if key == 1 then
                        player:Say("Activated cheat")
                    end
                end)
                DebugLog.log("Internal diagnostic trace")
            end
        """.trimIndent()

        val extracted = LuaParser.extract("CheatMenu/42/media/lua/client/UI.lua", lua, FileKind.LUA).map { it.sourceText }
        assertTrue("Missing nested window title", extracted.contains("Cheat Menu 1.36.1"))
        assertTrue("Missing button after self:getWidth() call", extracted.contains("Delete tool"))
        assertTrue("Missing tab title", extracted.contains("Items"))
        assertTrue("Missing drawText string", extracted.contains("Clean up (radius)"))
        assertTrue("Missing ISLabel string", extracted.contains("Ground items"))
        assertTrue("Missing nested Say inside Events callback", extracted.contains("Activated cheat"))
        assertFalse("Must exclude getText key", extracted.contains("UI_Already_Localized"))
        assertFalse("Must exclude getTexture path", extracted.contains("media/ui/del.png"))
        assertFalse("Must exclude DebugLog", extracted.contains("Internal diagnostic trace"))
    }
}
