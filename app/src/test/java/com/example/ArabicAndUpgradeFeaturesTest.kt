package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.api.EngineConfig
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.arabic.ArabicPzShaper
import com.example.core.arabic.PzContextualTranslator
import com.example.core.parsers.ModInfoExtractor
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.QaInputItem
import com.example.core.qa.QaIssueCode
import com.example.core.qa.QualityAssuranceEngine
import com.example.core.zip.ExportOptions
import com.example.data.local.AppDatabase
import com.example.data.repository.ModTranslatorRepository
import com.example.data.security.TranslatorSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class ArabicAndUpgradeFeaturesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `arabic shaper shapes contextual forms, Lam-Alef ligatures, preserves tokens and keeps BiDi numbers intact`() {
        val raw = "باب الإسكندرية %1\$s <RGB:1,0,0> AK-47"
        val shaped = ArabicPzShaper.shapeArabicLetters(raw)

        // Presentation Forms-B glyphs must be generated while placeholders & tags stay literal
        assertTrue(shaped.contains("%1\$s"))
        assertTrue(shaped.contains("<RGB:1,0,0>"))
        assertTrue(shaped.contains("AK-47"))
        // Lam-Alef with hamza below (\uFEF9 / \uFEFA)
        assertTrue(shaped.any { it in '\uFE70'..'\uFEFF' })

        val visualRtl = ArabicPzShaper.prepareForProjectZomboid(
            text = "حقيبة إسعافات أولية 123 مع AK-47 (%1\$s)",
            visualRtlForLtrRenderer = true
        )
        assertTrue("Latin word should not be reversed", visualRtl.contains("AK-47"))
        assertTrue("Digits should remain in reading order", visualRtl.contains("123"))
        assertTrue("Placeholder must stay intact", visualRtl.contains("%1\$s"))
    }

    @Test
    fun `arabic game inspector audits fnt font glyph coverage and bidi hazards`() {
        val ws = tempFolder.newFolder("ws_fonts")
        val supportedFnt = File(ws, "media/fonts/ArabicUI.fnt").apply {
            parentFile?.mkdirs()
            writeText("info face=\"Cairo\"\nchar id=1575 x=0 y=0 width=10 height=12\n")
        }
        val asciiFnt = File(ws, "media/fonts/EnglishOnly.fnt").apply {
            parentFile?.mkdirs()
            writeText("info face=\"Small\"\nchar id=65 x=0 y=0 width=8 height=12\n")
        }
        assertTrue(supportedFnt.exists() && asciiFnt.exists())

        val audit = ArabicPzShaper.inspectArabicGameSupport(
            workspaceDir = ws,
            relativePaths = listOf("media/fonts/ArabicUI.fnt", "media/fonts/EnglishOnly.fnt"),
            entries = listOf(
                Triple(1L, "UI_EN.txt", "افتح الصندوق AK-47"),
                Triple(2L, "Tooltip.txt", "تحذير (")
            )
        )

        assertEquals(2, audit.totalArabicEntries)
        assertEquals(2, audit.fontCheck.fontFilesScanned)
        assertEquals(listOf("media/fonts/ArabicUI.fnt"), audit.fontCheck.fontsSupportingArabic)
        assertEquals(listOf("media/fonts/EnglishOnly.fnt"), audit.fontCheck.fontsMissingArabic)
        assertEquals(1, audit.mixedBiDiCount)
        assertEquals(1, audit.reversedHazardCount)
        assertTrue(audit.diagnostics.isNotEmpty())
    }

    @Test
    fun `mod info parser and QA punctuation and repeated word checks work accurately`() {
        val meta = ModInfoExtractor.parseModInfoText(
            """
            # PZ mod info
            name=Arsenal Arabica
            id=ArsenalArabica
            modversion=3.1.0
            versionmin=41.78
            description=Full Arabic tactical overhaul
            """.trimIndent()
        )
        assertEquals("Arsenal Arabica", meta.modName)
        assertEquals("ArsenalArabica", meta.modId)
        assertEquals("3.1.0", meta.modVersion)
        assertEquals("41.78", meta.pzVersion)

        val qa = QualityAssuranceEngine.inspect(
            listOf(
                QaInputItem(1L, "u1", "a.txt", "Open door?", "افتح الباب", TranslationStatus.AUTO_TRANSLATED),
                QaInputItem(2L, "u2", "a.txt", "Hello survivor!", "مرحباً مرحباً!", TranslationStatus.AUTO_TRANSLATED)
            )
        )
        assertTrue(qa.countsByCode.containsKey(QaIssueCode.PUNCTUATION_MISMATCH))
        assertTrue(qa.countsByCode.containsKey(QaIssueCode.REPEATED_WORD))
    }

    @Test
    fun `translation api client routes custom LibreTranslate, OpenAI-compatible, skips Arabic, and probes live HTTP`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/libre") { ex ->
            val out = """{"translatedText":"لوح خشبي"}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.createContext("/openai") { ex ->
            val body = JSONObject().apply {
                put("choices", org.json.JSONArray().put(
                    JSONObject().put("message", JSONObject().put("content", "معدات النجاة [PH_0]"))
                ))
            }.toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val client = TranslationApiClient()

            // Pure Arabic source skipped without hitting HTTP when target is Arabic
            val skippedOutcome = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(10L, "ar1", "AR.txt", "حقيبة إسعافات أولية")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.LIBRE_TRANSLATE,
                    customEndpoint = "http://127.0.0.1:1/unreachable"
                )
            )
            assertEquals("حقيبة إسعافات أولية", skippedOutcome.accepted[10L])
            assertTrue(skippedOutcome.failedIds.isEmpty())

            // LibreTranslate probe & translation
            val libreCfg = EngineConfig(
                engine = TranslationEngine.LIBRE_TRANSLATE,
                customEndpoint = "http://127.0.0.1:$port/libre"
            )
            val probe = client.testEngineConnection(libreCfg, timeoutSeconds = 5)
            assertTrue(probe.success)
            assertEquals("لوح خشبي", probe.sampleOutput)

            // OpenAI-compatible optional endpoint
            val openaiCfg = EngineConfig(
                engine = TranslationEngine.OPENAI_COMPATIBLE,
                customEndpoint = "http://127.0.0.1:$port/openai",
                optionalApiKey = "sk-test-123"
            )
            val oaOutcome = client.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(20L, "oa1", "a.lua", "Survival gear %1\$s")),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = openaiCfg
            )
            assertEquals("معدات النجاة %1\$s", oaOutcome.accepted[20L])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `room migration 1 to 2 and repository find-replace, undo, game audit, and shaped ZIP export work end-to-end`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()

        // Verify MIGRATION_1_2 executes cleanly on an existing v1 schema
        val dbFile = tempFolder.newFile("migration_check.db")
        dbFile.delete()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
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
                                `lastExportZipPath` TEXT
                            )
                            """.trimIndent()
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val rawDb = helper.writableDatabase
        AppDatabase.MIGRATION_1_2.migrate(rawDb)
        val cursor = rawDb.query("PRAGMA table_info(mod_projects)")
        val cols = mutableListOf<String>()
        while (cursor.moveToNext()) {
            cols.add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
        }
        cursor.close()
        helper.close()
        assertTrue(cols.contains("modDisplayName"))
        assertTrue(cols.contains("modId"))
        assertTrue(cols.contains("modVersion"))

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ModTranslatorRepository(context, db)
            val project = repo.importDemoMod {}
            assertFalse(project.modDisplayName.isBlank())

            val entries = db.translationEntryDao().getEntriesForProject(project.id)
            assertTrue(entries.isNotEmpty())
            val first = entries.first { it.filePath.contains("IGUI_EN.txt") && it.sourceText != "Inventory" }
            repo.updateManualTranslation(first.id, "أداة اختبار قديمة")
            val replacedCount = repo.batchFindAndReplace(
                projectId = project.id,
                findText = "قديمة",
                replaceText = "حديثة",
                matchCase = false,
                wholeWord = true
            )
            assertEquals(1, replacedCount)
            assertEquals("أداة اختبار حديثة", db.translationEntryDao().getEntryById(first.id)?.translatedText)

            val undone = repo.undoLastEntryEdit(project.id, first.id)
            assertTrue(undone)
            assertEquals("أداة اختبار قديمة", db.translationEntryDao().getEntryById(first.id)?.translatedText)

            val gameAudit = repo.runArabicGameAudit(project.id)
            assertTrue(gameAudit.totalArabicEntries >= 1)

            val exportReport = repo.exportProjectZip(
                projectId = project.id,
                options = ExportOptions(
                    allowPartial = true,
                    createArabicFolder = true,
                    shapeArabicForGame = true,
                    visualRtlForGame = true
                )
            )
            assertTrue(exportReport.zipIntegrityVerified)
            ZipFile(exportReport.outputZipFile).use { zf ->
                val arEntry = zf.entries().toList().firstOrNull { it.name.contains("IGUI_AR.txt") }
                assertNotNull(arEntry)
                val arText = zf.getInputStream(arEntry).bufferedReader(StandardCharsets.UTF_8).readText()
                // Exported text with shapeArabicForGame=true should contain Presentation Forms-B glyphs
                assertTrue(arText.any { it in '\uFE70'..'\uFEFF' })
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `compose ui exposes new review tools, arabic game tab, and keeps optional keys hidden unless selected`() {
        composeRule.waitForIdle()

        // Dashboard engine probe CTA
        composeRule.onNodeWithTag("dashboard_test_engine_button").performScrollTo().assertIsDisplayed()

        // Import screen folder & ZIP pickers
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pick_zip_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pick_folder_button").performScrollTo().assertIsDisplayed()

        // Load Demo Mod -> Go to Translate -> Check Toolbox buttons
        composeRule.onNodeWithTag("load_demo_mod_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("goto_translate_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("goto_translate_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("find_replace_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_side_by_side_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("undo_edit_button").performScrollTo().assertIsDisplayed()

        // Navigate to Quality & Export via bottom bar -> check 3 tabs & Arabic Game tab
        composeRule.onNodeWithTag("nav_bar_quality_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tab_quality_qa").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_arabic_game_support").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_arabic_game_audit_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("tab_export_zip").assertIsDisplayed()

        // Navigate to Settings -> verify Google Translate default hides API key, while OpenAI chip reveals it
        composeRule.onNodeWithTag("topbar_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_engine_connection_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_apikey_input").assertDoesNotExist()
        composeRule.onNodeWithTag("engine_chip_OPENAI_COMPATIBLE").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_apikey_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_endpoint_input").performScrollTo().assertIsDisplayed()

        // Switch back to Google Translate default -> API key disappears again
        composeRule.onNodeWithTag("engine_chip_GOOGLE_TRANSLATE").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_apikey_input").assertDoesNotExist()
    }

    @Test
    fun `contextual pz post-processor repairs literal calques without hardcoded dictionary`() {
        val repairedOrder = PzContextualTranslator.naturalizeArabicOutput(
            sourceText = "You are extremely tired.",
            rawArabic = "أنت جداً متعب.",
            filePath = "UI_EN.txt"
        )
        assertEquals("أنت متعب جداً.", repairedOrder)

        val repairedInv = PzContextualTranslator.naturalizeArabicOutput(
            sourceText = "Open %1\$s inventory",
            rawArabic = "افتح قائمة الجرد %1\$s",
            filePath = "IGUI_EN.txt"
        )
        assertTrue(repairedInv.contains("المخزون"))
        assertTrue(repairedInv.contains("%1\$s"))
    }

    @Test
    fun `quality assurance gate detects literal calques, leftover english, garbled markers, and passes fluent arabic`() {
        val literalEval = QualityAssuranceEngine.evaluateEntryQuality(
            QaInputItem(1L, "u1", "UI.txt", "You are too tired to run.", "أنت جداً متعب إلى تشغيل.", TranslationStatus.AUTO_TRANSLATED)
        )
        assertFalse(literalEval.passed)
        assertTrue(literalEval.issues.any { it.code == QaIssueCode.LITERAL_OR_BAD_ORDER })

        val leftoverEval = QualityAssuranceEngine.evaluateEntryQuality(
            QaInputItem(2L, "u2", "UI.txt", "Open your backpack", "افتح backpack الخاص بك", TranslationStatus.AUTO_TRANSLATED)
        )
        assertFalse(leftoverEval.passed)
        assertTrue(leftoverEval.issues.any { it.code == QaIssueCode.LEFTOVER_ENGLISH })

        val garbledEval = QualityAssuranceEngine.evaluateEntryQuality(
            QaInputItem(3L, "u3", "UI.txt", "Reload %1\$s", "تلقيم [PH_0] %1\$s", TranslationStatus.AUTO_TRANSLATED)
        )
        assertFalse(garbledEval.passed)
        assertTrue(garbledEval.issues.any { it.code == QaIssueCode.INCOMPREHENSIBLE_GARBLED })

        val cleanEval = QualityAssuranceEngine.evaluateEntryQuality(
            QaInputItem(4L, "u4", "UI.txt", "You are too tired to run.", "أنت متعب جداً ولا تستطيع الركض.", TranslationStatus.AUTO_TRANSLATED)
        )
        assertTrue(cleanEval.passed)
        assertNull(cleanEval.primaryReason)

        val consistencyReport = QualityAssuranceEngine.inspect(
            listOf(
                QaInputItem(5L, "u5", "a.txt", "Bandage", "ضمادة", TranslationStatus.AUTO_TRANSLATED),
                QaInputItem(6L, "u6", "b.txt", "Bandage", "رباط طبي", TranslationStatus.AUTO_TRANSLATED)
            )
        )
        assertTrue(consistencyReport.countsByCode.containsKey(QaIssueCode.TERMINOLOGY_INCONSISTENCY))
    }

    @Test
    fun `three-stage verification routes QA-failing HTTP 200 translation to needsReview and repository status`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/libre-qa") { ex ->
            val req = ex.requestBody.bufferedReader().readText()
            val outText = if (req.contains("broken")) {
                "التقط weapon من الحقيبة"
            } else {
                "أغراض النجاة في الصندوق"
            }
            val out = JSONObject().put("translatedText", outText).toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val port = server.address.port
            val client = TranslationApiClient()
            val outcome = client.translateBatchWithRetry(
                batch = listOf(
                    TranslationBatchItem(101L, "k1", "a.txt", "Pick up broken weapon from bag"),
                    TranslationBatchItem(102L, "k2", "a.txt", "Survival supplies inside box")
                ),
                timeoutSeconds = 5,
                maxRetries = 0,
                engineConfig = EngineConfig(
                    engine = TranslationEngine.LIBRE_TRANSLATE,
                    customEndpoint = "http://127.0.0.1:$port/libre-qa"
                )
            )
            // Broken translation must NOT enter accepted even on HTTP 200!
            assertFalse(outcome.accepted.containsKey(101L))
            assertTrue(outcome.needsReview.containsKey(101L))
            assertTrue(outcome.accepted.containsKey(102L))

            // Verify repository manual update also enforces QA status
            val repo = ModTranslatorRepository(context, db)
            val project = repo.importDemoMod {}
            val entries = db.translationEntryDao().getEntriesForProject(project.id)
            val target = entries.first()
            repo.updateManualTranslation(target.id, "ترجمة غير مكتملة leftover")
            val updated = db.translationEntryDao().getEntryById(target.id)
            assertNotNull(updated)
            assertEquals(TranslationStatus.NEEDS_REVIEW.name, updated!!.status)
            assertFalse(updated.lastError.isNullOrBlank())
        } finally {
            db.close()
            server.stop(0)
        }
    }

    @Test
    fun `compose workspace displays four clickable status boxes and toggles filters cleanly`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("load_demo_mod_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("goto_translate_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("goto_translate_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        listOf(
            "review_box_success",
            "review_box_failed",
            "review_box_untranslated",
            "review_box_needs_review"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()
            composeRule.waitForIdle()
        }
        // Toggle back off cleanly
        composeRule.onNodeWithTag("review_box_needs_review").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("translation_search_input").performScrollTo().assertIsDisplayed()
    }
}
