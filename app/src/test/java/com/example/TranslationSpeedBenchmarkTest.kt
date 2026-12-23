package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.api.EngineConfig
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.HighSpeedTranslationOrchestrator
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.parsers.FileKind
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslationStatus
import com.example.data.local.AppDatabase
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import com.example.data.local.TranslationMemoryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.security.TranslatorSettings
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AIModTranslatorTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class TranslationSpeedBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private fun startBenchmarkServer(
        simulatedLatencyMs: Long = 22L,
        failGoogleFirstPass: AtomicBoolean = AtomicBoolean(false),
        dispatchedTextsLog: MutableList<String>? = null
    ): Triple<HttpServer, AtomicInteger, AtomicInteger> {
        val googleCalls = AtomicInteger(0)
        val msCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(16)

        server.createContext("/google") { ex ->
            googleCalls.incrementAndGet()
            Thread.sleep(simulatedLatencyMs)
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(
                raw.substringAfter("q=").substringBefore("&"),
                "UTF-8"
            )
            dispatchedTextsLog?.add(q)

            if (failGoogleFirstPass.get() && q.contains("FAIL_GOOGLE_TRIGGER")) {
                val err = """{"error":"temporary upstream failure"}""".toByteArray(StandardCharsets.UTF_8)
                ex.sendResponseHeaders(500, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }

            // Translate multiline batched payload cleanly line by line while preserving tokens like [[_P0_]] and [[91820]]
            val placeholderRegex = Regex("""\[PH_\d+\]|\[\[[^\]]+\]\]|%\d+\$[sd]""")
            val lines = q.split("\n")
            val translatedLines = lines.mapIndexed { idx, line ->
                val trimmed = line.trim()
                if (line.isBlank() || trimmed == "[[91820]]") {
                    line
                } else {
                    val tokens = placeholderRegex.findAll(line).joinToString(" ") { it.value }
                    if (tokens.isNotBlank()) "نص مترجم رقم ${idx + 1} $tokens" else "نص مترجم رقم ${idx + 1}"
                }
            }
            val combined = translatedLines.joinToString("\n")
            val json = JSONArray().apply {
                put(
                    JSONArray().apply {
                        put(
                            JSONArray().apply {
                                put(combined)
                                put(q)
                            }
                        )
                    }
                )
            }.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        server.createContext("/ms-auth") { ex ->
            val token = "bench-jwt-token".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, token.size.toLong())
            ex.responseBody.use { it.write(token) }
        }

        server.createContext("/ms-translate") { ex ->
            msCalls.incrementAndGet()
            Thread.sleep(simulatedLatencyMs)
            val bodyStr = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val reqArr = JSONArray(bodyStr)
            val respArr = JSONArray()
            val placeholderRegex = Regex("""\[PH_\d+\]|\[\[[^\]]+\]\]|%\d+\$[sd]""")
            for (i in 0 until reqArr.length()) {
                val src = reqArr.getJSONObject(i).getString("Text")
                dispatchedTextsLog?.add(src)
                val tokens = placeholderRegex.findAll(src).joinToString(" ") { it.value }
                val tr = if (tokens.isNotBlank()) "ترجمة مايكروسوفت رقم ${i + 1} $tokens" else "ترجمة مايكروسوفت رقم ${i + 1}"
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

        server.start()
        return Triple(server, googleCalls, msCalls)
    }

    private suspend fun seedModProject(
        db: AppDatabase,
        projectId: String,
        entryCount: Int,
        duplicateEveryN: Int = 10
    ): Pair<ModProjectEntity, List<TranslationEntryEntity>> {
        val workspaceDir = File(tempFolder.newFolder("ws_$projectId"), "workspace").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val project = ModProjectEntity(
            id = projectId,
            archiveName = "${projectId}.zip",
            archiveSizeBytes = 1024L * 256L,
            fingerprint = "fp_$projectId",
            workspaceDirPath = workspaceDir.absolutePath,
            totalFiles = 10,
            supportedFiles = 10,
            ignoredFiles = 0,
            createdAtMillis = now,
            updatedAtMillis = now,
            modDisplayName = "Benchmark Overhaul Mod",
            modId = projectId,
            modVersion = "2.1.0",
            gameType = "PROJECT_ZOMBOID"
        )
        db.modProjectDao().upsertProject(project)

        val filePaths = listOf(
            "media/lua/shared/Translate/EN/UI_EN.txt",
            "media/lua/shared/Translate/EN/IG_UI_EN.txt",
            "media/lua/shared/Translate/EN/Tooltip_EN.txt",
            "media/lua/shared/Translate/EN/ItemName_EN.txt",
            "media/lua/shared/Translate/EN/Sandbox_EN.txt",
            "assets/lang/en_us.json",
            "config/quests.xml",
            "media/lua/client/UI/HUDPanel.lua",
            "media/lua/server/CraftingLogic.lua",
            "docs/readme_lore.txt"
        )

        db.modFileDao().insertFiles(
            filePaths.mapIndexed { idx, path ->
                ModFileEntity(
                    projectId = projectId,
                    relativePath = path,
                    kind = FileKind.TRANSLATE.name,
                    sizeBytes = 2048L,
                    crc32 = 1000L + idx,
                    extractedCount = entryCount / filePaths.size,
                    statusLabel = "READY"
                )
            }
        )

        val entries = (0 until entryCount).map { i ->
            val path = filePaths[i % filePaths.size]
            val uniqueIndex = if (duplicateEveryN > 0 && i % duplicateEveryN == duplicateEveryN - 1) {
                0
            } else {
                i
            }
            val text = if (i % 5 == 0) {
                "Equip armor slot %1\$s and gain +%2\$d stamina item $uniqueIndex"
            } else {
                "Survive night wave number $uniqueIndex in sector Alpha"
            }
            TranslationEntryEntity(
                projectId = projectId,
                entryUid = "${projectId}_uid_$i",
                memoryKey = "mem_$i",
                filePath = path,
                kind = FileKind.TRANSLATE.name,
                format = StringFormat.PLAIN.name,
                startOffset = 0,
                endOffset = text.length,
                rawToken = "\"$text\"",
                sourceText = text,
                translatedText = "",
                status = TranslationStatus.PENDING.name,
                keyName = "UI_Bench_Key_$i"
            )
        }
        db.translationEntryDao().insertEntries(entries)
        return project to db.translationEntryDao().getEntriesForProject(projectId)
    }

    @Test
    fun `benchmark BEFORE legacy sequential vs AFTER high-speed parallel engine across 200 mod strings`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val (server, googleCalls, msCalls) = startBenchmarkServer(simulatedLatencyMs = 22L)
        try {
            val basePort = server.address.port
            val overrides = EngineEndpointOverrides(
                googlePrimaryUrl = "http://127.0.0.1:$basePort/google",
                googleFallbackUrl = "http://127.0.0.1:$basePort/google",
                microsoftAuthUrl = "http://127.0.0.1:$basePort/ms-auth",
                microsoftTranslateUrl = "http://127.0.0.1:$basePort/ms-translate"
            )
            val beforeApiClient = TranslationApiClient(endpointOverrides = overrides)
            val beforeRepo = ModTranslatorRepository(context = context, db = db, apiClient = beforeApiClient)

            val totalEntries = 200
            val (_, beforeEntries) = seedModProject(db, "proj_before", totalEntries, duplicateEveryN = 0)
            val (_, afterEntries) = seedModProject(db, "proj_after", totalEntries, duplicateEveryN = 0)

            // =========================================================================
            // 1. BEFORE: Legacy Sequential Flow
            //    (batchSize=10, SMART_COMPARE multi-engine, 180ms inter-batch delay,
            //     1 worker at a time, sequential per-row updateManualTranslation DB writes)
            // =========================================================================
            val legacyConfig = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.SMART_COMPARE,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.MICROSOFT_TRANSLATOR)
            )
            val beforeStartMs = System.currentTimeMillis()
            val legacyBatches = beforeEntries.chunked(10)
            for ((idx, batch) in legacyBatches.withIndex()) {
                val batchItems = batch.map {
                    TranslationBatchItem(it.id, it.entryUid, it.filePath, it.sourceText)
                }
                val outcome = beforeApiClient.translateBatchWithRetry(
                    batch = batchItems,
                    timeoutSeconds = 20,
                    maxRetries = 1,
                    engineConfig = legacyConfig
                )
                for (entry in batch) {
                    val tr = outcome.accepted[entry.id] ?: outcome.needsReview[entry.id]?.first
                    if (!tr.isNullOrBlank()) {
                        beforeRepo.updateManualTranslation(entry.id, tr, TranslationStatus.AUTO_TRANSLATED, "LEGACY")
                    }
                }
                if (idx < legacyBatches.lastIndex) delay(180L)
            }
            val beforeElapsedMs = maxOf(1L, System.currentTimeMillis() - beforeStartMs)
            val beforeHttpRequests = googleCalls.get() + msCalls.get()
            val beforeStringsPerSec = totalEntries / (beforeElapsedMs / 1000.0)
            val beforeStringsPerMin = beforeStringsPerSec * 60.0

            // Reset counters & create fresh AFTER client cleanly before AFTER benchmark
            googleCalls.set(0)
            msCalls.set(0)
            val afterApiClient = TranslationApiClient(endpointOverrides = overrides)
            val afterRepo = ModTranslatorRepository(context = context, db = db, apiClient = afterApiClient)

            // =========================================================================
            // 2. AFTER: HighSpeedTranslationOrchestrator + FAST_PARALLEL
            //    (parallel multi-worker HTTP pool, native MS batching + large Google batches,
            //     zero idle sleeps, batched Room transaction writes)
            // =========================================================================
            val fastSettings = TranslatorSettings(
                engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                multiEngineModeName = MultiEngineMode.FAST_PARALLEL.name,
                enabledEngines = setOf(
                    TranslationEngine.GOOGLE_TRANSLATE.name,
                    TranslationEngine.MICROSOFT_TRANSLATOR.name
                ),
                batchSize = 35,
                delayBetweenBatchesMs = 0,
                maxRetries = 1,
                timeoutSeconds = 20
            )
            val afterStartMs = System.currentTimeMillis()
            val summary = afterRepo.translateEntriesHighSpeed(
                projectId = "proj_after",
                candidates = afterEntries,
                settings = fastSettings
            )
            val afterElapsedMs = maxOf(1L, System.currentTimeMillis() - afterStartMs)
            val afterHttpRequests = googleCalls.get() + msCalls.get()
            val speedupMultiplier = beforeElapsedMs.toDouble() / afterElapsedMs.toDouble()

            println("================================================================")
            println("BENCHMARK BEFORE (Legacy Sequential) | entries=$totalEntries")
            println("  elapsedMs=${beforeElapsedMs}ms | rate=${"%.1f".format(beforeStringsPerSec)} str/s (${"%.0f".format(beforeStringsPerMin)} str/min) | httpCalls=$beforeHttpRequests")
            println("BENCHMARK AFTER  (FAST_PARALLEL)     | entries=$totalEntries")
            println("  elapsedMs=${afterElapsedMs}ms | rate=${"%.1f".format(summary.stringsPerSecond)} str/s (${"%.0f".format(summary.stringsPerMinute)} str/min) | httpCalls=$afterHttpRequests | workers=${summary.workerCountUsed}")
            println("SPEEDUP MULTIPLIER: ${"%.2f".format(speedupMultiplier)}x faster")
            println("================================================================")

            assertEquals(totalEntries, summary.processedCount)
            assertEquals(0, summary.failedCount)
            assertTrue(
                "Expected high-speed engine to be at least 3.5x faster (was ${"%.2f".format(speedupMultiplier)}x: before=${beforeElapsedMs}ms, after=${afterElapsedMs}ms)",
                speedupMultiplier >= 3.5
            )
            assertTrue("Expected fewer HTTP calls after native/large batching", afterHttpRequests <= beforeHttpRequests)

            // Verify placeholder integrity survived high-speed parallel batching
            val persistedAfter = db.translationEntryDao().getEntriesForProject("proj_after")
            assertEquals(totalEntries, persistedAfter.size)
            assertTrue(
                persistedAfter.filter { it.sourceText.contains("%1\$s") }
                    .all { it.translatedText.contains("%1\$s") && it.translatedText.contains("%2\$d") }
            )
        } finally {
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `high-speed engine skips cached entries O(1), prioritizes UI files, and auto-recovers failed items via alternate engine`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val failGoogleTrigger = AtomicBoolean(true)
        val dispatchedTexts = CopyOnWriteArrayList<String>()
        val (server, _, _) = startBenchmarkServer(
            simulatedLatencyMs = 8L,
            failGoogleFirstPass = failGoogleTrigger,
            dispatchedTextsLog = dispatchedTexts
        )

        try {
            val basePort = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$basePort/google",
                    googleFallbackUrl = "http://127.0.0.1:$basePort/google",
                    microsoftAuthUrl = "http://127.0.0.1:$basePort/ms-auth",
                    microsoftTranslateUrl = "http://127.0.0.1:$basePort/ms-translate"
                )
            )
            val repo = ModTranslatorRepository(context = context, db = db, apiClient = apiClient)

            // 1. Seed priority ordering + cache + failure recovery scenario
            val workspaceDir = File(tempFolder.newFolder("ws_smart"), "workspace").apply { mkdirs() }
            val now = System.currentTimeMillis()
            val projectId = "proj_smart"
            db.modProjectDao().upsertProject(
                ModProjectEntity(
                    id = projectId,
                    archiveName = "smart.zip",
                    archiveSizeBytes = 1000L,
                    fingerprint = "fp_smart",
                    workspaceDirPath = workspaceDir.absolutePath,
                    totalFiles = 4,
                    supportedFiles = 4,
                    ignoredFiles = 0,
                    createdAtMillis = now,
                    updatedAtMillis = now
                )
            )

            // Pre-populate TranslationMemory & FeedbackMemory for 2 cached strings
            val cachedSrc1 = "Cached main menu button"
            val cachedSrc2 = "Cached exit confirmation"
            db.translationMemoryDao().upsertAll(
                listOf(
                    TranslationMemoryEntity(
                        memoryHash = ModTranslatorRepository.hashSource(cachedSrc1),
                        sourceText = cachedSrc1,
                        translatedText = "زر القائمة الرئيسية المحفوظ"
                    )
                )
            )
            db.translationFeedbackDao().upsert(
                TranslationFeedbackEntity(
                    sourceNormalized = cachedSrc2.trim().lowercase(),
                    sourceText = cachedSrc2,
                    rejectedTranslation = "خروج قديم",
                    correctedArabic = "تأكيد الخروج المصحح"
                )
            )

            val uiEntry = TranslationEntryEntity(
                projectId = projectId,
                entryUid = "u_ui_new",
                memoryKey = "m3",
                filePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                kind = FileKind.TRANSLATE.name,
                format = StringFormat.PLAIN.name,
                startOffset = 0, endOffset = 10, rawToken = "\"PRIORITY_UI_LABEL\"",
                sourceText = "PRIORITY_UI_LABEL", status = TranslationStatus.PENDING.name
            )
            val loreEntry = TranslationEntryEntity(
                projectId = projectId,
                entryUid = "u_lore_low",
                memoryKey = "m4",
                filePath = "docs/readme_lore.txt",
                kind = FileKind.TRANSLATE.name,
                format = StringFormat.PLAIN.name,
                startOffset = 0, endOffset = 10, rawToken = "\"LOW_PRIORITY_LORE_NOTE\"",
                sourceText = "LOW_PRIORITY_LORE_NOTE", status = TranslationStatus.PENDING.name
            )

            val entries = listOf(
                TranslationEntryEntity(
                    projectId = projectId,
                    entryUid = "u_cached_1",
                    memoryKey = "m1",
                    filePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                    kind = FileKind.TRANSLATE.name,
                    format = StringFormat.PLAIN.name,
                    startOffset = 0, endOffset = 10, rawToken = "\"$cachedSrc1\"",
                    sourceText = cachedSrc1, status = TranslationStatus.PENDING.name
                ),
                TranslationEntryEntity(
                    projectId = projectId,
                    entryUid = "u_cached_2",
                    memoryKey = "m2",
                    filePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                    kind = FileKind.TRANSLATE.name,
                    format = StringFormat.PLAIN.name,
                    startOffset = 0, endOffset = 10, rawToken = "\"$cachedSrc2\"",
                    sourceText = cachedSrc2, status = TranslationStatus.PENDING.name
                ),
                uiEntry,
                loreEntry,
                TranslationEntryEntity(
                    projectId = projectId,
                    entryUid = "u_fail_google",
                    memoryKey = "m5",
                    filePath = "media/lua/shared/Translate/EN/IG_UI_EN.txt",
                    kind = FileKind.TRANSLATE.name,
                    format = StringFormat.PLAIN.name,
                    startOffset = 0, endOffset = 10, rawToken = "\"FAIL_GOOGLE_TRIGGER %1\$s\"",
                    sourceText = "FAIL_GOOGLE_TRIGGER %1\$s", status = TranslationStatus.PENDING.name
                )
            )
            db.translationEntryDao().insertEntries(entries)

            // Assert priority scorer explicitly ranks UI_EN before docs/readme_lore.txt
            assertTrue(
                HighSpeedTranslationOrchestrator.filePriorityScore(uiEntry) >
                    HighSpeedTranslationOrchestrator.filePriorityScore(loreEntry)
            )

            // Batch size = 1 forces single-item dispatch so UI_EN goes out cleanly & FAIL_GOOGLE_TRIGGER fails on Google alone
            val settings = TranslatorSettings(
                engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                multiEngineModeName = MultiEngineMode.FAST_PARALLEL.name,
                enabledEngines = setOf(
                    TranslationEngine.GOOGLE_TRANSLATE.name,
                    TranslationEngine.MICROSOFT_TRANSLATOR.name
                ),
                batchSize = 1,
                delayBetweenBatchesMs = 0,
                maxRetries = 0
            )
            val savedEntries = db.translationEntryDao().getEntriesForProject(projectId)
            val summary = repo.translateEntriesHighSpeed(
                projectId = projectId,
                candidates = savedEntries,
                settings = settings
            )

            // Cached entries MUST NOT trigger HTTP requests
            assertEquals(2, summary.memoryHitsCount)
            assertTrue(dispatchedTexts.none { it.contains(cachedSrc1) || it.contains(cachedSrc2) })

            // Verify all 5 completed with 0 failures (FAIL_GOOGLE_TRIGGER recovered cleanly via Microsoft!)
            assertEquals(5, summary.processedCount)
            assertEquals(0, summary.failedCount)

            val updated = db.translationEntryDao().getEntriesForProject(projectId).associateBy { it.entryUid }
            assertEquals("زر القائمة الرئيسية المحفوظ", updated["u_cached_1"]?.translatedText)
            assertEquals("تأكيد الخروج المصحح", updated["u_cached_2"]?.translatedText)
            assertTrue(updated["u_fail_google"]?.translatedText?.contains("%1\$s") == true)
        } finally {
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `settings screen shows FAST_PARALLEL chip by default and saves 1-60 batch size with zero delay`() {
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
        composeRule.onNodeWithTag("mode_chip_FAST_PARALLEL").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings_batch_size_input").performScrollTo().performTextReplacement("48")
        composeRule.onNodeWithTag("settings_delay_input").performScrollTo().performTextReplacement("0")
        composeRule.onNodeWithTag("save_settings_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(MultiEngineMode.FAST_PARALLEL, latestSaved.multiEngineMode())
        assertEquals(48, latestSaved.batchSize)
        assertEquals(0, latestSaved.delayBetweenBatchesMs)
    }
}
