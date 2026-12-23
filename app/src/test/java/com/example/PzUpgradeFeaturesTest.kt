package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.arabic.PzContextualTranslator
import com.example.core.exchange.CsvAndBackupEngine
import com.example.core.exchange.FileReportOutcome
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QaIssueCode
import com.example.core.qa.QualityAssuranceEngine
import com.example.core.zip.ExportOptions
import com.example.core.zip.ExportTranslationItem
import com.example.core.zip.ZipExporter
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.TranslatorSettings
import com.example.ui.screens.QualityAndExportScreen
import com.example.ui.screens.ReportsScreen
import com.example.ui.theme.AIModTranslatorTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PzUpgradeFeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `pz language detector distinguishes Build 41, Build 42, AR vs ARB modes and validates language txt`() {
        val b41Paths = listOf(
            "MyMod/mod.info",
            "MyMod/media/lua/shared/Translate/EN/IGUI_EN.txt"
        )
        val b41Profile = PzLanguageDetector.analyze(b41Paths, mode = PzArabicCodeMode.AUTO)
        assertFalse(b41Profile.isBuild42Layout)
        assertEquals("AR", b41Profile.resolvedArabicCode)
        assertEquals(listOf("MyMod/media/lua/shared/Translate/AR/language.txt"), b41Profile.languageTxtPaths)

        val b42Paths = listOf(
            "MyMod/common/media/lua/shared/Translate/EN/UI_EN.txt",
            "MyMod/42/mod.info",
            "MyMod/42/media/lua/shared/Translate/EN/Tooltip_EN.txt"
        )
        val b42Profile = PzLanguageDetector.analyze(b42Paths, mode = PzArabicCodeMode.AUTO)
        assertTrue(b42Profile.isBuild42Layout)
        assertEquals("AR", b42Profile.resolvedArabicCode)
        assertEquals(2, b42Profile.translateRoots.size)

        val nativeArbPaths = listOf(
            "ArbMod/mod.info",
            "ArbMod/media/lua/shared/Translate/EN/IGUI_EN.txt",
            "ArbMod/media/lua/shared/Translate/ARB/IGUI_ARB.txt"
        )
        assertEquals("ARB", PzLanguageDetector.analyze(nativeArbPaths, mode = PzArabicCodeMode.AUTO).resolvedArabicCode)
        assertEquals("AR", PzLanguageDetector.analyze(nativeArbPaths, mode = PzArabicCodeMode.FORCE_AR).resolvedArabicCode)
        assertEquals("ARB", PzLanguageDetector.analyze(b41Paths, mode = PzArabicCodeMode.FORCE_ARB).resolvedArabicCode)

        val langBytes = PzLanguageDetector.buildLanguageTxtBytes()
        assertTrue(FileAnalyzer.validateTextContent("MyMod/media/lua/shared/Translate/AR/language.txt", langBytes).isSuccess)

        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + langBytes
        assertTrue(FileAnalyzer.validateTextContent("MyMod/media/lua/shared/Translate/AR/language.txt", bomBytes).isFailure)

        val brokenReplacementBytes = "text = \uFFFD\ncharset = UTF-8\n".toByteArray(StandardCharsets.UTF_8)
        assertTrue(FileAnalyzer.validateTextContent("MyMod/media/lua/shared/Translate/AR/language.txt", brokenReplacementBytes).isFailure)

        val invalidLangTxt = "text = Arabic\ncharset = windows-1256\n".toByteArray(StandardCharsets.UTF_8)
        assertTrue(FileAnalyzer.validateTextContent("MyMod/media/lua/shared/Translate/AR/language.txt", invalidLangTxt).isFailure)
    }

    @Test
    fun `zip exporter creates language txt cleanly and aborts on Lua structural mismatch or question-mark corruption`() {
        val ws = tempFolder.newFolder("ws_export_diff")
        val enPath = "media/lua/shared/Translate/EN/IGUI_EN.txt"
        val luaPath = "media/lua/client/DemoPanel.lua"
        val enContent = """IGUI_EN = { IGUI_Hello = "Hello Survivor" }"""
        val luaContent = """
            require("ISUI/ISPanel")
            local function showMsg(player)
                player:Say("Take the items from the bag")
            end
        """.trimIndent()

        File(ws, enPath).apply { parentFile?.mkdirs(); writeText(enContent, StandardCharsets.UTF_8) }
        File(ws, luaPath).apply { parentFile?.mkdirs(); writeText(luaContent, StandardCharsets.UTF_8) }

        val enToken = LuaParser.extract(enPath, enContent, FileKind.TRANSLATE).single()
        val luaToken = LuaParser.extract(luaPath, luaContent, FileKind.LUA).single()

        // 1. Clean export generates UTF-8 language.txt without BOM and verifies code preservation
        val okZip = tempFolder.newFile("clean_export.zip")
        val okReport = ZipExporter.exportProject(
            originalWorkspaceDir = ws,
            originalFiles = listOf(enPath, luaPath),
            items = listOf(
                ExportTranslationItem(
                    filePath = enPath,
                    kind = FileKind.TRANSLATE,
                    format = enToken.format,
                    startOffset = enToken.startOffset,
                    endOffset = enToken.endOffset,
                    rawToken = enToken.rawToken,
                    sourceText = enToken.sourceText,
                    translatedText = "مرحباً أيها الناجي",
                    quoteChar = enToken.quoteChar
                ),
                ExportTranslationItem(
                    filePath = luaPath,
                    kind = FileKind.LUA,
                    format = luaToken.format,
                    startOffset = luaToken.startOffset,
                    endOffset = luaToken.endOffset,
                    rawToken = luaToken.rawToken,
                    sourceText = luaToken.sourceText,
                    translatedText = "أخرج الأغراض من الحقيبة",
                    quoteChar = luaToken.quoteChar
                )
            ),
            outputZipFile = okZip,
            options = ExportOptions(allowPartial = false, createArabicFolder = true, generateLanguageTxt = true),
            placeholderChecker = PlaceholderProtector::hasMismatch
        )
        assertTrue(okReport.zipIntegrityVerified)
        assertTrue(okReport.codePreservationVerified)
        assertEquals(1, okReport.languageTxtFilesCount)

        ZipFile(okZip).use { zf ->
            val ltEntry = zf.getEntry("media/lua/shared/Translate/AR/language.txt")
            assertTrue(ltEntry != null)
            val bytes = zf.getInputStream(ltEntry).readBytes()
            assertFalse(bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            val txt = String(bytes, StandardCharsets.UTF_8)
            assertTrue(txt.contains("text = Arabic"))
            assertTrue(txt.contains("charset = UTF-8"))
        }

        // 2. Corrupted "???" output aborts export
        val corruptZip = File(tempFolder.root, "corrupt_qmark.zip")
        val qmarkResult = runCatching {
            ZipExporter.exportProject(
                originalWorkspaceDir = ws,
                originalFiles = listOf(enPath, luaPath),
                items = listOf(
                    ExportTranslationItem(
                        filePath = enPath,
                        kind = FileKind.TRANSLATE,
                        format = enToken.format,
                        startOffset = enToken.startOffset,
                        endOffset = enToken.endOffset,
                        rawToken = enToken.rawToken,
                        sourceText = enToken.sourceText,
                        translatedText = "?????",
                        quoteChar = enToken.quoteChar
                    )
                ),
                outputZipFile = corruptZip,
                options = ExportOptions(allowPartial = true, createArabicFolder = true),
                placeholderChecker = PlaceholderProtector::hasMismatch
            )
        }
        assertTrue(qmarkResult.isFailure)
        assertTrue(qmarkResult.exceptionOrNull()?.message?.contains("???") == true)

        // 3. Lua structural mismatch (injecting unescaped code that alters function count) aborts export
        val brokenLuaZip = File(tempFolder.root, "broken_lua.zip")
        val brokenLuaRes = runCatching {
            ZipExporter.exportProject(
                originalWorkspaceDir = ws,
                originalFiles = listOf(luaPath),
                items = listOf(
                    ExportTranslationItem(
                        filePath = luaPath,
                        kind = FileKind.LUA,
                        format = luaToken.format,
                        startOffset = luaToken.startOffset,
                        endOffset = luaToken.endOffset,
                        rawToken = luaToken.rawToken,
                        sourceText = luaToken.sourceText,
                        translatedText = "مرحباً\" ; local function evil() end --",
                        quoteChar = luaToken.quoteChar
                    )
                ),
                outputZipFile = brokenLuaZip,
                options = ExportOptions(allowPartial = true),
                placeholderChecker = PlaceholderProtector::hasMismatch
            )
        }
        assertTrue(brokenLuaRes.isFailure)
    }

    @Test
    fun `splitLongTextSafely preserves markers, rateLimited flag triggers on 429, and QA plus contextualizer clean noise`() = runBlocking {
        val client = TranslationApiClient()
        val unit = "Survivor discovers emergency medical supplies inside the locked clinic [PH_0]. "
        val longText = buildString {
            repeat(32) { append(unit) }
        }
        assertTrue(longText.length >= 2200)

        val splits = client.splitLongTextSafely(longText, maxLen = 450)
        assertTrue(splits.size >= 5)
        assertTrue(splits.all { it.first.length <= 450 })
        val rebuilt = splits.joinToString("") { it.first + it.second }
        assertEquals(longText, rebuilt)
        assertFalse(splits.any { it.first.contains(Regex("""\[PH_?\d*$""")) && !it.first.endsWith("[PH_0]") })

        // Verify QA detects ??? and spaced Arabic letters while ContextualTranslator cleans spaced letters + invisible chars
        val noisyQa = QualityAssuranceEngine.inspect(
            listOf(
                QaInputItem(1L, "u1", "a.txt", "Open door", "ا ل ب ا ب", TranslationStatus.AUTO_TRANSLATED),
                QaInputItem(2L, "u2", "a.txt", "Closed", "??????", TranslationStatus.AUTO_TRANSLATED)
            )
        )
        assertEquals(2, noisyQa.countsByCode[QaIssueCode.INCOMPREHENSIBLE_GARBLED])

        val cleaned = PzContextualTranslator.naturalizeArabicOutput(
            sourceText = "Door status",
            rawArabic = "ا ل ب ا ب\u200B مفتوح ",
            filePath = "UI_EN.txt"
        )
        assertFalse(cleaned.contains('\u200B'))
        assertTrue(cleaned.contains("الباب"))

        // Verify HTTP 429 exhaust on custom endpoint reports rateLimited = true cleanly
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/rate") { exchange ->
            val body = """{"error":"too_many_requests"}""".toByteArray()
            exchange.sendResponseHeaders(429, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val rlClient = TranslationApiClient(
                primaryUrl = "http://127.0.0.1:$port/rate",
                fallbackUrl = ""
            )
            val outcome = rlClient.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(1L, "rl1", "a.lua", "Open door")),
                timeoutSeconds = 5,
                maxRetries = 0
            )
            assertTrue(outcome.rateLimited)
            assertEquals(listOf(1L), outcome.failedIds)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `5-box file report classifies all 5 outcomes accurately and Compose UI filters and displays PZ profile`() {
        val project = ModProjectEntity(
            id = "proj_5box",
            archiveName = "Test5BoxMod.zip",
            archiveSizeBytes = 2048L,
            fingerprint = "fp_5box_001",
            workspaceDirPath = "/tmp/ws",
            totalFiles = 5,
            supportedFiles = 4,
            ignoredFiles = 1,
            createdAtMillis = 1_700_000_000_000L,
            updatedAtMillis = 1_700_000_000_000L
        )
        val files = listOf(
            ModFileEntity(1L, project.id, "media/lua/shared/Translate/EN/UI_EN.txt", "TRANSLATE", 100L, 1L, 1, "تم التحليل"),
            ModFileEntity(2L, project.id, "media/lua/client/Failed.lua", "LUA", 100L, 2L, 1, "تم التحليل"),
            ModFileEntity(3L, project.id, "media/lua/client/Incomplete.lua", "LUA", 100L, 3L, 1, "تم التحليل"),
            ModFileEntity(4L, project.id, "media/textures/logo.png", "BINARY", 100L, 4L, 0, "محفوظ كما هو", "ملف ثنائي / وسائط (لا يُعدّل)"),
            ModFileEntity(5L, project.id, "media/lua/shared/Broken.lua", "LUA", 100L, 5L, 0, "خطأ في التحليل", "قوس غير مغلق")
        )
        val entries = listOf(
            TranslationEntryEntity(
                id = 10L, projectId = project.id, entryUid = "e1", memoryKey = "k1",
                filePath = files[0].relativePath, kind = "TRANSLATE", format = "DOUBLE_QUOTED",
                startOffset = 0, endOffset = 5, rawToken = "\"Start\"",
                sourceText = "Start", translatedText = "ابدأ", status = TranslationStatus.APPROVED.name
            ),
            TranslationEntryEntity(
                id = 11L, projectId = project.id, entryUid = "e2", memoryKey = "k2",
                filePath = files[1].relativePath, kind = "LUA", format = "DOUBLE_QUOTED",
                startOffset = 0, endOffset = 5, rawToken = "\"Boom\"",
                sourceText = "Boom", translatedText = "", status = TranslationStatus.FAILED.name,
                lastError = "HTTP 429"
            ),
            TranslationEntryEntity(
                id = 12L, projectId = project.id, entryUid = "e3", memoryKey = "k3",
                filePath = files[2].relativePath, kind = "LUA", format = "DOUBLE_QUOTED",
                startOffset = 0, endOffset = 7, rawToken = "\"Pending\"",
                sourceText = "Pending", translatedText = "", status = TranslationStatus.PENDING.name
            )
        )
        val qaReport = QualityAssuranceEngine.inspect(
            entries.map {
                QaInputItem(
                    id = it.id,
                    entryUid = it.entryUid,
                    filePath = it.filePath,
                    sourceText = it.sourceText,
                    translatedText = it.translatedText,
                    status = TranslationStatus.valueOf(it.status)
                )
            }
        )
        val compReport = CsvAndBackupEngine.buildComprehensiveReport(
            project = project,
            files = files,
            entries = entries,
            qaReport = qaReport,
            lastExportSummary = "تم التحقق",
            newArKeys = 1,
            existingArKeys = 0,
            conflictsCount = 0,
            languageProfileSummary = "البنية: Build 41 قياسي · المعيار: AR"
        )

        val outcomesByPath = compReport.fileStatuses.associate { it.path to it.outcome }
        assertEquals(FileReportOutcome.TRANSLATED_SUCCESS, outcomesByPath[files[0].relativePath])
        assertEquals(FileReportOutcome.FAILED, outcomesByPath[files[1].relativePath])
        assertEquals(FileReportOutcome.UNABLE_OR_INCOMPLETE, outcomesByPath[files[2].relativePath])
        assertEquals(FileReportOutcome.SKIPPED_NO_TEXT, outcomesByPath[files[3].relativePath])
        assertEquals(FileReportOutcome.HAS_ERRORS, outcomesByPath[files[4].relativePath])

        val profile = PzLanguageDetector.analyze(files.map { it.relativePath }, mode = PzArabicCodeMode.AUTO)

        // Render ReportsScreen & verify all 5 filter boxes filter correctly
        composeRule.setContent {
            AIModTranslatorTheme {
                ReportsScreen(
                    currentProject = project,
                    report = compReport,
                    history = emptyList(),
                    onRefreshReport = {},
                    onExportReportJson = {},
                    onExportReportTxt = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("report_file_box_success").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(files[0].relativePath).assertIsDisplayed()

        composeRule.onNodeWithTag("report_file_box_failed").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(files[1].relativePath).assertIsDisplayed()

        composeRule.onNodeWithTag("report_file_box_incomplete").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(files[2].relativePath).assertIsDisplayed()

        composeRule.onNodeWithTag("report_file_box_skipped").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(files[3].relativePath).assertIsDisplayed()

        composeRule.onNodeWithTag("report_file_box_errors").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(files[4].relativePath).assertIsDisplayed()
    }

    @Test
    fun `quality and export screen displays pz language profile card in Arabic game support tab`() {
        val project = ModProjectEntity(
            id = "proj_qa",
            archiveName = "Build42Test.zip",
            archiveSizeBytes = 1024L,
            fingerprint = "fp_qa",
            workspaceDirPath = "/tmp/ws2",
            totalFiles = 1,
            supportedFiles = 1,
            ignoredFiles = 0,
            createdAtMillis = 1_700_000_000_000L,
            updatedAtMillis = 1_700_000_000_000L
        )
        val profile = PzLanguageDetector.analyze(
            listOf("42/media/lua/shared/Translate/EN/IGUI_EN.txt"),
            mode = PzArabicCodeMode.AUTO
        )
        composeRule.setContent {
            AIModTranslatorTheme {
                QualityAndExportScreen(
                    currentProject = project,
                    qualityReport = null,
                    arabicGameAudit = null,
                    exportReport = null,
                    settings = TranslatorSettings(),
                    onRunQualityCheck = {},
                    onRunArabicGameAudit = {},
                    onBuildExportZip = { _, _, _, _, _ -> },
                    onSaveZipToUri = {},
                    onOpenReports = {},
                    languageProfile = profile
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tab_arabic_game_support").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pz_language_profile_card").performScrollTo().assertIsDisplayed()
    }
}
