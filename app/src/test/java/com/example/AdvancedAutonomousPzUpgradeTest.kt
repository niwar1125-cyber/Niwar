package com.example

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.FirebaseAiService
import com.example.core.ai.GeminiExecutionBackend
import com.example.core.ai.PzRagAiAnalysisResult
import com.example.core.api.AdaptiveTranslationController
import com.example.core.api.EngineConfig
import com.example.core.api.EngineCredentialConfig
import com.example.core.api.GeminiModelOption
import com.example.core.api.HighSpeedTranslationOrchestrator
import com.example.core.api.MultiEngineMode
import com.example.core.api.PreloadedTranslationCache
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.qa.PlaceholderProtector
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.AgentExecutionState
import com.example.core.pz.AiAgentId
import com.example.core.pz.CentralAgentCoordinator
import com.example.core.pz.CorrectionLearningEngine
import com.example.core.pz.DeviceHealthMonitor
import com.example.core.pz.PzAutonomousModIntelligenceEngine
import com.example.core.pz.PzKnowledgeBaseEngine
import com.example.core.pz.PzKnowledgeCategory
import com.example.core.pz.PzKnowledgeEntry
import com.example.core.pz.PzKnowledgeRagEngine
import com.example.core.pz.PzVersionScope
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportTranslationItem
import com.example.core.zip.ZipExporter
import com.example.data.local.AppDatabase
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import com.example.data.repository.ModTranslatorRepository
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class AdvancedAutonomousPzUpgradeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var workDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        workDir = File(context.cacheDir, "pz_upgrade_test_${UUID.randomUUID()}").apply { mkdirs() }
        FirebaseAiService.testBackendRef.set(null)
    }

    @After
    fun tearDown() {
        FirebaseAiService.testBackendRef.set(null)
        db.close()
        workDir.deleteRecursively()
    }

    @Test
    fun `pz knowledge base, b41 vs b42 isolation, rag citations, and anti-hallucination guard work accurately`() {
        val b42Ver = PzKnowledgeRagEngine.inferVersionFromPathsAndContent(
            listOf("42/mod.info", "42/media/scripts/recipes/craftRecipe_forge.txt", "42/media/lua/shared/Translate/AR/UI_AR.txt")
        )
        assertEquals(PzVersionScope.B42, b42Ver)

        val bothVer = PzKnowledgeRagEngine.inferVersionFromPathsAndContent(
            listOf("media/lua/client/Old.lua", "42/media/lua/client/New.lua")
        )
        assertEquals(PzVersionScope.BOTH, bothVer)

        // Strict B42 query must retrieve B42 entries (craftRecipe / ARB / language.txt) and NOT return B41-only rules
        val b42Rag = PzKnowledgeRagEngine.retrieve(
            filePath = "42/media/scripts/craftRecipe_Metal.txt",
            snippetOrQuery = "craftRecipe inputs outputs TimedAction ARB language.txt",
            targetVersion = PzVersionScope.B42
        )
        assertTrue(b42Rag.chunks.isNotEmpty())
        assertTrue(b42Rag.chunks.none { it.entry.versionScope == PzVersionScope.B41 })
        assertTrue(b42Rag.confidenceScore >= 0.45)
        assertTrue(b42Rag.matchingApiDiffs.any { it.symbolOrPattern.contains("craftRecipe", ignoreCase = true) })

        // Anti-hallucination guard when querying unknown fictional symbol
        val unknownRag = PzKnowledgeRagEngine.retrieve(
            filePath = "media/lua/client/TotallyUnknownXYZ.lua",
            snippetOrQuery = "zxqUnknownImaginaryApi9999",
            targetVersion = PzVersionScope.B42
        )
        assertTrue(unknownRag.requiresUserSourceVerification)
        assertTrue(unknownRag.confidenceScore < 0.45)

        // Incremental Knowledge Update preserves legacy B41 entries while marking B42 replacement
        val updateSummary = PzKnowledgeBaseEngine.mergeKnowledgeUpdates(
            incoming = listOf(
                PzKnowledgeEntry(
                    id = "custom_test_b42_entry",
                    titleAr = "دليل محاكاة مخصص B42",
                    titleEn = "Custom B42 Fluid Entity Guide",
                    versionScope = PzVersionScope.B42,
                    category = PzKnowledgeCategory.SCRIPTS_RECIPES,
                    summaryAr = "دعم Fluid وEntity في B42 دون حذف التوافق القديم.",
                    technicalDetail = "Entity component fluid container definition",
                    keywords = listOf("fluid", "entity", "b42"),
                    sourceName = "Official PZ B42 Mapping",
                    lastUpdatedDate = "2026-04-01"
                )
            ),
            preserveLegacyB41 = true
        )
        assertTrue(updateSummary.addedCount + updateSummary.updatedCount >= 1)
    }

    @Test
    fun `autonomous mod intelligence builds cross-file entity graph and detects ar loader state`() {
        val ws = File(workDir, "pz_intel_mod").apply { mkdirs() }
        val orig = File(ws, "original").apply { mkdirs() }

        File(orig, "42/mod.info").apply {
            parentFile?.mkdirs()
            writeText("name=Survivor Stories\nid=SurvivorStoriesB42\nversionMin=42.0.0\n", StandardCharsets.UTF_8)
        }
        File(orig, "42/media/lua/shared/NPC_Marcus.lua").apply {
            parentFile?.mkdirs()
            writeText(
                """
                Events.OnGameStart.Add(function()
                    local npc = "Marcus Vance"
                    Say(getText("UI_Dialogue_Marcus_Greet"))
                end)
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
        }
        File(orig, "42/media/scripts/craftRecipe_Camp.txt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                module Camp {
                    craftRecipe CraftTorch {
                        inputs { item 1 [Base.TreeBranch], }
                    }
                }
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
        }
        File(orig, "42/media/lua/shared/Translate/EN/UI_EN.txt").apply {
            parentFile?.mkdirs()
            writeText("UI_EN = {\n    UI_Dialogue_Marcus_Greet = \"Stay safe near West Point, Marcus Vance!\",\n}\n", StandardCharsets.UTF_8)
        }

        val files = listOf(
            ModFileEntity(1L, "p1", "42/mod.info", "INFO", 50L, 1L, 1, "EXTRACTED"),
            ModFileEntity(2L, "p1", "42/media/lua/shared/NPC_Marcus.lua", "LUA", 120L, 2L, 0, "EXTRACTED"),
            ModFileEntity(3L, "p1", "42/media/scripts/craftRecipe_Camp.txt", "TXT", 120L, 3L, 0, "EXTRACTED"),
            ModFileEntity(4L, "p1", "42/media/lua/shared/Translate/EN/UI_EN.txt", "TRANSLATE", 100L, 4L, 1, "EXTRACTED")
        )
        val entries = listOf(
            TranslationEntryEntity(
                id = 10L, projectId = "p1", entryUid = "e1", memoryKey = "UI_Dialogue_Marcus_Greet",
                filePath = "42/media/lua/shared/Translate/EN/UI_EN.txt", kind = "TRANSLATE", format = "LUA_SHORT",
                startOffset = 10, endOffset = 50, rawToken = "\"Stay safe near West Point, Marcus Vance!\"",
                sourceText = "Stay safe near West Point, Marcus Vance!",
                translatedText = "", status = TranslationStatus.PENDING.name, keyName = "UI_Dialogue_Marcus_Greet"
            )
        )

        val reportBefore = PzAutonomousModIntelligenceEngine.analyzeMod(ws, files, entries, PzArabicCodeMode.AUTO)
        assertEquals(PzVersionScope.B42, reportBefore.pzVersion)
        assertTrue(reportBefore.crossFileDb.crossFileLinksCount >= 1)
        assertTrue(reportBefore.crossFileDb.entities.isNotEmpty())
        assertFalse("Missing AR language.txt should be flagged before repair", reportBefore.loaderVerification.loaderVerified)

        // Now add valid AR folder + language.txt + UI_AR.txt and verify loader becomes verified
        File(orig, "42/media/lua/shared/Translate/AR/language.txt").apply {
            parentFile?.mkdirs()
            writeText("VERSION = 1,\ntext = Arabic,\ncharset = UTF-8,\n", StandardCharsets.UTF_8)
        }
        File(orig, "42/media/lua/shared/Translate/AR/UI_AR.txt").apply {
            writeText("UI_AR = {\n    UI_Dialogue_Marcus_Greet = \"ابقَ آمناً قرب ويست بوينت يا ماركوس فانس!\",\n}\n", StandardCharsets.UTF_8)
        }
        val filesAfter = files + listOf(
            ModFileEntity(5L, "p1", "42/media/lua/shared/Translate/AR/language.txt", "TXT", 45L, 5L, 0, "EXTRACTED"),
            ModFileEntity(6L, "p1", "42/media/lua/shared/Translate/AR/UI_AR.txt", "TRANSLATE", 90L, 6L, 1, "EXTRACTED")
        )
        val reportAfter = PzAutonomousModIntelligenceEngine.analyzeMod(ws, filesAfter, entries, PzArabicCodeMode.AUTO)
        assertTrue("Expected AR loader verified after adding valid language.txt and UI_AR.txt", reportAfter.loaderVerification.loaderVerified)
    }

    @Test
    fun `1000 string real benchmark before sequential vs after adaptive parallel reports exact throughput and zero loss`() = runBlocking {
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/gt") { exchange ->
            // Realistic simulated remote server latency (3 ms per HTTP roundtrip)
            Thread.sleep(3)
            requestCount.incrementAndGet()
            val rawReqBody = exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val queryParams = exchange.requestURI.rawQuery.orEmpty().ifBlank { rawReqBody }
            val qParam = queryParams.split('&')
                .firstOrNull { it.startsWith("q=") }
                ?.substringAfter("q=")
                ?.let { URLDecoder.decode(it, "UTF-8") }
                .orEmpty()
            val lines = qParam.split(Regex("""\s*\[\[91820\]\]\s*"""))
            val translated = lines.joinToString("\n[[91820]]\n") { line ->
                val num = Regex("""\d+""").find(line)?.value ?: "0"
                "معدات البقاء رقم $num"
            }
            val quoted = JSONObject.quote(translated)
            val body = """[[[$quoted,"src"]]]""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/gt"
            val api = TranslationApiClient(primaryUrl = endpoint, fallbackUrl = endpoint)
            val engineCfg = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.FAST_PARALLEL,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE),
                sourceLang = "en",
                targetLang = "ar"
            )

            // Generate 1000 unique strings
            val entries = (1..1000).map { idx ->
                TranslationEntryEntity(
                    id = idx.toLong(),
                    projectId = "bench_1000",
                    entryUid = "uid_$idx",
                    memoryKey = "UI_Item_$idx",
                    filePath = "media/lua/shared/Translate/EN/UI_EN.txt",
                    kind = FileKind.TRANSLATE.name,
                    format = StringFormat.LUA_SHORT.name,
                    startOffset = idx * 10,
                    endOffset = idx * 10 + 5,
                    rawToken = "\"Survival item $idx\"",
                    sourceText = "Survival item $idx",
                    translatedText = "",
                    status = TranslationStatus.PENDING.name,
                    keyName = "UI_Item_$idx"
                )
            }

            // BEFORE: Sequential 1-by-1 baseline (mirrors pre-upgrade non-batched single-worker calls)
            requestCount.set(0)
            val beforeStart = System.currentTimeMillis()
            var beforeSucceeded = 0
            for (item in entries) {
                val out = api.translateBatchWithRetry(
                    batch = listOf(
                        TranslationBatchItem(item.id, item.entryUid, item.filePath, item.sourceText)
                    ),
                    timeoutSeconds = 10,
                    maxRetries = 1,
                    engineConfig = engineCfg
                )
                if (out.accepted.containsKey(item.id)) beforeSucceeded++
            }
            val beforeElapsedMs = (System.currentTimeMillis() - beforeStart).coerceAtLeast(1L)
            val beforeRequests = requestCount.get()
            val beforeSps = beforeSucceeded * 1000.0 / beforeElapsedMs
            val beforeAvgMs = beforeElapsedMs.toDouble() / beforeSucceeded.coerceAtLeast(1)

            // AFTER: Adaptive Parallel Orchestrator + Dynamic Batching + O(1) Cache
            requestCount.set(0)
            val heapBefore = DeviceHealthMonitor.capture(context).usedHeapMb
            val persisted = mutableListOf<Long>()
            val afterStart = System.currentTimeMillis()
            val summary = HighSpeedTranslationOrchestrator.runParallelTranslation(
                context = context,
                projectId = "bench_1000",
                workspaceDirPath = workDir.absolutePath,
                candidates = entries,
                cache = PreloadedTranslationCache(emptyMap(), emptyMap()),
                hashFn = ModTranslatorRepository.Companion::hashSource,
                apiClient = api,
                engineConfig = engineCfg,
                batchSizeSetting = 32,
                delayBetweenBatchesMs = 0,
                timeoutSeconds = 10,
                maxRetries = 2,
                protectedProperNouns = emptyList(),
                isStopRequested = { false },
                persistBatch = { updates, _, _ ->
                    synchronized(persisted) {
                        persisted.addAll(updates.map { it.entry.id })
                    }
                },
                onProgress = {},
                allProjectEntries = entries
            )
            val afterElapsedMs = (System.currentTimeMillis() - afterStart).coerceAtLeast(1L)
            val afterRequests = requestCount.get()
            val afterHealth = DeviceHealthMonitor.capture(context)
            val heapDeltaMb = afterHealth.usedHeapMb - heapBefore
            val totalReqs = (summary.successfulRequests + summary.failedRequests).coerceAtLeast(1)
            val successRatePct = (summary.successfulRequests * 100.0) / totalReqs

            System.out.println(
                "[BENCHMARK_1000] BEFORE_MS=$beforeElapsedMs BEFORE_SPS=${"%.2f".format(beforeSps)} BEFORE_AVG_MS=${"%.2f".format(beforeAvgMs)} BEFORE_REQS=$beforeRequests | " +
                    "AFTER_MS=$afterElapsedMs AFTER_SPS=${"%.2f".format(summary.stringsPerSecond)} AFTER_AVG_MS=${"%.2f".format(summary.avgMsPerString)} AFTER_REQS=$afterRequests " +
                    "SUCCESS_RATE=${"%.1f".format(successRatePct)}% MEMORY_DELTA_MB=${"%.2f".format(heapDeltaMb)} BATTERY=${afterHealth.batteryLevelPct}%"
            )

            assertEquals(1000, beforeSucceeded)
            assertEquals(1000, summary.succeededCount)
            assertEquals(0, summary.failedCount)
            assertEquals(1000, persisted.distinct().size)
            assertTrue("Expected >=99% request success rate", successRatePct >= 99.0)
            assertTrue(
                "Expected dramatic speedup (after=${summary.stringsPerSecond} vs before=$beforeSps)",
                summary.stringsPerSecond > beforeSps * 4.0
            )
            assertTrue("Expected drastic HTTP request reduction ($afterRequests vs $beforeRequests)", afterRequests < beforeRequests / 10)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `adaptive controller routes simple vs dialogue, reacts to slow server, and battery health throttles workers`() {
        val controller = AdaptiveTranslationController(baseBatchSize = 24, maxHardwareWorkers = 6)

        // Smart routing: simple UI text uses fast engine, complex dialogue uses Gemini AI when enabled
        val multiCfg = EngineConfig(
            engine = TranslationEngine.GEMINI_AI,
            multiEngineMode = MultiEngineMode.FAST_PARALLEL,
            enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.GEMINI_AI)
        )
        val uiRouted = controller.selectEngineConfigForBatch(
            multiCfg,
            sourcesInBatch = listOf("Open Door"),
            filePaths = listOf("media/lua/shared/Translate/EN/UI_EN.txt")
        )
        val dialogueRouted = controller.selectEngineConfigForBatch(
            multiCfg,
            sourcesInBatch = listOf("Hey survivor, watch out! Zombies are near the bunker gate?"),
            filePaths = listOf("media/radio/recorded_media/Radio_Broadcast.xml")
        )
        assertEquals(TranslationEngine.GOOGLE_TRANSLATE, uiRouted.engine)
        assertEquals(TranslationEngine.GEMINI_AI, dialogueRouted.engine)

        // In-flight dedup prevents duplicate concurrent requests for identical text
        assertTrue(controller.tryClaimInFlight("Open Door"))
        assertFalse(controller.tryClaimInFlight("Open Door"))
        controller.releaseInFlight("Open Door")
        assertTrue(controller.tryClaimInFlight("Open Door"))
        controller.releaseInFlight("Open Door")

        // Slow server detection scales down batch size & concurrency
        val initialBatch = controller.currentBatchSize()
        repeat(4) {
            controller.recordOutcome(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                latencyMs = 4500L,
                itemsCount = 10,
                rateLimited = true,
                succeeded = false
            )
        }
        assertTrue(controller.isSlowServerDetected())
        assertTrue(controller.currentBatchSize() < initialBatch)

        // Real Android BatteryManager conservation telemetry
        val lowBatteryIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 14)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
        }
        context.sendStickyBroadcast(lowBatteryIntent)
        val health = DeviceHealthMonitor.capture(context)
        assertEquals(14, health.batteryLevelPct)
        assertFalse(health.isCharging)
        assertTrue(health.lowBatteryConservationActive)
        assertEquals(2, health.recommendedMaxWorkers)
        assertTrue("Expected throttled batch cap <= 12, got ${health.recommendedBatchCap}", health.recommendedBatchCap <= 12)
    }

    @Test
    fun `10 agent pipeline, safe auto-repair, unused lua preservation, approved protection, gemini rag and rollback execute cleanly`() = runBlocking {
        // Attach deterministic Gemini backend for JVM verification of RAG + Gemini analysis
        FirebaseAiService.testBackendRef.set(
            object : GeminiExecutionBackend {
                override suspend fun probeConnection(modelId: String) = "لوح خشبي" to modelId
                override suspend fun translateBatch(
                    modelId: String, texts: List<String>, sourceLang: String, targetLang: String, styleLabel: String, isComplexOrReview: Boolean
                ) = texts.map { "ترجمة محاكاة: $it" } to modelId
                override suspend fun reviewAndRepair(modelId: String, items: List<Pair<String, String>>, glossaryHints: List<Pair<String, String>>) =
                    items.map { Triple(false, it.second, "") } to modelId
                override suspend fun analyzePzWithRag(
                    modelId: String, filePath: String, codeOrJsonSnippet: String, ragPromptBlock: String, ragConfidence: Double
                ): PzRagAiAnalysisResult {
                    return PzRagAiAnalysisResult(
                        analysisSummaryAr = "تحليل RAG ناجح عبر $modelId",
                        detectedSemanticIssuesAr = listOf("تأكد من جدول AR في B42"),
                        suggestedFixesAr = listOf("حافظ على language.txt بترميز UTF-8"),
                        unifiedTermsSuggestions = listOf("West Point" to "ويست بوينت"),
                        citedKnowledgeIds = listOf("b42_translate_layout"),
                        confidenceScore = ragConfidence,
                        requiresUserSourceVerification = false,
                        modelUsed = modelId
                    )
                }
            }
        )

        val geminiConn = FirebaseAiService.testConnection(GeminiModelOption.AUTO_ADAPTIVE)
        assertTrue(geminiConn.isSuccess)
        val ragAi = FirebaseAiService.analyzePzModWithRag(
            filePath = "42/media/lua/shared/Translate/AR/UI_AR.txt",
            codeOrJsonSnippet = "craftRecipe ARB language.txt",
            pzVersion = PzVersionScope.B42
        ).getOrThrow()
        assertTrue(ragAi.citedKnowledgeIds.isNotEmpty())
        assertTrue(ragAi.unifiedTermsSuggestions.isNotEmpty())

        // Prepare mod workspace containing:
        // 1) UTF-8 BOM in Lua file + an unused Lua function (must NEVER be deleted!)
        // 2) Syntax broken Lua file (dangerous non-autoFixable -> must pause/block if unapproved)
        // 3) TRANSLATE_TABLE_MISMATCH (UI_EN inside AR)
        // 4) Missing language.txt
        val ws = File(workDir, "autonomous_mod_ws").apply { mkdirs() }
        val orig = File(ws, "original").apply { mkdirs() }
        val safeLuaPath = "42/media/lua/client/SafePanel.lua"
        val brokenLuaPath = "42/media/lua/client/BrokenSyntax.lua"
        val enPath = "42/media/lua/shared/Translate/EN/UI_EN.txt"
        val arPath = "42/media/lua/shared/Translate/AR/UI_AR.txt"

        File(orig, "42/mod.info").apply {
            parentFile?.mkdirs()
            writeText("name=Bunker Mod\nid=BunkerModB42\nversionMin=42.0.0\n", StandardCharsets.UTF_8)
        }
        val safeLuaText = """
            local function unusedDebugHook(x)
                return x * 2
            end
            function Bunker_Init()
                print(getText("UI_Bunker_Open"))
            end
        """.trimIndent()
        File(orig, safeLuaPath).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + safeLuaText.toByteArray(StandardCharsets.UTF_8))
        }
        File(orig, brokenLuaPath).apply {
            parentFile?.mkdirs()
            writeText("function brokenUnclosed(", StandardCharsets.UTF_8)
        }
        File(orig, enPath).apply {
            parentFile?.mkdirs()
            writeText("UI_EN = {\n    UI_Bunker_Open = \"Open Bunker Door\",\n    UI_Bunker_Status = \"Power Online\",\n}\n", StandardCharsets.UTF_8)
        }
        File(orig, arPath).apply {
            parentFile?.mkdirs()
            writeText("UI_EN = {\n    UI_Bunker_Open = \"افتح باب المخبأ\",\n}\n", StandardCharsets.UTF_8)
        }

        val proj = ModProjectEntity(
            id = "auto_p1", archiveName = "BunkerMod.zip", archiveSizeBytes = 1024L, fingerprint = "fp1",
            workspaceDirPath = ws.absolutePath, totalFiles = 5, supportedFiles = 5, ignoredFiles = 0,
            createdAtMillis = 100L, updatedAtMillis = 100L, modDisplayName = "Bunker Mod", modId = "BunkerModB42", modVersion = "1.0"
        )
        val files = listOf(
            ModFileEntity(1L, "auto_p1", "42/mod.info", "INFO", 40L, 1L, 0, "EXTRACTED"),
            ModFileEntity(2L, "auto_p1", safeLuaPath, "LUA", 90L, 2L, 0, "EXTRACTED"),
            ModFileEntity(3L, "auto_p1", brokenLuaPath, "LUA", 24L, 3L, 0, "EXTRACTED"),
            ModFileEntity(4L, "auto_p1", enPath, "TRANSLATE", 80L, 4L, 2, "EXTRACTED"),
            ModFileEntity(5L, "auto_p1", arPath, "TRANSLATE", 50L, 5L, 0, "EXTRACTED")
        )

        val (_, extractedEn) = FileAnalyzer.analyzeFile(enPath, File(orig, enPath), 4L)
        assertEquals(2, extractedEn.size)
        val currentEntries = extractedEn.mapIndexed { idx, ex ->
            val isApproved = ex.keyName == "UI_Bunker_Open"
            TranslationEntryEntity(
                id = (idx + 1).toLong(),
                projectId = "auto_p1",
                entryUid = "e_${idx + 1}",
                memoryKey = ex.keyName ?: "k_$idx",
                filePath = ex.filePath,
                kind = ex.kind.name,
                format = ex.format.name,
                startOffset = ex.startOffset,
                endOffset = ex.endOffset,
                rawToken = ex.rawToken,
                sourceText = ex.sourceText,
                translatedText = if (isApproved) "افتح باب المخبأ المعتمد" else "",
                status = if (isApproved) TranslationStatus.APPROVED.name else TranslationStatus.PENDING.name,
                keyName = ex.keyName,
                quoteChar = ex.quoteChar.toString(),
                longBracketEqCount = ex.longBracketEqCount,
                occIndex = ex.occIndex
            )
        }.toMutableList()

        val feedbacks = listOf(
            TranslationFeedbackEntity(
                sourceNormalized = "open bunker door",
                sourceText = "Open Bunker Door",
                rejectedTranslation = "افتح الباب",
                correctedArabic = "حاولنا استبدال المعتمد",
                mistakeCategory = "CONSISTENCY",
                ruleSummaryAr = "توحيد",
                confirmationCount = 2
            )
        )

        val outZip = File(workDir, "BunkerMod_AR.zip")
        val finalSnap = CentralAgentCoordinator.runAutonomousPipeline(
            project = proj,
            files = files,
            entriesProvider = { currentEntries.toList() },
            feedbackProvider = { feedbacks },
            arabicCodeMode = PzArabicCodeMode.AUTO,
            approveDangerousCodeEdits = false,
            translateStep = { pending ->
                // Translate entry 2 cleanly
                currentEntries[1] = currentEntries[1].copy(
                    translatedText = "الطاقة متصلة",
                    status = TranslationStatus.AUTO_TRANSLATED.name
                )
                com.example.core.api.HighSpeedRunSummary(
                    totalQueued = pending.size, processedCount = pending.size, fetchedCount = pending.size,
                    succeededCount = pending.size, needsReviewCount = 0, failedCount = 0, memoryHitsCount = 0,
                    retriedFailedCount = 0, recoveredOnRetryCount = 0, stringsPerMinute = 600.0, stringsPerSecond = 10.0,
                    workerCountUsed = 4, elapsedMs = 100L, statusMessage = "اكتملت", activeEngineName = "Google", activeModelName = "Adaptive"
                )
            },
            applySafeEntryUpdates = { changes ->
                // Must NEVER contain APPROVED entry id=1L
                assertTrue(changes.none { it.first.id == 1L })
                0
            },
            buildFinalZipStep = { _ ->
                ZipExporter.exportProject(
                    originalWorkspaceDir = orig,
                    originalFiles = files.map { it.relativePath },
                    items = currentEntries.map {
                        ExportTranslationItem(it.filePath, FileKind.TRANSLATE, StringFormat.LUA_SHORT, it.startOffset, it.endOffset, it.rawToken, it.sourceText, it.translatedText, '"')
                    },
                    outputZipFile = outZip,
                    options = ExportOptions(allowPartial = true),
                    placeholderChecker = { s, d -> PlaceholderProtector.hasMismatch(s, d) }
                )
            },
            onSnapshot = {}
        )

        // All 10 agents present and executed; all 10 stages completed
        assertEquals(10, finalSnap.agents.size)
        assertTrue(
            "All 10 agents should finish cleanly, got: ${finalSnap.agents.map { "${it.agentId}=${it.state}" }} (${finalSnap.lastReportTextAr})",
            finalSnap.agents.all { it.state == AgentExecutionState.DONE || it.state == AgentExecutionState.WARNING }
        )
        assertEquals(10, finalSnap.stages.size)
        assertTrue(finalSnap.stages.all { it.status == AgentExecutionState.DONE || it.status == AgentExecutionState.WARNING })

        // Safe repairs fixed BOM, language.txt, and UI_EN->UI_AR mismatch; dangerous broken Lua blocked w/o approval
        assertTrue("Expected safe repairs >= 2, got ${finalSnap.fixedErrorsCount}", finalSnap.fixedErrorsCount >= 2)
        assertTrue(finalSnap.pendingDangerousApprovals.any { it.contains("BrokenSyntax.lua") })
        assertTrue(finalSnap.changeLog.isNotEmpty())

        // Unused Lua function MUST NEVER be deleted, and BOM must be stripped cleanly
        val safeLuaAfter = File(orig, safeLuaPath).readText(StandardCharsets.UTF_8)
        assertTrue(safeLuaAfter.contains("unusedDebugHook"))
        assertFalse(safeLuaAfter.startsWith("\uFEFF"))

        // APPROVED entry MUST NEVER be modified by correction learning or pipeline!
        assertEquals("افتح باب المخبأ المعتمد", currentEntries[0].translatedText)
        assertEquals(TranslationStatus.APPROVED.name, currentEntries[0].status)

        // ZIP exported and limitation explicitly disclosed
        assertNotNull(finalSnap.exportedZipPath)
        assertTrue(File(finalSnap.exportedZipPath!!).exists())
        assertFalse(finalSnap.postAudit!!.liveGameLaunchAvailableOnAndroid)
        assertTrue(finalSnap.postAudit!!.gameTestLimitationNoteAr.contains("Android"))

        // Verify rollback from ChangeLog restores backup cleanly
        val arChange = finalSnap.changeLog.firstOrNull { !it.dangerousRequiresApproval && it.filePath.endsWith("UI_AR.txt") }
        if (arChange != null) {
            val restored = CentralAgentCoordinator.revertChangeLogBackup(ws, arChange)
            assertTrue(restored)
            assertTrue(File(orig, arPath).readText(StandardCharsets.UTF_8).contains("UI_EN ="))
        }

        // Verify Pause works cleanly at stage 1
        val pausedSnap = CentralAgentCoordinator.runAutonomousPipeline(
            project = proj, files = files, entriesProvider = { currentEntries }, feedbackProvider = { emptyList() },
            arabicCodeMode = PzArabicCodeMode.AUTO, approveDangerousCodeEdits = false,
            translateStep = { throw AssertionError("Should not run stage 5 when paused") },
            applySafeEntryUpdates = { 0 }, buildFinalZipStep = { null },
            isPauseRequested = { true }, onSnapshot = {}
        )
        assertTrue(pausedSnap.isPaused)
        assertEquals(1, pausedSnap.currentStageNumber)
    }

    @Test
    fun `compose ui renders pz autonomous control center, 10 agent cards, device health, and rag tab`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_open_pz_hub_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("device_health_card").assertIsDisplayed()
        composeRule.onNodeWithTag("start_autonomous_pipeline_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("pz_autonomous_lazy_list")
            .performScrollToNode(hasTestTag("agent_card_${AiAgentId.MOD_ANALYZER.name}"))
        composeRule.onNodeWithTag("agent_card_${AiAgentId.MOD_ANALYZER.name}").assertIsDisplayed()

        // Switch to Knowledge & RAG tab and run a real RAG query
        composeRule.onNodeWithTag("pz_hub_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_rag_search_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("rag_result_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("rag_result_card").assertIsDisplayed()

        // Switch to Relations & Learning tab
        composeRule.onNodeWithTag("pz_hub_tab_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_pz_intel_scan_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("apply_learned_safely_btn").assertIsDisplayed()
    }
}
