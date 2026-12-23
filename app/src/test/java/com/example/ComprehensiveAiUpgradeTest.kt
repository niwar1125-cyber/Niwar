package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.FirebaseAiService
import com.example.core.ai.GeminiExecutionBackend
import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.api.EngineConfig
import com.example.core.api.EngineCredentialConfig
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.GeminiModelOption
import com.example.core.api.HighSpeedProgressSnapshot
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.parsers.FileKind
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslationStatus
import com.example.core.zip.ZipEngine
import com.example.data.local.AppDatabase
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.security.TranslatorSettings
import com.example.ui.TranslationRunState
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TranslationWorkspaceScreen
import com.example.ui.theme.AIModTranslatorTheme
import com.google.firebase.ai.type.ThinkingLevel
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class ComprehensiveAiUpgradeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Gemini tiered model routing AUTO_ADAPTIVE uses Flash-Lite for short batches, Hydrogen for complex or review, and Argon when chosen`() = runBlocking {
        val observedCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val backend = object : GeminiExecutionBackend {
            override suspend fun translateBatch(
                modelId: String,
                payloads: List<String>,
                srcLang: String,
                dstLang: String,
                styleLabel: String,
                isComplex: Boolean
            ): Pair<List<String>, String> {
                observedCalls.add("BATCH" to modelId)
                val out = payloads.map { txt ->
                    when {
                        txt.contains("piece of cake", ignoreCase = true) ->
                            "أمر سهل للغاية، هذا %1\$s جاهز"
                        else -> "عنصر: $txt"
                    }
                }
                return out to modelId
            }

            override suspend fun reviewAndRepair(
                modelId: String,
                items: List<Pair<String, String>>,
                glossaryHints: List<Pair<String, String>>
            ): Pair<List<Triple<Boolean, String, String>>, String> {
                observedCalls.add("REVIEW" to modelId)
                val repaired = items.map { (_, ar) ->
                    Triple(true, ar.replace("قطعة كعك", "أمر سهل للغاية"), "تم إصلاح الترجمة الحرفية")
                }
                return repaired to modelId
            }

            override suspend fun probeConnection(modelId: String): Pair<String, String> {
                observedCalls.add("PROBE" to modelId)
                return "لوح خشبي" to modelId
            }
        }

        FirebaseAiService.testBackendRef.set(backend)
        try {
            // Verify thinking levels obey Gemini model rules (MINIMAL ONLY on Flash-Lite)
            assertEquals(ThinkingLevel.MINIMAL, FirebaseAiService.thinkingLevelForModel(FirebaseAiService.MODEL_FAST_LITE))
            assertEquals(ThinkingLevel.LOW, FirebaseAiService.thinkingLevelForModel(FirebaseAiService.MODEL_BALANCED_HYDROGEN))
            assertEquals(ThinkingLevel.LOW, FirebaseAiService.thinkingLevelForModel(FirebaseAiService.MODEL_GENERAL_FLASH))
            assertEquals(ThinkingLevel.LOW, FirebaseAiService.thinkingLevelForModel(FirebaseAiService.MODEL_DEEP_ARGON))

            // 1. Short batch under AUTO_ADAPTIVE -> Flash-Lite
            val fastRes = FirebaseAiService.translateBatchStructured(
                payloads = listOf("Open Door", "Close Bag"),
                srcLang = "en",
                dstLang = "ar",
                styleLabel = "فصحى قياسية",
                modelOption = GeminiModelOption.AUTO_ADAPTIVE
            ).getOrThrow()
            assertEquals(FirebaseAiService.MODEL_FAST_LITE, fastRes.modelUsed)
            assertEquals(2, fastRes.translations.size)

            // 2. Complex dialogue batch under AUTO_ADAPTIVE -> Gemini 4 Hydrogen
            val complexRes = FirebaseAiService.translateBatchStructured(
                payloads = listOf("Wait, is this piece of cake really safe enough for the survivors? Don't drop your guard!"),
                srcLang = "en",
                dstLang = "ar",
                styleLabel = "فصحى قياسية",
                modelOption = GeminiModelOption.AUTO_ADAPTIVE
            ).getOrThrow()
            assertEquals(FirebaseAiService.MODEL_BALANCED_HYDROGEN, complexRes.modelUsed)

            // 3. Explicit DEEP_ARGON choice -> Gemini 4 Argon
            val argonRes = FirebaseAiService.translateBatchStructured(
                payloads = listOf("Hello world"),
                srcLang = "en",
                dstLang = "ar",
                styleLabel = "فصحى قياسية",
                modelOption = GeminiModelOption.DEEP_ARGON
            ).getOrThrow()
            assertEquals(FirebaseAiService.MODEL_DEEP_ARGON, argonRes.modelUsed)

            // 4. AI Quality Review Gate routes to Hydrogen under AUTO_ADAPTIVE
            val reviewRes = FirebaseAiService.reviewAndRepairBatch(
                items = listOf("This is a piece of cake" to "هذا قطعة كعك"),
                modelOption = GeminiModelOption.AUTO_ADAPTIVE
            ).getOrThrow()
            assertEquals(FirebaseAiService.MODEL_BALANCED_HYDROGEN, reviewRes.first().modelUsed)
            assertTrue(reviewRes.first().correctedArabic.contains("أمر سهل للغاية"))

            // 5. Connection probe via TranslationApiClient populates modelUsed
            val apiClient = TranslationApiClient()
            val probe = apiClient.testEngineConnection(
                EngineConfig(
                    engine = TranslationEngine.GEMINI_AI,
                    enabledEngines = setOf(TranslationEngine.GEMINI_AI),
                    geminiModelMode = GeminiModelOption.GENERAL_FLASH_38
                )
            )
            assertTrue(probe.success)
            assertEquals(FirebaseAiService.MODEL_GENERAL_FLASH, probe.modelUsed)
            assertTrue(probe.detailMessage.contains(FirebaseAiService.MODEL_GENERAL_FLASH))
        } finally {
            FirebaseAiService.testBackendRef.set(null)
        }
    }

    @Test
    fun `keyless open-source OpenAI endpoint (Ollama preset) translates native JSON batches and automatically fails over from broken primary`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(8)
        val openAiCalls = AtomicInteger(0)
        val brokenCalls = AtomicInteger(0)

        server.createContext("/v1/chat/completions") { ex ->
            openAiCalls.incrementAndGet()
            // Keyless local server must work even when Authorization header is absent
            val authHeader = ex.requestHeaders.getFirst("Authorization")
            assertTrue("Expected no forced Authorization when API key is blank", authHeader == null || authHeader.isBlank())

            val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val req = JSONObject(body)
            val prompt = req.getJSONArray("messages").getJSONObject(1).getString("content")
            val arrJson = if (prompt.trim().startsWith("[")) {
                val inputArr = JSONArray(prompt)
                val outArr = JSONArray()
                for (i in 0 until inputArr.length()) {
                    val obj = inputArr.getJSONObject(i)
                    val id = obj.getInt("id")
                    val txt = obj.getString("text")
                    val tr = when {
                        txt.contains("Wooden Plank", ignoreCase = true) -> "لوح خشبي"
                        txt.contains("Open Bag", ignoreCase = true) -> txt.replace("Open Bag", "افتح الحقيبة")
                        txt.contains("Close Door", ignoreCase = true) -> "أغلق الباب"
                        else -> "فحص البطارية"
                    }
                    outArr.put(JSONObject().put("id", id).put("ar", tr))
                }
                outArr.toString()
            } else {
                "لوح خشبي"
            }
            val resp = JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject().put("content", arrJson)
                    )
                )
            ).toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/broken-google") { ex ->
            brokenCalls.incrementAndGet()
            val err = """{"error":"upstream 503"}""".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(503, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        server.start()
        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/broken-google",
                    googleFallbackUrl = "http://127.0.0.1:$port/broken-google"
                )
            )

            val config = EngineConfig(
                engine = TranslationEngine.GOOGLE_TRANSLATE,
                multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE, TranslationEngine.OPENAI_COMPATIBLE),
                perEngineCredentials = mapOf(
                    TranslationEngine.OPENAI_COMPATIBLE to EngineCredentialConfig(
                        customEndpoint = "http://127.0.0.1:$port/v1/chat/completions",
                        apiKey = "", // Keyless local Ollama / LM Studio!
                        model = "qwen2.5:7b"
                    )
                )
            )
            val batch = listOf(
                TranslationBatchItem(1L, "u1", "ui.txt", "Wooden Plank"),
                TranslationBatchItem(2L, "u2", "ui.txt", "Open Bag %1\$s"),
                TranslationBatchItem(3L, "u3", "ui.txt", "Close Door"),
                TranslationBatchItem(4L, "u4", "ui.txt", "Check Battery")
            )
            val outcome = apiClient.translateBatchWithRetry(
                batch = batch,
                timeoutSeconds = 10,
                maxRetries = 0,
                engineConfig = config
            )

            assertTrue("Broken primary should have been attempted", brokenCalls.get() >= 1)
            assertEquals("Batch of 4 should complete in 1 OpenAI native JSON call", 1, openAiCalls.get())
            assertEquals(4, outcome.accepted.size)
            assertTrue(outcome.accepted[2L]?.contains("%1\$s") == true)
            assertEquals(TranslationEngine.OPENAI_COMPATIBLE, outcome.fastestEngineUsed)
            assertEquals("qwen2.5:7b", outcome.activeModelName)
            assertTrue(outcome.successfulRequests >= 1)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `quality gate repairs literal calques, presentation forms, broken al spacing, repeated words, and catches terminology conflicts`() = runBlocking {
        // 1. Direct Arabic defect & literal detection
        val (defects, repaired, _) = SmartAiTranslationEngine.detectAndRepairArabicDefects(
            sourceText = "Take weapon from backpack",
            arabicText = "\uFE91\uFEAE\uFEA9 خذ ال  سلاح من الحقيبة الحقيبة"
        )
        assertTrue(defects.isNotEmpty())
        assertTrue(repaired.contains("السلاح"))
        assertFalse(repaired.contains("الحقيبة الحقيبة"))
        assertFalse(repaired.any { it in '\uFB50'..'\uFEFF' })

        val literalReport = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(
            sourceText = "This mission is a piece of cake",
            arabicText = "هذه المهمة قطعة من الكعك"
        )
        assertTrue(literalReport.detectedLiteralRisk)

        // 2. Canonical glossary & terminology conflict check
        val approvedSeed = TranslationEntryEntity(
            projectId = "p1",
            entryUid = "seed_1",
            memoryKey = "mk_seed",
            filePath = "UI_EN.txt",
            kind = FileKind.TRANSLATE.name,
            format = StringFormat.PLAIN.name,
            startOffset = 0,
            endOffset = 9,
            rawToken = "\"Inventory\"",
            sourceText = "Inventory",
            translatedText = "المخزون",
            status = TranslationStatus.APPROVED.name
        )
        val glossary = SmartAiTranslationEngine.buildCanonicalGlossary(listOf(approvedSeed))
        assertEquals("المخزون", glossary["inventory"])

        val conflict = SmartAiTranslationEngine.detectTermInconsistency("Inventory", "الحقيبة", glossary)
        assertNotNull(conflict)
        assertEquals("المخزون", conflict?.canonicalArabic)

        // 3. Orchestrator runs AI repair pass on flagged literal translation via Gemini AI review gate
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.substringAfter("q=").substringBefore("&"), "UTF-8")
            val out = if (q.contains("piece of cake", ignoreCase = true)) {
                "هذه المهمة قطعة كعك %1\$s"
            } else {
                "عنصر نظام $q"
            }
            val json = JSONArray().put(JSONArray().put(JSONArray().put(out).put(q))).toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()

        val reviewTriggered = AtomicInteger(0)
        FirebaseAiService.testBackendRef.set(object : GeminiExecutionBackend {
            override suspend fun translateBatch(modelId: String, payloads: List<String>, srcLang: String, dstLang: String, styleLabel: String, isComplex: Boolean) =
                payloads.map { "ترجمة $it" } to modelId

            override suspend fun reviewAndRepair(modelId: String, items: List<Pair<String, String>>, glossaryHints: List<Pair<String, String>>): Pair<List<Triple<Boolean, String, String>>, String> {
                reviewTriggered.incrementAndGet()
                return items.map { (_, ar) ->
                    Triple(true, ar.replace("قطعة كعك", "أمر سهل جداً"), "إصلاح تعبير مجازي")
                } to FirebaseAiService.MODEL_BALANCED_HYDROGEN
            }

            override suspend fun probeConnection(modelId: String) = "اختبار" to modelId
        })

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google"
                )
            )
            val repo = ModTranslatorRepository(context = context, db = db, apiClient = apiClient)
            val ws = tempFolder.newFolder("ws_ai_gate")
            db.modProjectDao().upsertProject(
                ModProjectEntity(
                    id = "p_gate",
                    archiveName = "gate.zip",
                    archiveSizeBytes = 100L,
                    fingerprint = "fp_gate",
                    workspaceDirPath = ws.absolutePath,
                    totalFiles = 1,
                    supportedFiles = 1,
                    ignoredFiles = 0,
                    createdAtMillis = 1L,
                    updatedAtMillis = 1L
                )
            )
            val entry = TranslationEntryEntity(
                projectId = "p_gate",
                entryUid = "e_idiom",
                memoryKey = "mk_idiom",
                filePath = "UI_EN.txt",
                kind = FileKind.TRANSLATE.name,
                format = StringFormat.PLAIN.name,
                startOffset = 0,
                endOffset = 30,
                rawToken = "\"This is a piece of cake %1\$s\"",
                sourceText = "This is a piece of cake %1\$s",
                status = TranslationStatus.PENDING.name
            )
            db.translationEntryDao().insertEntries(listOf(entry))
            val saved = db.translationEntryDao().getEntriesForProject("p_gate")

            val summary = repo.translateEntriesHighSpeed(
                projectId = "p_gate",
                candidates = saved,
                settings = TranslatorSettings(
                    engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                    multiEngineModeName = MultiEngineMode.FALLBACK_PRIORITY.name,
                    enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE.name, TranslationEngine.GEMINI_AI.name),
                    aiMultiPassEnabled = true
                )
            )
            val after = db.translationEntryDao().getEntriesForProject("p_gate").first()
            assertEquals(1, reviewTriggered.get())
            assertTrue("Repaired output should replace literal calque", after.translatedText.contains("أمر سهل جداً"))
            assertTrue("Placeholder must stay intact after AI repair", after.translatedText.contains("%1\$s"))
            assertTrue(summary.successfulRequests >= 1)
            assertTrue(summary.avgMsPerString > 0.0)
        } finally {
            FirebaseAiService.testBackendRef.set(null)
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `incremental changed-files mode detects disk CRC32 modification and skips unmodified files`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val ws = tempFolder.newFolder("ws_incr")
            val translateDir = File(ws, "media/lua/shared/Translate/EN").apply { mkdirs() }
            val uiRel = "media/lua/shared/Translate/EN/UI_EN.txt"
            val tooltipRel = "media/lua/shared/Translate/EN/Tooltip_EN.txt"
            val uiFile = File(translateDir, "UI_EN.txt").apply {
                writeText("UI_EN = {\n    UI_Title = \"Safe Title\",\n}\n", StandardCharsets.UTF_8)
            }
            val tooltipFile = File(translateDir, "Tooltip_EN.txt").apply {
                writeText("Tooltip_EN = {\n    Tooltip_Bag = \"Old Bag\",\n}\n", StandardCharsets.UTF_8)
            }

            val pid = "p_incr"
            db.modProjectDao().upsertProject(
                ModProjectEntity(
                    id = pid,
                    archiveName = "incr.zip",
                    archiveSizeBytes = 200L,
                    fingerprint = "fp_incr",
                    workspaceDirPath = ws.absolutePath,
                    totalFiles = 2,
                    supportedFiles = 2,
                    ignoredFiles = 0,
                    createdAtMillis = 1L,
                    updatedAtMillis = 1L
                )
            )
            db.modFileDao().insertFiles(
                listOf(
                    ModFileEntity(
                        projectId = pid,
                        relativePath = uiRel,
                        kind = FileKind.TRANSLATE.name,
                        sizeBytes = uiFile.length(),
                        crc32 = ZipEngine.computeFileCrc32(uiFile),
                        extractedCount = 1,
                        statusLabel = "جاهز"
                    ),
                    ModFileEntity(
                        projectId = pid,
                        relativePath = tooltipRel,
                        kind = FileKind.TRANSLATE.name,
                        sizeBytes = tooltipFile.length(),
                        crc32 = ZipEngine.computeFileCrc32(tooltipFile),
                        extractedCount = 1,
                        statusLabel = "جاهز"
                    )
                )
            )
            db.translationEntryDao().insertEntries(
                listOf(
                    TranslationEntryEntity(
                        projectId = pid, entryUid = "e1", memoryKey = "$uiRel|UI_Title",
                        filePath = uiRel, kind = FileKind.TRANSLATE.name, format = StringFormat.PLAIN.name,
                        startOffset = 0, endOffset = 10, rawToken = "\"Safe Title\"", sourceText = "Safe Title",
                        status = TranslationStatus.PENDING.name
                    ),
                    TranslationEntryEntity(
                        projectId = pid, entryUid = "e2", memoryKey = "$tooltipRel|Tooltip_Bag",
                        filePath = tooltipRel, kind = FileKind.TRANSLATE.name, format = StringFormat.PLAIN.name,
                        startOffset = 0, endOffset = 7, rawToken = "\"Old Bag\"", sourceText = "Old Bag",
                        status = TranslationStatus.PENDING.name
                    )
                )
            )

            // Modify ONLY Tooltip_EN.txt on disk
            tooltipFile.writeText("Tooltip_EN = {\n    Tooltip_Bag = \"Upgraded Military Backpack\",\n}\n", StandardCharsets.UTF_8)

            val repo = ModTranslatorRepository(context = context, db = db)
            val changed = repo.detectIncrementalChangedFiles(pid)
            assertEquals(setOf(tooltipRel), changed)

            val allEntries = db.translationEntryDao().getEntriesForProject(pid)
            val filtered = repo.filterChangedFilesCandidates(pid, allEntries, onlyChangedFiles = true)
            assertEquals(1, filtered.size)
            assertEquals(tooltipRel, filtered.first().filePath)
            assertEquals("Upgraded Military Backpack", filtered.first().sourceText)
        } finally {
            db.close()
        }
    }

    @Test
    fun `telemetry snapshots emit all 10 real metrics and Workspace + Settings UI reflect model selection & live telemetry`() = runBlocking {
        // Verify live snapshot emission has all telemetry indicators populated
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newFixedThreadPool(8)
        server.createContext("/google") { ex ->
            Thread.sleep(15L)
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.substringAfter("q=").substringBefore("&"), "UTF-8")
            val lines = q.split("\n").map { "مترجم: $it" }.joinToString("\n")
            val json = JSONArray().put(JSONArray().put(JSONArray().put(lines).put(q))).toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google"
                )
            )
            val repo = ModTranslatorRepository(context = context, db = db, apiClient = apiClient)
            val ws = tempFolder.newFolder("ws_telemetry")
            db.modProjectDao().upsertProject(
                ModProjectEntity("p_tel", "tel.zip", 100L, "fp_tel", ws.absolutePath, 1, 1, 0, 1L, 1L)
            )
            val entries = (1..24).map { i ->
                TranslationEntryEntity(
                    projectId = "p_tel",
                    entryUid = "t_$i",
                    memoryKey = "mk_$i",
                    filePath = "UI_EN.txt",
                    kind = FileKind.TRANSLATE.name,
                    format = StringFormat.PLAIN.name,
                    startOffset = 0, endOffset = 10, rawToken = "\"Item $i\"",
                    sourceText = "Survivor Item Number $i",
                    status = TranslationStatus.PENDING.name
                )
            }
            db.translationEntryDao().insertEntries(entries)
            val snapshots = CopyOnWriteArrayList<HighSpeedProgressSnapshot>()
            val summary = repo.translateEntriesHighSpeed(
                projectId = "p_tel",
                candidates = db.translationEntryDao().getEntriesForProject("p_tel"),
                settings = TranslatorSettings(
                    engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                    multiEngineModeName = MultiEngineMode.FAST_PARALLEL.name,
                    enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE.name),
                    batchSize = 6,
                    delayBetweenBatchesMs = 0
                ),
                onProgress = { snapshots.add(it) }
            )

            assertTrue(snapshots.isNotEmpty())
            val finalSnap = snapshots.last()
            assertEquals(24, finalSnap.processedCount)
            assertTrue(finalSnap.avgMsPerString > 0.0)
            assertTrue(finalSnap.successfulRequests >= 1)
            assertEquals(0, finalSnap.failedRequests)
            assertEquals("Google", finalSnap.activeEngineName)
            assertTrue(finalSnap.activeModelName.contains("Google"))
            assertEquals(summary.avgMsPerString, finalSnap.avgMsPerString, 0.5)
        } finally {
            server.stop(0)
            db.close()
        }

        // Compose UI Verification 1: SettingsScreen persists Ollama preset, GeminiModelOption, & incremental toggle
        var savedSettings = TranslatorSettings()
        composeRule.setContent {
            AIModTranslatorTheme {
                SettingsScreen(
                    settings = savedSettings,
                    engineTestResult = null,
                    isTestingEngine = false,
                    onTestEngine = {},
                    onSaveSettings = { savedSettings = it },
                    onResetDefaults = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("engine_chip_OPENAI_COMPATIBLE").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("openai_preset_ollama").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("engine_toggle_GEMINI_AI").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("gemini_model_chip_BALANCED_HYDROGEN").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings_only_changed_files_checkbox").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_settings_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(GeminiModelOption.BALANCED_HYDROGEN.name, savedSettings.geminiModelOption)
        assertTrue(savedSettings.onlyChangedFilesOnBatch)
        assertTrue(savedSettings.openaiEndpoint.contains("11434"))
        assertEquals("qwen2.5:7b", savedSettings.openaiModel)
    }

    @Test
    fun `workspace telemetry panel renders live engine, model, avg ms, and request counters`() {
        val proj = ModProjectEntity(
            id = "p_ui", archiveName = "ui.zip", archiveSizeBytes = 10L, fingerprint = "fp",
            workspaceDirPath = tempFolder.root.absolutePath, totalFiles = 1, supportedFiles = 1,
            ignoredFiles = 0, createdAtMillis = 1L, updatedAtMillis = 1L
        )
        val runState = TranslationRunState(
            isRunning = true,
            totalQueued = 100,
            processedInRun = 60,
            succeededInRun = 55,
            needsReviewInRun = 3,
            failedInRun = 2,
            stringsPerMinute = 1800.0,
            stringsPerSecond = 30.0,
            activeWorkersCount = 4,
            estimatedRemainingSeconds = 2L,
            statusMessage = "ترجمة متوازية نشطة",
            avgMsPerString = 33.3,
            successfulRequests = 5,
            failedRequests = 1,
            activeEngineName = "Gemini AI",
            activeModelName = "gemini-4-hydrogen"
        )
        composeRule.setContent {
            AIModTranslatorTheme {
                TranslationWorkspaceScreen(
                    currentProject = proj,
                    entries = emptyList(),
                    translationRun = runState,
                    settings = TranslatorSettings(),
                    initialFileFilter = null,
                    canUndo = false,
                    canRedo = false,
                    onUndo = {}, onRedo = {}, onUpdateTranslation = { _, _ -> },
                    onApprove = {}, onReject = {}, onSkip = {}, onRetranslateSingle = {},
                    onStartBatchApi = { _, _ -> }, onStopBatchApi = {},
                    onBatchFindReplace = { _, _, _, _, _ -> }, onClearAll = {},
                    onExportCsv = {}, onImportCsv = {}, onExportMemory = {}, onImportMemory = {},
                    onExportSessionBackup = {}, onRestoreSessionBackup = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workspace_telemetry_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("telemetry_engine_model").assertIsDisplayed()
        composeRule.onNodeWithTag("telemetry_counts").assertIsDisplayed()
        composeRule.onNodeWithTag("telemetry_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("telemetry_requests_eta").assertIsDisplayed()
        composeRule.onNodeWithText("المحرك: Gemini AI · النموذج: gemini-4-hydrogen · 4 مسارات").assertIsDisplayed()
    }
}
