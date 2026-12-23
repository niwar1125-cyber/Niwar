package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.api.EngineConfig
import com.example.core.api.EngineCredentialConfig
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.exchange.CsvAndBackupEngine
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.data.local.AppDatabase
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.TranslatorSettings
import com.example.ui.screens.ReportsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AIModTranslatorTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class MultiEngineTranslationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `all five machine translation providers execute real HTTP calls and parse responses cleanly`() = runBlocking {
        val msTokenCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        // 1. Google Translate GTX
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.removePrefix("q="), "UTF-8")
            val text = if (q.contains("Inventory")) "المخزون" else "افتح الباب %1\$s"
            val json = """[[[${JSONObject.quote(text)},"$q"]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        // 2. Microsoft Edge Auth JWT + Translate v3 (verifies token fetch & 401 refresh)
        server.createContext("/ms-auth") { ex ->
            val count = msTokenCalls.incrementAndGet()
            val token = "fake-jwt-token-$count".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, token.size.toLong())
            ex.responseBody.use { it.write(token) }
        }
        server.createContext("/ms-translate") { ex ->
            val authHeader = ex.requestHeaders.getFirst("Authorization").orEmpty()
            val azureKey = ex.requestHeaders.getFirst("Ocp-Apim-Subscription-Key").orEmpty()
            if (authHeader.endsWith("-1")) {
                // Simulate expired token once to test automatic refresh!
                val err = """{"error":"expired"}""".toByteArray()
                ex.sendResponseHeaders(401, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            assertTrue("Expected Bearer token or Azure key header", authHeader.startsWith("Bearer ") || azureKey.isNotBlank())
            val reqArr = JSONArray(ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
            val respArr = JSONArray()
            for (i in 0 until reqArr.length()) {
                val src = reqArr.getJSONObject(i).getString("Text")
                val tr = if (src.contains("Wooden Plank")) "لوح خشبي" else "النجاة في العالم"
                respArr.put(
                    JSONObject().put(
                        "translations",
                        JSONArray().put(JSONObject().put("text", tr).put("to", "ar"))
                    )
                )
            }
            val bytes = respArr.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        // 3. DeepL v2 (with DeepL-Auth-Key header) & DeepLX (no key)
        server.createContext("/deepl-v2") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            assertEquals("DeepL-Auth-Key deepl-secret-key", auth)
            val body = JSONObject().put(
                "translations",
                JSONArray().put(JSONObject().put("text", "حقيبة إسعافات أولية [PH_0]"))
            ).toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/deeplx") { ex ->
            val body = JSONObject()
                .put("code", 200)
                .put("data", "دواء طبي فوري")
                .toString()
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        // 4. LibreTranslate
        server.createContext("/libre") { ex ->
            val body = JSONObject().put("translatedText", "زجاجة ماء نظيفة").toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        // 5. MyMemory
        server.createContext("/mymemory") { ex ->
            val body = JSONObject()
                .put("responseStatus", 200)
                .put("responseData", JSONObject().put("translatedText", "مفك براغي معدني"))
                .toString()
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.start()
        try {
            val port = server.address.port
            val client = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google",
                    microsoftAuthUrl = "http://127.0.0.1:$port/ms-auth",
                    microsoftTranslateUrl = "http://127.0.0.1:$port/ms-translate",
                    deeplUrl = "http://127.0.0.1:$port/deepl-v2",
                    libreTranslateUrl = "http://127.0.0.1:$port/libre",
                    myMemoryUrl = "http://127.0.0.1:$port/mymemory"
                )
            )

            // Confirm "Inventory" goes through Google HTTP rather than any static dictionary!
            val gOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(1L, "g1", "IGUI_EN.txt", "Inventory")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.GOOGLE_TRANSLATE,
                    enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE)
                )
            )
            assertEquals("المخزون", gOut.accepted[1L])
            assertEquals(TranslationEngine.GOOGLE_TRANSLATE, gOut.winningEngines[1L])

            // Microsoft keyless Edge JWT (triggers 1st auth -> 401 -> 2nd auth -> success!)
            val msOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(2L, "m1", "items.txt", "Wooden Plank")),
                timeoutSeconds = 5,
                maxRetries = 1,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.MICROSOFT_TRANSLATOR,
                    enabledEngines = setOf(TranslationEngine.MICROSOFT_TRANSLATOR)
                )
            )
            assertEquals("لوح خشبي", msOut.accepted[2L])
            assertTrue("Expected JWT refresh on 401", msTokenCalls.get() >= 2)

            // DeepL v2 with key
            val dlOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(3L, "d1", "UI_EN.txt", "First aid kit %1\$s")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.DEEPL,
                    optionalApiKey = "deepl-secret-key",
                    enabledEngines = setOf(TranslationEngine.DEEPL)
                )
            )
            assertEquals("حقيبة إسعافات أولية %1\$s", dlOut.accepted[3L])

            // DeepLX without key
            val dlxOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(4L, "dx1", "UI_EN.txt", "Instant medicine")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.DEEPL,
                    customEndpoint = "http://127.0.0.1:$port/deeplx",
                    enabledEngines = setOf(TranslationEngine.DEEPL)
                )
            )
            assertEquals("دواء طبي فوري", dlxOut.accepted[4L])

            // LibreTranslate
            val libreOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(5L, "l1", "UI_EN.txt", "Clean water bottle")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.LIBRE_TRANSLATE,
                    customEndpoint = "http://127.0.0.1:$port/libre",
                    enabledEngines = setOf(TranslationEngine.LIBRE_TRANSLATE)
                )
            )
            assertEquals("زجاجة ماء نظيفة", libreOut.accepted[5L])

            // MyMemory
            val mmOut = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(6L, "mm1", "UI_EN.txt", "Metal screwdriver")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.MYMEMORY,
                    enabledEngines = setOf(TranslationEngine.MYMEMORY)
                )
            )
            assertEquals("مفك براغي معدني", mmOut.accepted[6L])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `smart comparison selects best quality Arabic candidate and skips disabled engines`() = runBlocking {
        val disabledCalled = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        // Google returns a corrupted/literal string missing placeholder or calque
        server.createContext("/google") { ex ->
            val json = """[[["You are too tired","You are too tired"]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        // LibreTranslate returns corrupted question marks
        server.createContext("/libre") { ex ->
            val json = """{"translatedText":"???? ???? [PH_0]"}""".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        // Microsoft returns clean natural Arabic preserving placeholder!
        server.createContext("/ms-auth") { ex ->
            val tok = "jwt-ok".toByteArray()
            ex.sendResponseHeaders(200, tok.size.toLong())
            ex.responseBody.use { it.write(tok) }
        }
        server.createContext("/ms-translate") { ex ->
            val json = """[{"translations":[{"text":"أنت متعب جداً ولا تستطيع الجري [PH_0]","to":"ar"}]}]"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        // MyMemory is disabled and must NEVER be hit
        server.createContext("/mymemory") { ex ->
            disabledCalled.incrementAndGet()
            val json = """{"responseStatus":200,"responseData":{"translatedText":"لا يجب استدعاؤه"}}"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        server.start()
        try {
            val port = server.address.port
            val client = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google",
                    microsoftAuthUrl = "http://127.0.0.1:$port/ms-auth",
                    microsoftTranslateUrl = "http://127.0.0.1:$port/ms-translate",
                    libreTranslateUrl = "http://127.0.0.1:$port/libre",
                    myMemoryUrl = "http://127.0.0.1:$port/mymemory"
                )
            )
            val cfg = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.SMART_COMPARE,
                enabledEngines = setOf(
                    TranslationEngine.GOOGLE_TRANSLATE,
                    TranslationEngine.MICROSOFT_TRANSLATOR,
                    TranslationEngine.LIBRE_TRANSLATE
                ),
                perEngineCredentials = mapOf(
                    TranslationEngine.LIBRE_TRANSLATE to EngineCredentialConfig(
                        customEndpoint = "http://127.0.0.1:$port/libre"
                    )
                )
            )
            val outcome = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(50L, "cmp1", "Moodles_EN.txt", "You are too tired to run %1\$s")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = cfg
            )

            assertEquals("أنت متعب جداً ولا تستطيع الجري %1\$s", outcome.accepted[50L])
            assertEquals(TranslationEngine.MICROSOFT_TRANSLATOR, outcome.winningEngines[50L])
            assertEquals(0, disabledCalled.get())
            assertTrue(outcome.engineAttemptStats.any { it.engine == TranslationEngine.MICROSOFT_TRANSLATOR && it.acceptedQuality })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `automatic fallback continues without interruption when primary engine fails`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/google-fail") { ex ->
            val err = """{"error":"service_down"}""".toByteArray()
            ex.sendResponseHeaders(500, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }
        server.createContext("/mymemory-ok") { ex ->
            val json = """{"responseStatus":200,"responseData":{"translatedText":"افتح الباب المغلق"}}"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()
        try {
            val port = server.address.port
            val client = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google-fail",
                    googleFallbackUrl = "http://127.0.0.1:$port/google-fail",
                    myMemoryUrl = "http://127.0.0.1:$port/mymemory-ok"
                )
            )
            val cfg = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.MYMEMORY)
            )
            val outcome = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(77L, "fb1", "UI_EN.txt", "Open the locked door")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = cfg
            )

            assertEquals("افتح الباب المغلق", outcome.accepted[77L])
            assertEquals(TranslationEngine.MYMEMORY, outcome.winningEngines[77L])
            assertTrue(outcome.failedIds.isEmpty())
            assertTrue(outcome.engineAttemptStats.any { it.engine == TranslationEngine.GOOGLE_TRANSLATE && !it.succeeded })
            assertTrue(outcome.engineAttemptStats.any { it.engine == TranslationEngine.MYMEMORY && it.succeeded })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `room MIGRATION_3_4 drops glossary_terms, adds translatedByEngine, and report identifies best engine`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbFile = tempFolder.newFile("v3_to_v4_migration.db")
        dbFile.delete()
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
                `modVersion` TEXT NOT NULL DEFAULT '',
                `gameType` TEXT NOT NULL DEFAULT 'PROJECT_ZOMBOID'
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
        sqlDb.execSQL("CREATE TABLE IF NOT EXISTS `glossary_terms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sourceTerm` TEXT NOT NULL, `targetTerm` TEXT NOT NULL, `contextDescription` TEXT NOT NULL, `termType` TEXT NOT NULL, `priority` INTEGER NOT NULL, `keepUntranslated` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL)")
        sqlDb.execSQL("CREATE TABLE IF NOT EXISTS `translation_memory` (`memoryHash` TEXT NOT NULL PRIMARY KEY, `sourceText` TEXT NOT NULL, `translatedText` TEXT NOT NULL, `contextHint` TEXT NOT NULL, `usageCount` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL)")
        sqlDb.execSQL("CREATE TABLE IF NOT EXISTS `change_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` TEXT NOT NULL, `entryUid` TEXT NOT NULL, `filePath` TEXT NOT NULL, `previousText` TEXT NOT NULL, `newText` TEXT NOT NULL, `sourceType` TEXT NOT NULL, `timestampMillis` INTEGER NOT NULL, FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_change_history_projectId` ON `change_history` (`projectId`)")
        sqlDb.execSQL("CREATE TABLE IF NOT EXISTS `translation_checkpoints` (`projectId` TEXT NOT NULL PRIMARY KEY, `status` TEXT NOT NULL, `retryFailedOnly` INTEGER NOT NULL, `targetEntryIdsCsv` TEXT NOT NULL, `totalQueued` INTEGER NOT NULL, `processedCount` INTEGER NOT NULL, `succeededCount` INTEGER NOT NULL, `needsReviewCount` INTEGER NOT NULL, `failedCount` INTEGER NOT NULL, `memoryHitsCount` INTEGER NOT NULL, `lastProcessedEntryId` INTEGER NOT NULL, `stringsPerMinute` REAL NOT NULL, `estimatedRemainingSeconds` INTEGER NOT NULL, `statusMessage` TEXT NOT NULL, `lastError` TEXT, `startedAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL)")
        sqlDb.execSQL("CREATE TABLE IF NOT EXISTS `code_patches` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` TEXT NOT NULL, `filePath` TEXT NOT NULL, `issueType` TEXT NOT NULL, `summaryAr` TEXT NOT NULL, `backupPath` TEXT NOT NULL, `beforeContent` TEXT NOT NULL, `afterContent` TEXT NOT NULL, `diffPreview` TEXT NOT NULL, `reverted` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL, FOREIGN KEY(`projectId`) REFERENCES `mod_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_code_patches_projectId` ON `code_patches` (`projectId`)")
        sqlDb.version = 3
        sqlDb.close()

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()

        runBlocking {
            assertTrue(migratedDb.engineUsageStatDao().getForProject("none").isEmpty())
        }
        val rawVerify = migratedDb.openHelper.readableDatabase
        val tablesCursor = rawVerify.query("SELECT name FROM sqlite_master WHERE type='table'")
        val tableNames = mutableSetOf<String>()
        while (tablesCursor.moveToNext()) tableNames.add(tablesCursor.getString(0))
        tablesCursor.close()
        assertFalse("glossary_terms must be dropped in v4", "glossary_terms" in tableNames)
        assertTrue("engine_usage_stats must exist in v4", "engine_usage_stats" in tableNames)
        migratedDb.close()

        // Comprehensive Multi-Engine Report verification
        val project = ModProjectEntity(
            id = "p_multi",
            archiveName = "MultiEngineMod.zip",
            archiveSizeBytes = 1024L,
            fingerprint = "fp_multi",
            workspaceDirPath = "/tmp/ws",
            totalFiles = 1,
            supportedFiles = 1,
            ignoredFiles = 0,
            createdAtMillis = 100L,
            updatedAtMillis = 200L
        )
        val files = listOf(
            ModFileEntity(1L, project.id, "media/lua/shared/Translate/EN/IGUI_EN.txt", "TRANSLATE", 120L, 1L, 3, "تم التحليل")
        )
        val entries = listOf(
            TranslationEntryEntity(1L, project.id, "e1", "k1", files[0].relativePath, "TRANSLATE", "DOUBLE_QUOTED", 0, 5, "\"Open\"", "Open", "افتح", TranslationStatus.AUTO_TRANSLATED.name, translatedByEngine = TranslationEngine.MICROSOFT_TRANSLATOR.name),
            TranslationEntryEntity(2L, project.id, "e2", "k2", files[0].relativePath, "TRANSLATE", "DOUBLE_QUOTED", 6, 12, "\"Close\"", "Close", "أغلق", TranslationStatus.AUTO_TRANSLATED.name, translatedByEngine = TranslationEngine.MICROSOFT_TRANSLATOR.name),
            TranslationEntryEntity(3L, project.id, "e3", "k3", files[0].relativePath, "TRANSLATE", "DOUBLE_QUOTED", 13, 18, "\"Fail\"", "Fail", "", TranslationStatus.FAILED.name, lastError = "HTTP 500", translatedByEngine = TranslationEngine.GOOGLE_TRANSLATE.name)
        )
        val engineStats = listOf(
            EngineUsageStatEntity(1L, project.id, TranslationEngine.MICROSOFT_TRANSLATOR.name, successCount = 12, failureCount = 0, acceptedCount = 12, wonComparisonCount = 8, totalLatencyMs = 2400L),
            EngineUsageStatEntity(2L, project.id, TranslationEngine.GOOGLE_TRANSLATE.name, successCount = 4, failureCount = 3, acceptedCount = 4, wonComparisonCount = 1, totalLatencyMs = 2100L)
        )
        val qaReport = QualityAssuranceEngine.inspect(
            entries.map { QaInputItem(it.id, it.entryUid, it.filePath, it.sourceText, it.translatedText, TranslationStatus.valueOf(it.status)) }
        )
        val report = CsvAndBackupEngine.buildComprehensiveReport(
            project = project,
            files = files,
            entries = entries,
            qaReport = qaReport,
            lastExportSummary = "تم التحقق",
            newArKeys = 2,
            existingArKeys = 0,
            conflictsCount = 0,
            engineUsageStats = engineStats
        )

        assertEquals(TranslationEngine.MICROSOFT_TRANSLATOR.name, report.bestEngineName)
        assertTrue(report.completionPercent in 66.0..67.5)
        assertEquals(2, report.totalSuccessfulTranslations)
        assertEquals(1, report.totalFailedTranslations)
        assertEquals("Microsoft Translator", report.fileStatuses.first().primaryEngine)
        assertTrue(report.toPlainText().contains("Microsoft Translator"))

        // Verify UI renders Multi-Engine Report Card & Settings toggles cleanly
        composeRule.setContent {
            AIModTranslatorTheme {
                ReportsScreen(
                    currentProject = project,
                    report = report,
                    history = emptyList(),
                    onRefreshReport = {},
                    onExportReportJson = {},
                    onExportReportTxt = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("multi_engine_report_card").assertIsDisplayed()
        composeRule.onNodeWithTag("report_file_box_failed").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("المحرك: Microsoft Translator").assertIsDisplayed()
    }

    @Test
    fun `compose settings screen exposes multi-engine mode chips and engine enable switches`() {
        var latestSaved = TranslatorSettings()
        composeRule.setContent {
            AIModTranslatorTheme {
                SettingsScreen(
                    settings = latestSaved,
                    engineTestResult = null,
                    isTestingEngine = false,
                    onTestEngine = {},
                    onSaveSettings = { latestSaved = it },
                    onResetDefaults = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_chip_SMART_COMPARE").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mode_chip_FALLBACK_PRIORITY").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("engine_toggle_MYMEMORY").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("engine_toggle_DEEPL").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("save_settings_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(MultiEngineMode.FALLBACK_PRIORITY, latestSaved.multiEngineMode())
        assertFalse(latestSaved.isEngineEnabled(TranslationEngine.MYMEMORY))
        assertTrue(latestSaved.isEngineEnabled(TranslationEngine.DEEPL))
    }
}
