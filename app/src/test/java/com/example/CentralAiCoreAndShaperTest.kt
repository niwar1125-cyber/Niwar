package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.CentralAiCore
import com.example.core.ai.SelfDiagnosticEngine
import com.example.core.ai.TextContentCategory
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationEngine
import com.example.core.code.ArabicLuaShaperRepairEngine
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.parsers.LuaParser
import com.example.core.pz.UnifiedMissionState
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.AppDatabase
import com.example.data.local.RepairOutcomeEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.repository.runUnifiedAutonomousMission
import com.example.data.security.SecureConfigStore
import com.example.data.security.TranslatorSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
@Config(sdk = [36])
class CentralAiCoreAndShaperTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "central_ai_shaper_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `alife arabic lua surgical repair fixes non left connecting glyphs while preserving dual join functions require numbers and symbols`() {
        val buggyALife = """
            require("ALifeCore")
            local ALifeArabic = {}

            ALifeArabic.forms = {
                ["ا"] = { iso = "ا", fin = "ـا", init = "ا_خطأ", med = "ـا_خطأ" },
                ["أ"] = { iso = "أ", fin = "ـأ", init = "أ_خطأ", med = "ـأ_خطأ" },
                ["د"] = { "د", "ـد", "د_خطأ", "ـد_خطأ" },
                ["ذ"] = { iso = "ذ", fin = "ـذ", connectsLeft = true },
                ["و"] = { iso = "و", fin = "ـو", rightOnly = false },
                ["ب"] = { iso = "ب", fin = "ـب", init = "بـ", med = "ـبـ" },
            }

            ALifeArabic.nonConnectingAfter = {
                ["ا"] = true,
                ["د"] = true,
                ["و"] = true,
            }

            ALifeArabic.connectsLeft = {
                ["ا"] = true,
                ["ر"] = true,
                ["ب"] = true,
            }

            function ALifeArabic.formatCounter(n)
                return string.format("Score: %s - %d", tostring(n), 1234)
            end

            return ALifeArabic
        """.trimIndent()

        val inspection = ArabicLuaShaperRepairEngine.inspectLuaArabicShaper("media/lua/shared/ALifeArabic.lua", buggyALife)
        assertTrue("Must detect Arabic shaper script", inspection.isArabicShaperScript)
        assertTrue("Must be autoFixable", inspection.autoFixable)
        assertTrue("Must report findings", inspection.findings.isNotEmpty())

        val result = ArabicLuaShaperRepairEngine.repairLuaArabicShaper("media/lua/shared/ALifeArabic.lua", buggyALife)
        assertTrue("Repair must succeed: ${result.summaryAr}", result.fixed)
        assertTrue("Lua syntax must remain valid", LuaParser.validateSyntax(result.afterContent).isSuccess)

        // Check non-left-connecting entries were cleared to nil / false / true
        assertTrue(result.afterContent.contains("""["ا"] = { iso = "ا", fin = "ـا", init = nil, med = nil }"""))
        assertTrue(result.afterContent.contains("""["أ"] = { iso = "أ", fin = "ـأ", init = nil, med = nil }"""))
        assertTrue(result.afterContent.contains("""["د"] = { "د", "ـد", nil, nil }"""))
        assertTrue(result.afterContent.contains("""connectsLeft = false"""))
        assertTrue(result.afterContent.contains("""rightOnly = true"""))

        // Dual-join letter Beh ("ب") MUST keep its initial & medial forms untouched
        assertTrue(result.afterContent.contains("""["ب"] = { iso = "ب", fin = "ـب", init = "بـ", med = "ـبـ" }"""))

        // Missing nonConnectingAfter letters must be added (e.g., ر, ز, ة, ى)
        assertTrue(result.afterContent.contains("""["ر"] = true"""))
        assertTrue(result.afterContent.contains("""["ز"] = true"""))
        assertTrue(result.afterContent.contains("""["ة"] = true"""))

        // connectsLeft lookup table must flip ا & ر to false while keeping ب = true
        val connectsLeftBlock = result.afterContent.substringAfter("ALifeArabic.connectsLeft").substringBefore("function")
        assertTrue(connectsLeftBlock.contains("""["ا"] = false"""))
        assertTrue(connectsLeftBlock.contains("""["ر"] = false"""))
        assertTrue(connectsLeftBlock.contains("""["ب"] = true"""))

        // Unrelated function, require(), numbers, and symbols must remain preserved
        assertTrue(result.afterContent.contains("""require("ALifeCore")"""))
        assertTrue(result.afterContent.contains("""function ALifeArabic.formatCounter(n)"""))
        assertTrue(result.afterContent.contains("""Score: %s - %d"""))
        assertTrue(result.afterContent.contains("1234"))
    }

    @Test
    fun `repair outcome memory excludes previously failed strategy on repeat run`() {
        val ws = File(tempDir, "ws_learning").apply { mkdirs() }
        val relPath = "media/lua/shared/ALifeArabic.lua"
        File(ws, relPath).apply {
            parentFile?.mkdirs()
            writeText(
                """
                ALifeArabic = {
                    ["د"] = { iso = "د", fin = "ـد", init = "x", med = "y" }
                }
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
        }

        val sig = "${CodeIssueType.ARABIC_LUA_SHAPER_BUG.name}:ALifeArabic.lua"
        val pastRegression = RepairOutcomeEntity(
            projectId = "proj_learn",
            filePath = relPath,
            issueSignature = sig,
            strategyName = "SURGICAL_ARABIC_SHAPER_PATCH",
            succeeded = false,
            causedRegression = true,
            rolledBack = true,
            detailAr = "تراجع سابق مسجّل في الاختبار"
        )

        val batch = CentralAiCore.repairWorkspaceFilesWithIsolationAndLearning(
            projectId = "proj_learn",
            workspaceDir = ws,
            relativePaths = listOf(relPath),
            resolvedArabicCode = "AR",
            pastOutcomes = listOf(pastRegression)
        )

        assertTrue("Previously regressive strategy must be skipped by learning", batch.skippedByLearningCount >= 1)
        assertTrue("Isolated failure log should mention auto-skip", batch.isolatedFailureMessages.any { it.contains("تخطي تلقائي") })
    }

    @Test
    fun `self diagnostic engine passes all 8 subsystems including real fault injection rollback and room check`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val report = SelfDiagnosticEngine.runFullSelfDiagnostics(context = context, db = db)
            assertEquals("Expected 8 subsystem checks", 8, report.checks.size)
            assertTrue("Expected overallHealthy=true, failures: ${report.checks.filter { !it.passed }}", report.overallHealthy)
            assertEquals(8, report.passedCount)
            assertEquals(0, report.failedCount)
            assertEquals(100, report.readinessPercent)
            assertTrue("Must disclose game-runtime limitation honestly", report.limitationsNoteAr.contains("Project Zomboid"))
            assertTrue(report.checks.any { it.id == "FAULT_ROLLBACK" && it.passed })
            assertTrue(report.checks.any { it.id == "ALIFE_CODE_REPAIR" && it.passed })
            assertTrue(report.checks.any { it.id == "ZIP_CRC32" && it.passed })
        } finally {
            db.close()
        }
    }

    @Test
    fun `central ai core classifies text categories and chunks long text safely with intact placeholders`() {
        assertEquals(
            TextContentCategory.BUTTON,
            CentralAiCore.classifyTextContent("Save", "media/lua/shared/Translate/EN/UI_EN.txt", "UI_Save_Btn")
        )
        assertEquals(
            TextContentCategory.DIALOGUE,
            CentralAiCore.classifyTextContent("Stay quiet near the barn!", "media/lua/client/dialogues.lua", "npc_talk")
        )
        assertEquals(
            TextContentCategory.ITEM_DESCRIPTION,
            CentralAiCore.classifyTextContent("Military Backpack", "media/scripts/items.txt", "DisplayName")
        )
        assertEquals(
            TextContentCategory.SETTINGS,
            CentralAiCore.classifyTextContent("Zombie Respawn Hours", "media/lua/shared/Translate/EN/Sandbox_EN.txt", "Sandbox_Respawn")
        )

        val longText = buildString {
            repeat(15) { i -> append("Survivor report part $i has [PH_${i % 3}] intact. ") }
        }.trim()
        val chunks = CentralAiCore.chunkLongTextSafely(longText, maxChunkChars = 150)
        assertTrue("Long text should split into multiple chunks", chunks.size >= 3)
        val reconstructed = chunks.joinToString("") { it.first + it.second }
        assertEquals("Reconstructed chunked text must equal source verbatim", longText, reconstructed)
        assertFalse("Placeholders must not break across chunk boundaries", PlaceholderProtector.hasMismatch(longText, reconstructed))
    }

    @Test
    fun `unified mission fixes ALifeArabic lua records room repair outcomes and computes real completion percent`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.removePrefix("q="), "UTF-8")
            val tr = if (q.contains("First Aid")) "إسعافات أولية" else "عنصر نجاة"
            val body = """[[[${JSONObject.quote(tr)},${JSONObject.quote(q)}]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google"
                )
            )
            val repo = ModTranslatorRepository(
                context = context,
                db = db,
                configStore = SecureConfigStore(context),
                apiClient = apiClient
            )

            val zipFile = File(tempDir, "alife_shaper_mod.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                fun put(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(StandardCharsets.UTF_8))
                    zos.closeEntry()
                }
                put("ALifeMod/mod.info", "name=ALife Arabic Test\nid=ALifeMod")
                put(
                    "ALifeMod/media/lua/shared/Translate/EN/UI_EN.txt",
                    "UI_EN = {\n    UI_FirstAid = \"First Aid\",\n}\n"
                )
                put(
                    "ALifeMod/media/lua/shared/ALifeArabic.lua",
                    """
                    require("ALifeBase")
                    local ALifeArabic = {}
                    ALifeArabic.forms = {
                        ["ا"] = { iso = "ا", fin = "ـا", init = "خطأ", med = "خطأ" },
                        ["ر"] = { iso = "ر", fin = "ـر", init = "خطأ", med = "خطأ" },
                    }
                    function ALifeArabic.version() return 2 end
                    return ALifeArabic
                    """.trimIndent()
                )
                put(
                    "ALifeMod/media/lua/client/broken_logic.lua",
                    "function Broken()\n    local t = { a = \"unclosed"
                )
            }

            val project = repo.importZipFileInternal(zipFile, "alife_shaper_mod.zip") {}
            val settings = TranslatorSettings(
                engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE.name),
                multiEngineModeName = MultiEngineMode.FALLBACK_PRIORITY.name,
                pzArabicCodeMode = "AR",
                shapeArabicOnExport = false,
                visualRtlOnExport = false,
                aiMultiPassEnabled = false
            )

            val states = mutableListOf<UnifiedMissionState>()
            val finalState = repo.runUnifiedAutonomousMission(
                projectId = project.id,
                settings = settings,
                onStateUpdate = { states.add(it) }
            )

            // 1. Pipeline completes, while realCompletionPercent accurately reflects failed broken_logic.lua (< 100)
            assertEquals(100, finalState.overallPercent)
            assertTrue("realCompletionPercent must be < 100 when broken_logic.lua failed, got ${finalState.realCompletionPercent}", finalState.realCompletionPercent in 1..99)
            assertTrue("perFileReportSummaryAr should list file details", finalState.perFileReportSummaryAr.isNotBlank())

            // 2. ALifeArabic.lua must be surgically fixed on disk and inside exported ZIP
            val origAlife = File(project.workspaceDirPath, "ALifeMod/media/lua/shared/ALifeArabic.lua").readText(StandardCharsets.UTF_8)
            assertTrue("ALifeArabic.lua on disk must clear Alef init/med to nil", origAlife.contains("init = nil, med = nil"))
            assertTrue("ALifeArabic.lua must keep unrelated function", origAlife.contains("function ALifeArabic.version()"))

            val exportedZip = File(finalState.exportedZipPath!!)
            ZipFile(exportedZip).use { zf ->
                val alifeEntry = zf.getEntry("ALifeMod/media/lua/shared/ALifeArabic.lua")
                assertNotNull("Exported ZIP must contain repaired ALifeArabic.lua", alifeEntry)
                val exportedAlife = zf.getInputStream(alifeEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertTrue(exportedAlife.contains("""["ر"] = { iso = "ر", fin = "ـر", init = nil, med = nil }"""))
            }

            // 3. Room RepairOutcomeEntity ledger must have recorded the repair outcome
            val recordedOutcomes = db.repairOutcomeDao().getForProject(project.id)
            assertTrue("Room RepairOutcomeEntity must persist repair outcome", recordedOutcomes.any {
                it.filePath.contains("ALifeArabic.lua") && it.succeeded
            })
        } finally {
            server.stop(0)
            db.close()
        }
    }

    @Test
    fun `ai orchestrator exposes 14 ordered stages and halts cleanly at stage 1 gate when workspace is missing`() = runBlocking {
        assertEquals(14, com.example.core.ai.AiOrchestrator.TOTAL_STAGES)
        assertEquals(14, com.example.core.ai.AiOrchestrator.orderedStages.size)
        assertEquals((1..14).toList(), com.example.core.ai.AiOrchestrator.orderedStages.map { it.stageNumber })

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ModTranslatorRepository(
                context = context,
                db = db,
                configStore = SecureConfigStore(context)
            )
            val missingZip = File(tempDir, "gate_test.zip")
            ZipOutputStream(FileOutputStream(missingZip)).use { zos ->
                zos.putNextEntry(ZipEntry("GateMod/mod.info"))
                zos.write("name=Gate Mod\nid=GateMod".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            val project = repo.importZipFileInternal(missingZip, "gate_test.zip") {}
            // Corrupt/remove workspace directory to trigger Stage 1 blocking gate
            File(project.workspaceDirPath).deleteRecursively()

            val halted = repo.runUnifiedAutonomousMission(
                projectId = project.id,
                settings = TranslatorSettings()
            )
            assertFalse("Pipeline must NOT mark completed when Stage 1 gate fails", halted.isCompleted)
            assertEquals(1, halted.currentStageNumber)
            assertTrue("failedOpsCount must be >= 1", halted.failedOpsCount >= 1)
            assertTrue("needsInterventionErrors must explain missing workspace", halted.needsInterventionErrors.isNotEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `realistic multi-file pz mod executes all 14 stages preserving binaries and keys while honestly reporting all 9 metrics`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val q = URLDecoder.decode(raw.removePrefix("q="), "UTF-8")
            val tr = when {
                q.contains("Save Game") -> "حفظ اللعبة"
                q.contains("Zombie Respawn") -> "عودة ظهور الزومبي"
                q.contains("Combat Knife") -> "سكين قتال"
                q.contains("Sharp steel blade") -> "نصل فولاذي حاد"
                q.contains("Quiet town") -> "بلدة هادئة"
                q.contains("Stay quiet") -> "ابقَ هادئاً %s"
                q.contains("Medkit") -> "حقيبة إسعاف وضماد"
                else -> "نص مترجم عربي"
            }
            val body = """[[[${JSONObject.quote(tr)},${JSONObject.quote(q)}]]]""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val port = server.address.port
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(
                    googlePrimaryUrl = "http://127.0.0.1:$port/google",
                    googleFallbackUrl = "http://127.0.0.1:$port/google"
                )
            )
            val repo = ModTranslatorRepository(
                context = context,
                db = db,
                configStore = SecureConfigStore(context),
                apiClient = apiClient
            )

            val pngBytes = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52, 0x11, 0x22, 0x33
            )
            val zipFile = File(tempDir, "realistic_pz_mod.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                fun put(name: String, content: ByteArray) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content)
                    zos.closeEntry()
                }
                fun putText(name: String, content: String) = put(name, content.toByteArray(StandardCharsets.UTF_8))

                putText("RealisticMod/mod.info", "name=Realistic Zomboid Pack\nid=RealisticMod\ndescription=Survive the night.")
                putText(
                    "RealisticMod/media/lua/shared/Translate/EN/UI_EN.txt",
                    "UI_EN = {\n    UI_Save_Btn = \"Save Game\",\n}\n"
                )
                putText(
                    "RealisticMod/media/lua/shared/Translate/EN/Sandbox_EN.txt",
                    "Sandbox_EN = {\n    Sandbox_Respawn = \"Zombie Respawn\",\n}\n"
                )
                putText(
                    "RealisticMod/media/scripts/weapons.txt",
                    """
                    module Base {
                        item CombatKnife {
                            DisplayName = Combat Knife,
                            Tooltip = Sharp steel blade,
                            Type = Weapon,
                            Weight = 0.7,
                        }
                    }
                    """.trimIndent()
                )
                putText("RealisticMod/media/maps/Town/description.txt", "Quiet town near the river.")
                putText(
                    "RealisticMod/media/lua/client/dialogues.lua",
                    "local msg = getText(\"Stay quiet %s\", playerName)\n"
                )
                putText(
                    "RealisticMod/media/lua/shared/ALifeArabic.lua",
                    """
                    ALifeArabic = {}
                    ALifeArabic.forms = {
                        ["ا"] = { iso = "ا", fin = "ـا", init = "خطأ", med = "خطأ" },
                        ["ب"] = { iso = "ب", fin = "ـب", init = "بـ", med = "ـبـ" },
                    }
                    return ALifeArabic
                    """.trimIndent()
                )
                putText(
                    "RealisticMod/config.json",
                    "\uFEFF{\n  \"enabled\": true,\n  \"retries\": 3,\n}"
                )
                putText(
                    "RealisticMod/items.xml",
                    "<items><item id=\"Kit&Aid\" title=\"Medkit & Bandage\"/></items>"
                )
                putText(
                    "RealisticMod/media/lua/client/broken_logic.lua",
                    "function Broken()\n    local s = \"unclosed"
                )
                put("RealisticMod/media/textures/icon.png", pngBytes)
            }

            val project = repo.importZipFileInternal(zipFile, "realistic_pz_mod.zip") {}
            val settings = TranslatorSettings(
                engineName = TranslationEngine.GOOGLE_TRANSLATE.name,
                enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE.name),
                multiEngineModeName = MultiEngineMode.FALLBACK_PRIORITY.name,
                pzArabicCodeMode = "AR",
                shapeArabicOnExport = false,
                visualRtlOnExport = false,
                aiMultiPassEnabled = false
            )

            val stagesSeen = mutableListOf<Int>()
            val finalState = repo.runUnifiedAutonomousMission(
                projectId = project.id,
                settings = settings,
                onStateUpdate = { stagesSeen.add(it.currentStageNumber) }
            )

            assertTrue("Mission must complete all 14 stages", finalState.isCompleted)
            assertEquals(14, finalState.totalStages)
            assertEquals(14, finalState.currentStageNumber)
            assertTrue("Stages progressed sequentially", stagesSeen.containsAll(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14)))

            // Honest 9-metric verification
            assertTrue("checkedFilesCount must match imported files", finalState.checkedFilesCount >= 10)
            assertTrue("succeededTranslations must be > 0", finalState.succeededTranslations > 0)
            assertTrue("repairedFilesCount must reflect JSON/XML/ALife repairs", finalState.repairedFilesCount >= 2)
            assertTrue("failedFilesCount must reflect unfixable broken_logic.lua", finalState.failedFilesCount >= 1)
            assertTrue("failedOpsCount must reflect unfixable failure", finalState.failedOpsCount >= 1)
            assertTrue("realCompletionPercent must be strictly < 100 when broken_logic.lua failed", finalState.realCompletionPercent in 1..99)
            assertTrue("remainingStringsCount >= 0", finalState.remainingStringsCount >= 0)
            assertTrue("remainingEnglishCount >= 0", finalState.remainingEnglishCount >= 0)

            // Verify exported ZIP contents: binary PNG preserved identically, JSON/XML repaired, Arabic translations written
            val exportedZip = File(finalState.exportedZipPath!!)
            assertTrue("Exported ZIP must exist", exportedZip.exists() && exportedZip.length() > 0L)
            ZipFile(exportedZip).use { zf ->
                val pngEntry = zf.getEntry("RealisticMod/media/textures/icon.png")
                assertNotNull("Binary PNG must remain in exported ZIP", pngEntry)
                val outBytes = zf.getInputStream(pngEntry).readBytes()
                assertTrue("Binary PNG bytes must be preserved identically", pngBytes.contentEquals(outBytes))

                val uiArEntry = zf.getEntry("RealisticMod/media/lua/shared/Translate/AR/UI_AR.txt")
                    ?: zf.getEntry("RealisticMod/media/lua/shared/Translate/EN/UI_EN.txt")
                assertNotNull("UI translation file must exist", uiArEntry)
                val uiText = zf.getInputStream(uiArEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertTrue("UI translation key must remain intact", uiText.contains("UI_Save_Btn"))
                assertTrue("UI translation must contain Arabic text", uiText.contains("حفظ اللعبة"))

                val jsonEntry = zf.getEntry("RealisticMod/config.json")
                assertNotNull(jsonEntry)
                val jsonText = zf.getInputStream(jsonEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertFalse("BOM must be stripped from repaired JSON", jsonText.startsWith("\uFEFF"))
                // Repaired JSON parses cleanly with org.json.JSONObject
                val parsedJson = JSONObject(jsonText)
                assertEquals(true, parsedJson.getBoolean("enabled"))

                val xmlEntry = zf.getEntry("RealisticMod/items.xml")
                assertNotNull(xmlEntry)
                val xmlText = zf.getInputStream(xmlEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                assertTrue("XML unescaped ampersand must be fixed", xmlText.contains("Kit&amp;Aid"))
                assertTrue("Repaired XML must parse validly", com.example.core.parsers.XmlModParser.validateSyntax(xmlText).isSuccess)
            }
        } finally {
            server.stop(0)
            db.close()
        }
    }
}
