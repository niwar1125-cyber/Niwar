package com.example

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.api.EngineConfig
import com.example.core.api.EngineEndpointOverrides
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PoModParser
import com.example.core.parsers.PropertiesModParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.StringFormat
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.YamlModParser
import com.example.core.universal.EngineStageId
import com.example.core.universal.InGameLocalizationValidator
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.StressTestingEngine
import com.example.core.universal.UniversalLocalizationOrchestrator
import com.example.core.zip.ExportOptions
import com.example.core.zip.ZipEngine
import com.example.data.local.AppDatabase
import com.example.data.local.TranslationMemoryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.ui.screens.UniversalOrchestratorTabContent
import com.example.ui.theme.AIModTranslatorTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile as CommonsZipFile
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
class UniversalLocalizationEnginesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `yaml, po, and properties parsers extract, replace spans, and validate cleanly`() {
        val yamlSrc = """
            # Campfire YAML strings
            ui:
              title: "Survival Menu"
              action: "Craft %1${'$'}s"
        """.trimIndent()
        val yamlItems = YamlModParser.extract("loc/ui.yml", yamlSrc)
        assertEquals(2, yamlItems.size)
        assertEquals("Survival Menu", yamlItems[0].sourceText)
        assertEquals("Craft %1\$s", yamlItems[1].sourceText)

        val yamlEdited = TranslatabilityRules.applySpanEdits(
            yamlSrc,
            listOf(
                com.example.core.parsers.SpanEdit(
                    yamlItems[0].startOffset,
                    yamlItems[0].endOffset,
                    yamlItems[0].rawToken,
                    TranslatabilityRules.encodeTranslation(StringFormat.YAML_QUOTED, "قائمة البقاء", '"')
                )
            )
        )
        assertTrue(yamlEdited.contains("\"قائمة البقاء\""))
        assertTrue(YamlModParser.validateSyntax(yamlEdited).isSuccess)

        val poSrc = """
            msgctxt "Inventory"
            msgid "Heavy Backpack"
            msgstr ""

            msgid "Open Door"
            msgstr ""
        """.trimIndent()
        val poItems = PoModParser.extract("loc/ar.po", poSrc)
        assertEquals(2, poItems.size)
        assertEquals("Heavy Backpack", poItems[0].sourceText)
        assertEquals("Inventory", poItems[0].keyName)

        val poEdited = TranslatabilityRules.applySpanEdits(
            poSrc,
            listOf(
                com.example.core.parsers.SpanEdit(
                    poItems[0].startOffset,
                    poItems[0].endOffset,
                    poItems[0].rawToken,
                    TranslatabilityRules.encodeTranslation(StringFormat.PO_QUOTED, "حقيبة ثقيلة", '"')
                )
            )
        )
        assertTrue(poEdited.contains("msgstr \"حقيبة ثقيلة\""))
        assertTrue(PoModParser.validateSyntax(poEdited).isSuccess)

        val propsSrc = "ui.title=Storage Locker\\nLine2\nui.unicode=\\u0048\\u0069 Survivor\n"
        val propsItems = PropertiesModParser.extract("loc/ui.properties", propsSrc)
        assertEquals(2, propsItems.size)
        assertEquals("Storage Locker\nLine2", propsItems[0].sourceText)
        assertEquals("Hi Survivor", propsItems[1].sourceText)
    }

    @Test
    fun `stress testing engine runs genuine multi-parser and ICU BiDi benchmark`() {
        val (res, rec) = StressTestingEngine.runBenchmark(iterations = 25)
        assertTrue(res.allValidationsPassed)
        assertEquals(6, res.parsersTestedCount)
        assertTrue(res.stringsProcessed >= 25 * 10)
        assertTrue(res.elapsedMs >= 1L)
        assertTrue(res.stringsPerSecond > 0.0)
        assertEquals(EngineStageId.STRESS_TESTING, rec.engineId)
    }

    @Test
    fun `end to end multi-format mod localization via Commons Compress, Universal Orchestrator, HTTP MT, validation and re-pack`() = runBlocking {
        // 1. Build a rich real multi-format mod ZIP using Apache Commons Compress
        val inputZip = tempFolder.newFile("UniversalTestMod.zip")
        val luaCode = """
            require("ISUI/ISPanel")
            local LockerMod = {}
            function LockerMod.openUI(player)
                local title = getText("UI_Locker_Title")
                local hint = getText("UI_Locker_Capacity", 5)
                print(title .. " - " .. hint)
            end
            Events.OnGameStart.Add(LockerMod.openUI)
            return LockerMod
        """.trimIndent()
        val enTxt = """
            UI_EN = {
                UI_Locker_Title = "Tactical Storage Locker",
                UI_Locker_Capacity = "Max capacity: %1${'$'}d kg",
                UI_Locker_Cached = "Bandage",
            }
        """.trimIndent()
        val jsonContent = """{"panel": {"header": "Medical Supplies", "close": "Close Window"}}"""
        val xmlContent = """<resources><string name="desc">Emergency survival kit</string></resources>"""
        val yamlContent = "messages:\n  ready: \"Generator is running\"\n"
        val poContent = "msgid \"Refuel Generator\"\nmsgstr \"\"\n"
        val propsContent = "mod.label=Safe House Gear\n"
        val fntContent = "info face=\"TestFont\" size=16\nchar id=1575 x=0 y=0 width=8 height=12\n"
        // Valid 1x1 PNG binary
        val pngBytes = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
            Base64.DEFAULT
        )

        ZipArchiveOutputStream(inputZip).use { zos ->
            zos.encoding = StandardCharsets.UTF_8.name()
            zos.setUseLanguageEncodingFlag(true)
            zos.setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.ALWAYS)
            @Suppress("UNCHECKED_CAST")
            val archiveOut = zos as ArchiveOutputStream<ArchiveEntry>

            fun addTextEntry(path: String, text: String) {
                val entry = ZipArchiveEntry(path)
                val bytes = text.toByteArray(StandardCharsets.UTF_8)
                entry.size = bytes.size.toLong()
                archiveOut.putArchiveEntry(entry)
                zos.write(bytes)
                zos.closeArchiveEntry()
            }

            addTextEntry("mod.info", "name=Universal Locker Mod\nid=UniversalLockerMod\nrequire=BaseModHelper\n")
            addTextEntry("media/lua/client/LockerClient.lua", luaCode)
            addTextEntry("media/lua/shared/Translate/EN/UI_EN.txt", enTxt)
            addTextEntry("media/localization/ui.json", jsonContent)
            addTextEntry("media/localization/strings.xml", xmlContent)
            addTextEntry("media/localization/hints.yml", yamlContent)
            addTextEntry("media/localization/extra.po", poContent)
            addTextEntry("media/localization/bundle.properties", propsContent)
            addTextEntry("media/fonts/ArabicReady.fnt", fntContent)

            val imgEntry = ZipArchiveEntry("media/textures/locker_icon.png")
            imgEntry.size = pngBytes.size.toLong()
            archiveOut.putArchiveEntry(imgEntry)
            zos.write(pngBytes)
            zos.closeArchiveEntry()
        }

        // 2. Import mod via ModTranslatorRepository
        val repo = ModTranslatorRepository(context, db)
        val tempExtractDir = tempFolder.newFolder("work")
        val extractedRes = ZipEngine.extractArchive(inputZip, inputZip.name, tempExtractDir) { _, _, _ -> }
        assertEquals(10, extractedRes.entries.size)
        assertTrue(File(tempExtractDir, "media/localization/hints.yml").exists())
        assertTrue(File(tempExtractDir, "media/localization/extra.po").exists())

        val project = repo.importZipFileInternal(inputZip, "UniversalTestMod.zip") { }
        val entries = db.translationEntryDao().getEntriesForProject(project.id)
        assertTrue("Expected multi-format extracted entries", entries.size >= 8)
        assertTrue(entries.any { it.kind == FileKind.YAML.name })
        assertTrue(entries.any { it.kind == FileKind.PO.name })
        assertTrue(entries.any { it.kind == FileKind.PROPERTIES.name })
        assertTrue(entries.any { it.kind == FileKind.JSON.name })
        assertTrue(entries.any { it.kind == FileKind.XML.name })
        assertTrue(entries.any { it.kind == FileKind.TRANSLATE.name })

        // 3. Seed offline TranslationMemory for "Bandage" & test Adaptive Offline Preparation
        db.translationMemoryDao().upsert(
            TranslationMemoryEntity(
                memoryHash = ModTranslatorRepository.hashSource("Bandage"),
                sourceText = "Bandage",
                translatedText = "ضمادة"
            )
        )
        val (prefilledCount, preReport) = repo.runAdaptiveOfflinePreparation(
            projectId = project.id,
            mode = LocalizationPipelineMode.FULL_ARABIC_MODE,
            arabicCodeMode = PzArabicCodeMode.FORCE_AR
        )
        assertTrue(prefilledCount >= 1)
        assertTrue(preReport.records.size >= 24)
        assertTrue(preReport.busMessages.size >= 15)
        assertTrue(preReport.records.any { it.engineId == EngineStageId.OCR_ASSET_INSPECTOR && it.metrics["arabicFnt"] == "true" })
        assertTrue(preReport.records.any { it.engineId == EngineStageId.MOD_DEPENDENCY_RESOLVER && it.metrics["modDeps"] == "1" })

        // 4. Translate all remaining pending entries through real HTTP MockServer (Google GTX client)
        val translationDict = mapOf(
            "Universal Locker Mod" to "مود الخزانة الشامل",
            "Tactical Storage Locker" to "خزانة تخزين تكتيكية",
            "Max capacity: %1\$d kg" to "السعة القصوى: %1\$d كجم",
            "Medical Supplies" to "إمدادات طبية",
            "Close Window" to "إغلاق النافذة",
            "Emergency survival kit" to "حقيبة نجاة طارئة",
            "Generator is running" to "المولد الكهربائي يعمل",
            "Refuel Generator" to "تزويد المولد بالوقود",
            "Safe House Gear" to "معدات المنزل الآمن"
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/google") { ex ->
            val raw = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val qParam = raw.split('&').firstOrNull { it.startsWith("q=") }?.substringAfter("q=").orEmpty()
            val decodedQ = URLDecoder.decode(qParam, "UTF-8")
            val sep = "[[91820]]"
            val parts = decodedQ.split(sep)
            val translatedText = parts.joinToString("\n$sep\n") { segment ->
                val t = segment.trim()
                val replacedPh = t.replace(Regex("""\[\[?PH_\d+\]?]""")) { m -> m.value }
                translationDict[t] ?: when {
                    t.startsWith("Max capacity:") -> "السعة القصوى: ${Regex("""\[\[?PH_\d+\]?]""").find(replacedPh)?.value ?: "%1\$d"} كجم"
                    else -> "ترجمة عربية: $t"
                }
            }
            val outer = JSONArray().put(JSONArray().put(JSONArray().put(translatedText).put(decodedQ)))
            val body = outer.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val apiClient = TranslationApiClient(
                endpointOverrides = EngineEndpointOverrides(googlePrimaryUrl = "$baseUrl/google")
            )
            val pending = db.translationEntryDao().getEntriesForProject(project.id)
                .filter { it.translatedText.isBlank() }
            assertTrue(pending.isNotEmpty())

            val outcome = apiClient.translateBatchWithRetry(
                batch = pending.map { TranslationBatchItem(it.id, it.entryUid, it.filePath, it.sourceText) },
                timeoutSeconds = 10,
                maxRetries = 1,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.GOOGLE_TRANSLATE,
                    multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
                    enabledEngines = setOf(TranslationEngine.GOOGLE_TRANSLATE)
                )
            )
            assertTrue("Expected no failures, got error=${outcome.errorMessage}", outcome.failedIds.isEmpty())
            for ((id, arText) in outcome.accepted) {
                repo.updateManualTranslation(id, arText, TranslationStatus.AUTO_TRANSLATED, TranslationEngine.GOOGLE_TRANSLATE.name)
            }
        } finally {
            server.stop(0)
        }

        // 5. Re-run Universal Orchestrator + In-Game Validator after full localization
        val finalReport = repo.runUniversalOrchestrator(
            projectId = project.id,
            mode = LocalizationPipelineMode.FULL_ARABIC_MODE,
            arabicCodeMode = PzArabicCodeMode.FORCE_AR,
            runStressTest = true
        )
        assertTrue(finalReport.overallSuccess)
        assertTrue(finalReport.validationReport.readyForGameLaunch)
        assertEquals(emptyList<String>(), finalReport.validationReport.syntaxFailedFiles)

        // 6. Export localized _AR.zip & verify everything using Apache Commons Compress ZipFile
        val exportReport = repo.exportProjectZip(
            projectId = project.id,
            options = ExportOptions(
                allowPartial = false,
                createArabicFolder = true,
                arabicCodeMode = PzArabicCodeMode.FORCE_AR,
                generateLanguageTxt = true
            )
        )
        assertTrue(exportReport.zipIntegrityVerified)
        assertTrue(exportReport.outputZipFile.exists())

        @Suppress("DEPRECATION")
        CommonsZipFile(exportReport.outputZipFile, StandardCharsets.UTF_8.name(), true).use { zf ->
            val arTxtEntry = zf.getEntry("media/lua/shared/Translate/AR/UI_AR.txt")
            val langTxtEntry = zf.getEntry("media/lua/shared/Translate/AR/language.txt")
            val ymlEntry = zf.getEntry("media/localization/hints.yml")
            val poEntry = zf.getEntry("media/localization/extra.po")
            val propEntry = zf.getEntry("media/localization/bundle.properties")
            val jsonEntry = zf.getEntry("media/localization/ui.json")
            val xmlEntry = zf.getEntry("media/localization/strings.xml")
            val luaEntry = zf.getEntry("media/lua/client/LockerClient.lua")

            assertNotNull(arTxtEntry)
            assertNotNull(langTxtEntry)
            assertNotNull(ymlEntry)
            assertNotNull(poEntry)
            assertNotNull(propEntry)
            assertNotNull(jsonEntry)
            assertNotNull(xmlEntry)
            assertNotNull(luaEntry)

            val arTxt = zf.getInputStream(arTxtEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(arTxt.contains("UI_AR = {"))
            assertTrue(arTxt.contains("خزانة تخزين تكتيكية"))
            assertTrue(arTxt.contains("%1\$d"))
            assertTrue(arTxt.contains("ضمادة"))
            assertFalse(arTxt.contains("???"))

            val langTxt = zf.getInputStream(langTxtEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(langTxt.contains("text = Arabic"))
            assertTrue(langTxt.contains("charset = UTF-8"))

            val ymlOut = zf.getInputStream(ymlEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(ymlOut.contains("المولد الكهربائي يعمل"))
            assertTrue(YamlModParser.validateSyntax(ymlOut).isSuccess)

            val poOut = zf.getInputStream(poEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(poOut.contains("msgstr \"تزويد المولد بالوقود\""))
            assertTrue(PoModParser.validateSyntax(poOut).isSuccess)

            val propOut = zf.getInputStream(propEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(propOut.contains("معدات المنزل الآمن"))

            val jsonOut = zf.getInputStream(jsonEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(jsonOut.contains("إمدادات طبية"))
            assertTrue(FileAnalyzer.validateTextContent("media/localization/ui.json", jsonOut.toByteArray()).isSuccess)

            val xmlOut = zf.getInputStream(xmlEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(xmlOut.contains("حقيبة نجاة طارئة"))
            assertTrue(FileAnalyzer.validateTextContent("media/localization/strings.xml", xmlOut.toByteArray()).isSuccess)

            val luaOut = zf.getInputStream(luaEntry).bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(luaOut.contains("function LockerMod.openUI(player)"))
            assertTrue(luaOut.contains("require(\"ISUI/ISPanel\")"))
            assertTrue(LuaParser.validateSyntax(luaOut).isSuccess)
        }
    }

    @Test
    fun `universal orchestrator UI screen responds to mode switching, stress test, and run click`() {
        var orchestratorClicked = false
        var adaptiveClicked = false
        var stressClicked = false
        var lastMode: LocalizationPipelineMode? = null

        composeRule.setContent {
            var mode by remember { mutableStateOf(LocalizationPipelineMode.FULL_ARABIC_MODE) }
            val (stressRes, _) = remember { StressTestingEngine.runBenchmark(10) }
            AIModTranslatorTheme {
                UniversalOrchestratorTabContent(
                    pipelineMode = mode,
                    isRunning = false,
                    universalReport = null,
                    stressTestResult = stressRes,
                    onSelectPipelineMode = {
                        mode = it
                        lastMode = it
                    },
                    onRunUniversalOrchestrator = { orchestratorClicked = true },
                    onRunAdaptivePrep = { adaptiveClicked = true },
                    onRunStressTest = { stressClicked = true }
                )
            }
        }

        composeRule.onNodeWithTag("pipeline_mode_INCREMENTAL_DELTA_MODE").performClick()
        assertEquals(LocalizationPipelineMode.INCREMENTAL_DELTA_MODE, lastMode)

        composeRule.onNodeWithTag("run_universal_orchestrator_button").performClick()
        assertTrue(orchestratorClicked)

        composeRule.onNodeWithTag("run_adaptive_prep_button").performClick()
        assertTrue(adaptiveClicked)

        composeRule.onNodeWithTag("run_stress_test_button").performClick()
        assertTrue(stressClicked)

        composeRule.onNodeWithText("نتيجة اختبار الضغط والتحمل الفعلي").assertExists()
    }
}
