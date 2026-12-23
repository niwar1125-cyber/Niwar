package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.AiCodeAssistantResponse
import com.example.core.ai.FirebaseAiService
import com.example.core.ai.GeminiExecutionBackend
import com.example.core.api.EngineConfig
import com.example.core.api.EngineCredentialConfig
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.LibreTranslateProvider
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.parsers.FileKind
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.AndroidDeviceHealthSnapshot
import com.example.core.pz.AutonomousDashboardSnapshot
import com.example.data.local.AppDatabase
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.security.TranslatorSettings
import com.example.ui.TranslatorViewModel
import com.example.ui.screens.EmptyProjectState
import com.example.ui.screens.PzAiControlCenterScreen
import com.example.ui.screens.ReportsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AIModTranslatorTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class RuntimeReliabilityRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `HighSpeedTranslationOrchestrator translates all case and whitespace variants without dropping any row`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.substringAfter("q=").substringBefore("&"), "UTF-8")
            val translatedLines = q.split("\n").map { line ->
                if (line.isBlank() || line.trim() == "[[91820]]") line else "تشغيل"
            }.joinToString("\n")
            val json = JSONArray().apply {
                put(JSONArray().apply {
                    put(JSONArray().apply {
                        put(translatedLines)
                        put(q)
                    })
                })
            }.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()

        try {
            val port = server.address.port
            val overrides = EngineEndpointOverrides(
                googlePrimaryUrl = "http://127.0.0.1:$port/google",
                googleFallbackUrl = "http://127.0.0.1:$port/google"
            )
            val apiClient = TranslationApiClient(endpointOverrides = overrides)
            val repo = ModTranslatorRepository(context = context, db = db, apiClient = apiClient)

            val projectId = "proj_case_variants"
            val wsDir = tempFolder.newFolder("ws_variants")
            val now = System.currentTimeMillis()
            db.modProjectDao().upsertProject(
                ModProjectEntity(
                    id = projectId,
                    archiveName = "variants.zip",
                    archiveSizeBytes = 256L,
                    fingerprint = "fp-variants",
                    workspaceDirPath = wsDir.absolutePath,
                    totalFiles = 1,
                    supportedFiles = 1,
                    ignoredFiles = 0,
                    createdAtMillis = now,
                    updatedAtMillis = now
                )
            )
            db.modFileDao().insertFiles(
                listOf(
                    ModFileEntity(
                        projectId = projectId,
                        relativePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                        kind = FileKind.TRANSLATE.name,
                        sizeBytes = 64L,
                        crc32 = 1L,
                        extractedCount = 3,
                        statusLabel = "PARSED"
                    )
                )
            )
            val variants = listOf("Play", "play", " Play ")
            db.translationEntryDao().insertEntries(
                variants.mapIndexed { idx, txt ->
                    TranslationEntryEntity(
                        projectId = projectId,
                        entryUid = "uid_$idx",
                        memoryKey = "mem_$idx",
                        filePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                        kind = FileKind.TRANSLATE.name,
                        format = StringFormat.PLAIN.name,
                        startOffset = idx * 10,
                        endOffset = idx * 10 + txt.length,
                        rawToken = "\"$txt\"",
                        sourceText = txt,
                        translatedText = "",
                        status = TranslationStatus.PENDING.name,
                        keyName = "UI_Play_$idx"
                    )
                }
            )

            val candidates = db.translationEntryDao().getEntriesForProject(projectId)
            val settings = TranslatorSettings(
                engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                multiEngineModeName = MultiEngineMode.FAST_PARALLEL.name,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE.name),
                batchSize = 10,
                delayBetweenBatchesMs = 0,
                maxRetries = 1,
                timeoutSeconds = 10
            )

            val summary = repo.translateEntriesHighSpeed(
                projectId = projectId,
                candidates = candidates,
                settings = settings
            )

            assertEquals(3, summary.processedCount)
            assertEquals(0, summary.failedCount)
            val persisted = db.translationEntryDao().getEntriesForProject(projectId)
            assertEquals(3, persisted.size)
            assertTrue(
                "All 3 case/whitespace variants must be persisted with translated Arabic text",
                persisted.all { it.translatedText.contains("تشغيل") && it.status == TranslationStatus.AUTO_TRANSLATED.name }
            )
        } finally {
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `LibreTranslate requires credentials or custom endpoint and HTML errors fall back cleanly without JSONException`() = runBlocking {
        val defaultConfig = EngineConfig(engine = TranslationEngine.LIBRE_TRANSLATE)
        assertFalse(
            "Default enabled engine set must not include keyless public LibreTranslate",
            TranslationEngine.defaultEnabledSet().contains(TranslationEngine.LIBRE_TRANSLATE.name)
        )
        assertFalse(LibreTranslateProvider().isRunnable(defaultConfig))

        val withEndpoint = defaultConfig.copy(customEndpoint = "http://127.0.0.1:5000/translate")
        assertTrue(LibreTranslateProvider().isRunnable(withEndpoint))

        val withApiKey = defaultConfig.copy(
            perEngineCredentials = mapOf(
                TranslationEngine.LIBRE_TRANSLATE to EngineCredentialConfig(apiKey = "libre-secret-key")
            )
        )
        assertTrue(LibreTranslateProvider().isRunnable(withApiKey))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/html-bad") { ex ->
            val html = "<html><body><h1>502 Bad Gateway</h1></body></html>".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.createContext("/google-ok") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.substringAfter("q=").substringBefore("&"), "UTF-8")
            val json = JSONArray().apply {
                put(JSONArray().apply {
                    put(JSONArray().apply {
                        put("حقيبة إسعافات")
                        put(q)
                    })
                })
            }.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()

        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google-ok",
                    googleFallbackUrl = "http://127.0.0.1:$port/google-ok",
                    libreTranslateUrl = "http://127.0.0.1:$port/html-bad"
                )
            )
            val outcome = apiClient.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(1L, "u1", "UI_EN.txt", "First Aid Kit")),
                timeoutSeconds = 10,
                maxRetries = 1,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.LIBRE_TRANSLATE,
                    multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
                    enabledEngines = setOf(
                        TranslationEngine.LIBRE_TRANSLATE,
                        TranslationEngine.GOOGLE_TRANSLATE
                    ),
                    perEngineCredentials = mapOf(
                        TranslationEngine.LIBRE_TRANSLATE to EngineCredentialConfig(
                            customEndpoint = "http://127.0.0.1:$port/html-bad",
                            apiKey = "test-key"
                        )
                    )
                )
            )

            assertEquals("حقيبة إسعافات", outcome.accepted[1L])
            assertTrue(outcome.failedIds.isEmpty())
            val libreErr = outcome.engineAttemptStats
                .firstOrNull { it.engine == TranslationEngine.LIBRE_TRANSLATE }
                ?.errorMessage
                .orEmpty()
            assertFalse(
                "HTML response should be reported cleanly without uncaught JSONException text",
                libreErr.contains("JSONException")
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `FirebaseAiService analyzeAndSuggestCodeEdit uses testBackendRef and formats App Check 403 clearly`() = runBlocking {
        val sampleResponse = AiCodeAssistantResponse(
            explanationAr = "الملف يضيف قائمة تفاعل جديدة",
            fileRoleAr = "Client UI Hook",
            impactedComponents = listOf("ISWorldObjectContextMenu"),
            suggestedReplacementCode = "local ok = true",
            safetyRisksAr = emptyList(),
            modelUsed = FirebaseAiService.MODEL_BALANCED_HYDROGEN
        )
        val failWith403 = AtomicInteger(0)
        val backend = object : GeminiExecutionBackend {
            override suspend fun translateBatch(
                modelId: String,
                payloads: List<String>,
                srcLang: String,
                dstLang: String,
                styleLabel: String,
                isComplex: Boolean
            ): Pair<List<String>, String> = payloads to modelId

            override suspend fun reviewAndRepair(
                modelId: String,
                items: List<Pair<String, String>>,
                glossaryHints: List<Pair<String, String>>
            ): Pair<List<Triple<Boolean, String, String>>, String> =
                items.map { Triple(true, it.second, "ok") } to modelId

            override suspend fun probeConnection(modelId: String): Pair<String, String> = "ok" to modelId

            override suspend fun analyzeCodeWithAssistant(
                modelId: String,
                filePath: String,
                fileContent: String,
                userRequest: String,
                developerConstraints: List<String>
            ): AiCodeAssistantResponse {
                if (failWith403.get() == 1) {
                    throw IllegalStateException("HTTP 403 App Check token rejected")
                }
                return sampleResponse
            }
        }

        FirebaseAiService.testBackendRef.set(backend)
        try {
            val okRes = FirebaseAiService.analyzeAndSuggestCodeEdit(
                filePath = "media/lua/client/TestMod.lua",
                fileContent = "local x = 1",
                userRequest = "افحص الكود",
                developerConstraints = listOf("Keep IDs intact")
            )
            assertTrue(okRes.isSuccess)
            assertEquals("local ok = true", okRes.getOrNull()?.suggestedReplacementCode)

            failWith403.set(1)
            val errRes = FirebaseAiService.analyzeAndSuggestCodeEdit(
                filePath = "media/lua/client/TestMod.lua",
                fileContent = "local x = 1",
                userRequest = "افحص الكود",
                developerConstraints = emptyList()
            )
            assertTrue(errRes.isFailure)
            val msg = errRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected Arabic App Check 403 guidance, got: $msg", msg.contains("App Check") && msg.contains("403"))
        } finally {
            FirebaseAiService.testBackendRef.set(null)
        }
    }

    @Test
    fun `TranslatorViewModel auto-selects latest persisted project on launch`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getInstance(app)
        val now = System.currentTimeMillis()
        val olderId = "proj_auto_older_$now"
        val newerId = "proj_auto_newer_$now"
        val ws1 = tempFolder.newFolder("ws_auto_1")
        val ws2 = tempFolder.newFolder("ws_auto_2")

        db.modProjectDao().upsertProject(
            ModProjectEntity(
                id = olderId,
                archiveName = "old.zip",
                archiveSizeBytes = 100L,
                fingerprint = "fp-old-$now",
                workspaceDirPath = ws1.absolutePath,
                totalFiles = 1,
                supportedFiles = 1,
                ignoredFiles = 0,
                createdAtMillis = now - 5000L,
                updatedAtMillis = now - 5000L,
                modDisplayName = "Older Mod"
            )
        )
        db.modProjectDao().upsertProject(
            ModProjectEntity(
                id = newerId,
                archiveName = "new.zip",
                archiveSizeBytes = 200L,
                fingerprint = "fp-new-$now",
                workspaceDirPath = ws2.absolutePath,
                totalFiles = 1,
                supportedFiles = 1,
                ignoredFiles = 0,
                createdAtMillis = now + 5000L,
                updatedAtMillis = now + 5000L,
                modDisplayName = "Newest Mod"
            )
        )

        try {
            val vm = TranslatorViewModel(app)
            var pickedId: String? = null
            repeat(40) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                pickedId = vm.selectedProjectId.value
                if (pickedId == newerId) return@repeat
                Thread.sleep(25L)
            }
            assertNotNull(pickedId)
            assertEquals(newerId, pickedId)
        } finally {
            db.modProjectDao().deleteProject(olderId)
            db.modProjectDao().deleteProject(newerId)
        }
    }

    @Test
    fun `EmptyProjectState triggers demo load CTA`() {
        var demoClicked = false
        composeRule.setContent {
            AIModTranslatorTheme {
                EmptyProjectState(
                    message = "لا يوجد مشروع",
                    onLoadDemoMod = { demoClicked = true },
                    onOpenImport = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("empty_state_load_demo_button").assertIsDisplayed().performClick()
        assertTrue(demoClicked)
    }

    @Test
    fun `ReportsScreen shows visible loading card while report builds`() {
        val project = ModProjectEntity(
            id = "proj_ui_reports",
            archiveName = "ui.zip",
            archiveSizeBytes = 100L,
            fingerprint = "fp-ui-reports",
            workspaceDirPath = tempFolder.newFolder("ws_ui_reports").absolutePath,
            totalFiles = 1,
            supportedFiles = 1,
            ignoredFiles = 0,
            createdAtMillis = 1L,
            updatedAtMillis = 1L,
            modDisplayName = "UI Test Mod"
        )
        composeRule.setContent {
            AIModTranslatorTheme {
                ReportsScreen(
                    currentProject = project,
                    report = null,
                    history = emptyList(),
                    onRefreshReport = {},
                    onExportReportJson = {},
                    onExportReportTxt = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reports_loading_card").assertIsDisplayed()
    }

    @Test
    fun `SettingsScreen shows unsaved banner and saves changes`() {
        var quickSaved = false
        composeRule.setContent {
            AIModTranslatorTheme {
                SettingsScreen(
                    settings = TranslatorSettings(),
                    engineTestResult = null,
                    isTestingEngine = false,
                    onTestEngine = {},
                    onSaveSettings = { quickSaved = true },
                    onResetDefaults = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_chip_SMART_COMPARE").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_unsaved_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_quick_save_button").performClick()
        assertTrue(quickSaved)
    }

    @Test
    fun `PzAiControlCenterScreen displays busy banner when AI job is active`() {
        val project = ModProjectEntity(
            id = "proj_ui_hub",
            archiveName = "ui.zip",
            archiveSizeBytes = 100L,
            fingerprint = "fp-ui-hub",
            workspaceDirPath = tempFolder.newFolder("ws_ui_hub").absolutePath,
            totalFiles = 1,
            supportedFiles = 1,
            ignoredFiles = 0,
            createdAtMillis = 1L,
            updatedAtMillis = 1L,
            modDisplayName = "UI Test Mod"
        )
        val health = AndroidDeviceHealthSnapshot(
            usedHeapMb = 64.0,
            maxHeapMb = 512.0,
            availSystemRamMb = 2048L,
            isLowMemory = false,
            batteryLevelPct = 90,
            isCharging = true,
            lowBatteryConservationActive = false,
            recommendedMaxWorkers = 4,
            recommendedBatchCap = 20,
            summaryAr = "الحالة ممتازة"
        )
        composeRule.setContent {
            AIModTranslatorTheme {
                PzAiControlCenterScreen(
                    currentProject = project,
                    dashboard = AutonomousDashboardSnapshot(),
                    deviceHealth = health,
                    ragResult = null,
                    knowledgeEntries = emptyList(),
                    apiDiffs = emptyList(),
                    lastRagAiAnalysis = null,
                    learnedProfile = null,
                    pzIntelReport = null,
                    onStartAutonomousPipeline = {},
                    onPauseAutonomousPipeline = {},
                    onRefreshDeviceHealth = {},
                    onRunPzIntelScan = {},
                    onQueryRag = { _, _, _ -> },
                    onAnalyzeWithGeminiRag = { _, _, _ -> },
                    onApplyLearnedSafely = {},
                    onRevertChangeLogBackup = {},
                    busyLabel = "جارٍ فحص التوافق بالذكاء الاصطناعي..."
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pz_hub_busy_banner").assertIsDisplayed()
    }
}
