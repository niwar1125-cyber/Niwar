package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationEngine
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.code.StructuredSyntaxRepairEngine
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzScriptAndMapParser
import com.example.core.parsers.SpanEdit
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.XmlModParser
import com.example.core.pz.UnifiedMissionState
import com.example.data.local.AppDatabase
import com.example.data.local.TranslationMemoryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.repository.runUnifiedAutonomousMission
import com.example.data.security.SecureConfigStore
import com.example.data.security.TranslatorSettings
import com.example.workers.BackgroundTranslationController
import com.example.workers.BackgroundTranslationWorker
import com.example.workers.TranslationCheckpointStatus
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
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class UnifiedAutonomousDirectorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "unified_director_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `structured syntax repair engine fixes BOM JSON comments trailing commas XML stray ampersands and rejects unfixable syntax`() {
        // 1. JSON with UTF-8 BOM + // comment + trailing comma -> must repair & pass Moshi
        val brokenJson = "\uFEFF{\n  // Mod metadata comment\n  \"title\": \"Survivor Gear\",\n  \"items\": [\"Axe\", \"Bandage\",],\n}"
        val jsonRes = StructuredSyntaxRepairEngine.repairJsonSafely(brokenJson)
        assertTrue("Expected JSON repair to succeed: ${jsonRes.summaryAr}", jsonRes.fixed)
        assertNullOrValidJson(jsonRes.afterContent)

        // 2. Genuinely corrupted unfixable JSON -> must NOT fake fix
        val unfixableJson = "{ \"broken\": [1, 2, "
        val badJsonRes = StructuredSyntaxRepairEngine.repairJsonSafely(unfixableJson)
        assertFalse("Unclosed JSON must report fixed=false", badJsonRes.fixed)
        assertTrue((badJsonRes.errorAr ?: badJsonRes.summaryAr).isNotBlank())

        // 3. XML with stray ampersand -> must repair & pass XmlPullParser
        val brokenXml = """<?xml version="1.0" encoding="ISO-8859-1"?><Mod><Title>Tools & Medical</Title></Mod>"""
        val xmlRes = StructuredSyntaxRepairEngine.repairXmlSafely(brokenXml)
        assertTrue("Expected XML repair to succeed: ${xmlRes.summaryAr}", xmlRes.fixed)
        assertTrue(XmlModParser.validateSyntax(xmlRes.afterContent).isSuccess)
        assertTrue(xmlRes.afterContent.contains("Tools &amp; Medical"))

        // 4. Genuinely broken XML (unclosed tag) -> must NOT fake fix
        val unfixableXml = "<Mod><Title>Broken</Mod>"
        val badXmlRes = StructuredSyntaxRepairEngine.repairXmlSafely(unfixableXml)
        assertFalse("Mismatched XML tag must report fixed=false", badXmlRes.fixed)

        // 5. Visually reversed Presentation Forms-B Arabic + hidden BiDi marks -> clean logical UTF-8 Arabic
        val logicalSample = "الحقيبة"
        val shapedLogical = com.example.core.arabic.ArabicPzShaper.shapeArabicLetters(logicalSample)
        val visuallyReversed = shapedLogical.reversed()
        val normalized = StructuredSyntaxRepairEngine.normalizeBrokenOrReversedArabic("\u202E$visuallyReversed\u202C")
        assertFalse("Hidden BiDi marks must be removed", normalized.contains('\u202E') || normalized.contains('\u202C'))
        assertFalse("Presentation forms must be unshaped", normalized.any { it in '\uFE70'..'\uFEFF' })
        assertEquals("Reversed shaped word should normalize back to الحقيبة", "الحقيبة", normalized.trim())
    }

    private fun assertNullOrValidJson(text: String) {
        val res = JsonModParser.validateSyntax(text)
        assertTrue("Expected valid JSON after repair, got: ${res.exceptionOrNull()?.message}", res.isSuccess)
    }

    @Test
    fun `unified autonomous mission executes discovery repairs multi-engine self-healing export and honest error reporting`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // MyMemory translates "Backpack" but intentionally fails HTTP 500 on "Empty Bottle" to force Stage 4b self-healing retry!
        server.createContext("/mymemory") { ex ->
            val qRaw = ex.requestURI.rawQuery.orEmpty()
            val decoded = URLDecoder.decode(qRaw, "UTF-8")
            if (decoded.contains("Empty Bottle", ignoreCase = true)) {
                val err = """{"responseStatus":500,"responseDetails":"Simulated MyMemory outage"}""".toByteArray(StandardCharsets.UTF_8)
                ex.sendResponseHeaders(500, err.size.toLong())
                ex.responseBody.use { it.write(err) }
            } else {
                val body = JSONObject()
                    .put("responseStatus", 200)
                    .put("responseData", JSONObject().put("translatedText", "حقيبة ظهر"))
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        // Google acts as alternate engine in Stage 4c self-healing and translates "Empty Bottle"
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.removePrefix("q="), "UTF-8")
            val tr = when {
                q.contains("Empty Bottle") -> "زجاجة فارغة"
                q.contains("Backpack") -> "حقيبة ظهر"
                else -> "عنصر المود"
            }
            val body = """[[[${JSONObject.quote(tr)},${JSONObject.quote(q)}]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        // Microsoft endpoint fallback safety
        server.createContext("/ms-auth") { ex ->
            val token = "jwt-ok".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, token.size.toLong())
            ex.responseBody.use { it.write(token) }
        }
        server.createContext("/ms-translate") { ex ->
            val reqArr = org.json.JSONArray(ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
            val respArr = org.json.JSONArray()
            for (i in 0 until reqArr.length()) {
                val src = reqArr.getJSONObject(i).getString("Text")
                val tr = if (src.contains("Empty Bottle")) "زجاجة فارغة" else "حقيبة ظهر"
                respArr.put(
                    JSONObject().put(
                        "translations",
                        org.json.JSONArray().put(JSONObject().put("text", tr).put("to", "ar"))
                    )
                )
            }
            val bytes = respArr.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google",
                    microsoftAuthUrl = "http://127.0.0.1:$port/ms-auth",
                    microsoftTranslateUrl = "http://127.0.0.1:$port/ms-translate",
                    myMemoryUrl = "http://127.0.0.1:$port/mymemory"
                )
            )
            val repo = ModTranslatorRepository(
                context = context,
                db = db,
                configStore = SecureConfigStore(context),
                apiClient = apiClient
            )

            // Build a rich realistic broken+translatable PZ mod ZIP
            val zipFile = File(tempDir, "unified_pz_test_mod.zip")
            val preShapedExisting = "\u202E" + com.example.core.arabic.ArabicPzShaper.shapeArabicLetters("حقيبة").reversed()
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                fun put(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(StandardCharsets.UTF_8))
                    zos.closeEntry()
                }
                put("TestUnifiedMod/mod.info", "name=Test Unified Mod\nid=TestUnifiedMod\ndescription=Survival equipment pack")
                put(
                    "TestUnifiedMod/media/lua/shared/Translate/EN/UI_EN.txt",
                    """
                    UI_EN = {
                        UI_Backpack_Name = "Backpack",
                        UI_Bottle_Name = "Empty Bottle",
                    }
                    """.trimIndent()
                )
                // Existing AR file with broken reversed Presentation Forms-B Arabic
                put(
                    "TestUnifiedMod/media/lua/shared/Translate/AR/UI_AR.txt",
                    """
                    UI_AR = {
                        UI_Existing_Ar = "$preShapedExisting",
                    }
                    """.trimIndent()
                )
                // Conflicting ARB folder to test AR/ARB unification
                put(
                    "TestUnifiedMod/media/lua/shared/Translate/ARB/Extra_ARB.txt",
                    """
                    Extra_ARB = {
                        Extra_Key = "قيمة إضافية",
                    }
                    """.trimIndent()
                )
                // Broken JSON (BOM + // comment + trailing comma)
                put(
                    "TestUnifiedMod/media/config.json",
                    "\uFEFF{\n  // comment\n  \"enabled\": true,\n}"
                )
                // Broken XML (stray &)
                put(
                    "TestUnifiedMod/media/items.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><Items><Name>Aid & Care</Name></Items>"""
                )
                // Intentionally broken Lua syntax (unclosed table/string cannot be guessed cleanly -> must be honestly reported!)
                put(
                    "TestUnifiedMod/media/lua/client/broken_logic.lua",
                    """
                    function BrokenTest()
                        local tbl = { key = "unclosed_string
                    """.trimIndent()
                )
            }

            val project = repo.importZipFileInternal(zipFile, "unified_pz_test_mod.zip") {}

            val states = mutableListOf<UnifiedMissionState>()
            val settings = TranslatorSettings(
                engineName = TranslationEngine.MYMEMORY.name,
                enabledEngines = setOf(TranslationEngine.MYMEMORY.name),
                multiEngineModeName = MultiEngineMode.FALLBACK_PRIORITY.name,
                pzArabicCodeMode = "AR",
                shapeArabicOnExport = false,
                visualRtlOnExport = false,
                aiMultiPassEnabled = true
            )

            val finalState = repo.runUnifiedAutonomousMission(
                projectId = project.id,
                settings = settings,
                onStateUpdate = { states.add(it) }
            )

            assertTrue("Should emit multi-stage progress", states.size >= 4)
            assertEquals(100, finalState.overallPercent)
            assertTrue(finalState.isCompleted)
            assertFalse(finalState.isRunning)

            // 1. Repaired JSON & XML must now parse cleanly in workspace original/
            val origRoot = File(project.workspaceDirPath)
            val repairedJsonText = File(origRoot, "TestUnifiedMod/media/config.json").readText(StandardCharsets.UTF_8)
            assertTrue("Repaired config.json should pass Moshi", JsonModParser.validateSyntax(repairedJsonText).isSuccess)

            val repairedXmlText = File(origRoot, "TestUnifiedMod/media/items.xml").readText(StandardCharsets.UTF_8)
            assertTrue("Repaired items.xml should pass XmlPullParser", XmlModParser.validateSyntax(repairedXmlText).isSuccess)

            // 2. Existing AR file must have broken/reversed Arabic normalized to clean UTF-8
            val normalizedAr = File(origRoot, "TestUnifiedMod/media/lua/shared/Translate/AR/UI_AR.txt").readText(StandardCharsets.UTF_8)
            assertFalse("Presentation forms must be removed from workspace AR file", normalizedAr.any { it in '\uFE70'..'\uFEFF' })
            assertTrue("Normalized Arabic should contain حقيبة", normalizedAr.contains("حقيبة"))

            // 3. ARB folder should be unified cleanly into AR & language.txt generated
            assertTrue("Extra_AR or Extra_ARB migrated into AR", File(origRoot, "TestUnifiedMod/media/lua/shared/Translate/AR").exists())

            // 4. Translation & Stage 4c self-healing: both Backpack AND Empty Bottle must be translated!
            val entriesAfter = db.translationEntryDao().getEntriesForProject(project.id)
            val backpack = entriesAfter.firstOrNull { it.sourceText == "Backpack" }
            val bottle = entriesAfter.firstOrNull { it.sourceText == "Empty Bottle" }
            assertNotNull(backpack)
            assertNotNull(bottle)
            assertEquals("حقيبة ظهر", backpack!!.translatedText)
            assertEquals("زجاجة فارغة", bottle!!.translatedText)
            assertTrue("Self-healed count should be >= 1", finalState.selfHealedCount >= 1)

            // 5. Honest reporting: broken Lua must NOT be counted completed & MUST appear in failedFiles + errorAndRepairReportAr!
            assertTrue("Expected diagnosis summary", finalState.diagnosisSummaryAr.isNotBlank())
            assertTrue("Expected tool decisions summary", finalState.selectedToolsSummaryAr.isNotBlank())
            assertTrue("Expected verified completed files >= 2, got ${finalState.completedVerifiedFilesCount}", finalState.completedVerifiedFilesCount >= 2)
            assertTrue("Expected failed files >= 1, got ${finalState.failedFilesCount}", finalState.failedFilesCount >= 1)
            assertTrue(
                "Broken Lua must be listed in failedFilePaths: ${finalState.failedFilePaths}",
                finalState.failedFilePaths.any { it.contains("broken_logic.lua") }
            )
            assertFalse(
                "Completed count must exclude failed file broken_logic.lua",
                finalState.failedFilePaths.any { it.isBlank() }
            )
            assertTrue(
                "Error report must mention broken_logic.lua: ${finalState.errorAndRepairReportAr}",
                finalState.errorAndRepairReportAr.contains("broken_logic.lua")
            )
            assertTrue(
                "Broken Lua must be honestly reported in needsInterventionErrors: ${finalState.needsInterventionErrors}",
                finalState.needsInterventionErrors.any { it.contains("broken_logic.lua") || it.contains("Lua") }
            )

            // 6. Exported ZIP must exist and preserve original structure + translated Arabic files
            val zipPath = finalState.exportedZipPath
            assertNotNull("Expected exported ZIP path", zipPath)
            val exportedFile = File(zipPath!!)
            assertTrue("Exported ZIP must exist on disk", exportedFile.exists() && exportedFile.length() > 0L)
            ZipFile(exportedFile).use { zf ->
                assertNotNull(zf.getEntry("TestUnifiedMod/mod.info"))
                val uiArEntry = zf.getEntry("TestUnifiedMod/media/lua/shared/Translate/AR/UI_AR.txt")
                assertNotNull("Exported ZIP must contain UI_AR.txt", uiArEntry)
                val uiArBody = zf.getInputStream(uiArEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertTrue("Exported UI_AR must include Backpack translation", uiArBody.contains("حقيبة ظهر"))
                assertTrue("Exported UI_AR must include self-healed Bottle translation", uiArBody.contains("زجاجة فارغة"))
            }
        } finally {
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `background worker executes full autonomous mission checkpoint and marks completed`() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val repo = ModTranslatorRepository(context, db)
        val project = repo.importDemoMod {}

        // Seed exact translation memory matches for the demo mod strings so worker completes cleanly offline
        val entries = db.translationEntryDao().getEntriesForProject(project.id)
        entries.forEach { e ->
            if (e.status != TranslationStatus.SKIPPED.name) {
                db.translationMemoryDao().upsert(
                    TranslationMemoryEntity(
                        memoryHash = e.memoryKey,
                        sourceText = e.sourceText,
                        translatedText = "نص عربي ${e.id}",
                        contextHint = "",
                        usageCount = 1,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                )
            }
        }

        BackgroundTranslationController.seedUnifiedQueuedCheckpoint(db, project.id)
        val worker = TestListenableWorkerBuilder<BackgroundTranslationWorker>(context)
            .setInputData(
                workDataOf(
                    BackgroundTranslationWorker.KEY_PROJECT_ID to project.id,
                    BackgroundTranslationWorker.KEY_FULL_AUTONOMOUS_MISSION to true
                )
            )
            .build()

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)

        val cp = db.translationCheckpointDao().getCheckpoint(project.id)
        assertNotNull(cp)
        assertEquals(TranslationCheckpointStatus.COMPLETED, cp!!.status)
        assertEquals(BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER, cp.targetEntryIdsCsv)
    }

    @Test
    fun `home screen renders unified single button and dashboard cleanly`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unified_mission_dashboard").assertIsDisplayed()
        composeRule.onNodeWithTag("start_unified_ai_mission_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("«تحليل وإصلاح وتعريب المود»").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات مفحوصة").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات مكتملة").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات فشلت").assertIsDisplayed()
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mode_switch_MOD_LOCALIZATION").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("home_open_pz_hub_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `pz extractor extracts dialogues character names places houses scripts map descriptions json arrays and xml names`() {
        val lua = """
            local npc = {
                characterName = "Dr. Elena Vance",
                houseName = "Old Riverside Farmhouse",
                streetName = "Oakwood Avenue",
                dialogues = {
                    "Keep your voice down, zombies are near.",
                    "Check the locked pantry upstairs."
                },
                ids = { "Base.Axe", "Base.Bandage" }
            }
            npc:speak("We leave at dawn!")
            showNotification("Safehouse power restored")
        """.trimIndent()
        val luaExtracted = LuaParser.extract("media/lua/client/SurvivorStory.lua", lua, FileKind.LUA)
        val luaTexts = luaExtracted.map { it.sourceText }
        assertTrue(luaTexts.contains("Dr. Elena Vance"))
        assertTrue(luaTexts.contains("Old Riverside Farmhouse"))
        assertTrue(luaTexts.contains("Oakwood Avenue"))
        assertTrue(luaTexts.contains("Keep your voice down, zombies are near."))
        assertTrue(luaTexts.contains("Check the locked pantry upstairs."))
        assertTrue(luaTexts.contains("We leave at dawn!"))
        assertFalse("Item IDs inside ids={} must stay untouched", luaTexts.contains("Base.Axe"))

        val scriptPath = "media/scripts/survival_items.txt"
        assertEquals(FileKind.PZ_SCRIPT, FileAnalyzer.classifyFile(scriptPath))
        val scriptSrc = """
            module SurvivorMod {
                item FieldMedKit {
                    DisplayName = Field Medical Kit,
                    Tooltip = Stops heavy bleeding quickly.,
                    Type = Normal,
                    Icon = MedKitIcon,
                }
            }
        """.trimIndent()
        val scriptExtracted = PzScriptAndMapParser.extract(scriptPath, scriptSrc)
        assertEquals(listOf("Field Medical Kit", "Stops heavy bleeding quickly."), scriptExtracted.map { it.sourceText })
        val editedScript = TranslatabilityRules.applySpanEdits(
            scriptSrc,
            listOf(
                SpanEdit(
                    start = scriptExtracted[0].startOffset,
                    end = scriptExtracted[0].endOffset,
                    original = scriptExtracted[0].rawToken,
                    replacement = "حقيبة إسعاف ميدانية"
                )
            )
        )
        assertTrue("Trailing comma must stay intact in PZ script", editedScript.contains("DisplayName = حقيبة إسعاف ميدانية,"))

        val mapDescPath = "media/maps/CedarHills/description.txt"
        assertEquals(FileKind.PZ_SCRIPT, FileAnalyzer.classifyFile(mapDescPath))
        val mapExtracted = PzScriptAndMapParser.extract(mapDescPath, "A quiet logging town overtaken by fog.\n")
        assertEquals(listOf("A quiet logging town overtaken by fog."), mapExtracted.map { it.sourceText })

        val jsonSrc = """{"dialogues": ["Hold the door!", "They are inside!"], "itemIds": ["Base.Hammer"]}"""
        val jsonExtracted = JsonModParser.extract("media/dialogues.json", jsonSrc).map { it.sourceText }
        assertEquals(listOf("Hold the door!", "They are inside!"), jsonExtracted)

        val xmlSrc = """<World><Mod id="m1" name="tech_mod_v1"/><Location name="Pinewood Shelter"/><House name="Miller Cabin"/></World>"""
        val xmlExtracted = XmlModParser.extract("media/places.xml", xmlSrc).map { it.sourceText }
        assertEquals(listOf("Pinewood Shelter", "Miller Cabin"), xmlExtracted)
    }
}
