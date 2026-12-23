package com.example

import android.content.Context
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
import com.example.core.advanced.CommunityExtensionRegistry
import com.example.core.advanced.ContextAndConstraintEngine
import com.example.core.advanced.CrossFileConflictKind
import com.example.core.advanced.EmbeddedLanguageType
import com.example.core.advanced.EvidenceVerdict
import com.example.core.advanced.ExtensionCapability
import com.example.core.advanced.ExtensionManifest
import com.example.core.advanced.ModExtractorExtension
import com.example.core.advanced.ParserFuzzTestingEngine
import com.example.core.advanced.ReleasePackageVerifier
import com.example.core.advanced.SemanticChangeDetector
import com.example.core.advanced.UiElementRole
import com.example.core.advanced.UpdateChangeKind
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.TranslationStatus
import com.example.core.zip.ExportOptions
import com.example.data.local.AppDatabase
import com.example.data.local.TranslationEntryEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.repository.analyzeBehaviorAndGraph
import com.example.data.repository.analyzeLoadOrder
import com.example.data.repository.analyzeRuntimeLog
import com.example.data.repository.analyzeToneConsistency
import com.example.data.repository.applyApprovedTerminology
import com.example.data.repository.applySafeConflictResolution
import com.example.data.repository.buildExtendedJsonReport
import com.example.data.repository.buildHtmlProjectReport
import com.example.data.repository.buildIntegritySnapshot
import com.example.data.repository.buildPdfProjectReport
import com.example.data.repository.buildPreviewSandbox
import com.example.data.repository.buildTerminologyClusters
import com.example.data.repository.compareWithUpdatedZipFile
import com.example.data.repository.detectCrossFileConflicts
import com.example.data.repository.detectDuplicateClusters
import com.example.data.repository.evaluateTranslationEvidence
import com.example.data.repository.inspectHiddenAndUnknownFormats
import com.example.data.repository.profileAndCleanResources
import com.example.data.repository.reconstructContexts
import com.example.data.repository.runParserFuzzSuite
import com.example.data.repository.scanDynamicStrings
import com.example.data.repository.scanExternalDepsAndLicenses
import com.example.data.repository.scanMixedLanguages
import com.example.data.repository.verifyReleasePackageZip
import com.example.data.security.ArabicStyleMode
import kotlinx.coroutines.runBlocking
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
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class AdvancedEnginesVerificationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = File(context.cacheDir, "adv_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    private fun buildMultiFormatModV1Zip(target: File) {
        ZipOutputStream(target.outputStream()).use { zos ->
            fun putText(path: String, text: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(text.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            fun putBytes(path: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }

            putText(
                "mod.info",
                "name=SurvivalPlus\nid=SurvivalPlusPZ\nrequire=FrameworkCore\ndescription=Adds tactical survival menus and tools\n"
            )
            putText(
                "media/lua/shared/Translate/EN/UI_EN.txt",
                """
                UI_EN = {
                    UI_Btn_Open = "Open",
                    UI_Inv_Label = "Inventory",
                    UI_Door_Warning = "Cannot open locked door",
                    UI_Old_Removed = "Deprecated tip line",
                    UI_Shared_Hit = "Equip"
                }
                """.trimIndent()
            )
            // Build 42 shadow copy alongside B41 to trigger Load Order shadowing
            putText(
                "42/media/lua/shared/Translate/EN/UI_EN.txt",
                """
                UI_EN = {
                    UI_B42_Banner = "Build 42 Ready"
                }
                """.trimIndent()
            )
            putText(
                "media/lua/client/MainUI.lua",
                """
                require("shared/Helpers")
                SharedConfigTable = { timeout = 30 }
                Events.OnGameStart.Add(function()
                    local msg = "Welcome " .. playerName
                    local hp = string.format("HP: %d", health)
                    local t = getText("UI_Btn_Open")
                    local rich = "<RGB:1,0,0>Alert<br>Read manual"
                    local cfg = '{"label": "Quick Status"}'
                    local tex = getTexture("media/ui/missing_icon.png")
                    player:Say("Open")
                end)
                """.trimIndent()
            )
            putText(
                "media/lua/shared/Helpers.lua",
                """
                SharedConfigTable = { retries = 2 }
                function helperNotify()
                    local warn = getText("UI_Door_Warning")
                    local unused = "Helper notice"
                    return warn
                end
                """.trimIndent()
            )
            putText(
                "data/items.json",
                """
                {
                  "id": "kit_01",
                  "displayName": "Inventory",
                  "tooltip": "Cannot open locked door while crouched in combat ${'$'}{playerName}"
                }
                """.trimIndent()
            )
            putText(
                "data/config.xml",
                """
                <config>
                    <header>Equip</header>
                    <desc>Equip heavy shield safely</desc>
                </config>
                """.trimIndent()
            )
            putText(
                "data/meta.yaml",
                """
                title: "Survival Setup"
                hint: "Press E to interact"
                """.trimIndent()
            )
            putText(
                "locale/ui.po",
                """
                msgid ""
                msgstr ""
                "Content-Type: text/plain; charset=UTF-8\n"

                msgid "Carry Weight"
                msgstr ""
                """.trimIndent()
            )
            // Unused readme + MIT license + font file + fake PNG disguised as .lua + real PNG
            putText("notes/random_extra.bin", "plain unused note")
            putText("LICENSE.txt", "MIT License\nPermission is hereby granted, free of charge...")
            putBytes("media/fonts/CustomHud.fnt", "info face=\"Arial\" size=16".toByteArray(StandardCharsets.UTF_8))
            putBytes(
                "media/lua/client/bad_image.lua",
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D)
            )
            putBytes(
                "media/ui/valid_icon.png",
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D)
            )
        }
    }

    private fun buildMultiFormatModV2Zip(target: File) {
        ZipOutputStream(target.outputStream()).use { zos ->
            fun putText(path: String, text: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(text.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            putText(
                "mod.info",
                "name=SurvivalPlus\nid=SurvivalPlusPZ\nmodversion=2.0\nrequire=FrameworkCore\ndescription=Adds tactical survival menus and tools\n"
            )
            putText(
                "media/lua/shared/Translate/EN/UI_EN.txt",
                """
                UI_EN = {
                    UI_Btn_Open = "Open",
                    UI_Inv_Label = "Inventory",
                    UI_Door_Warning = "Can open unlocked door",
                    UI_New_Feature = "Craft Emergency Radio",
                    UI_Shared_Hit = "Equip"
                }
                """.trimIndent()
            )
            putText(
                "42/media/lua/shared/Translate/EN/UI_EN.txt",
                """
                UI_EN = {
                    UI_B42_Banner = "Build 42 Ready"
                }
                """.trimIndent()
            )
        }
    }

    @Test
    fun `real multi-format mod end-to-end verification across all 33 engines, recovery, export verification, and reports`() = runBlocking {
        val repo = ModTranslatorRepository(context, db)
        val v1Zip = File(tempDir, "SurvivalPlus_v1.zip")
        val v2Zip = File(tempDir, "SurvivalPlus_v2.zip")
        buildMultiFormatModV1Zip(v1Zip)
        buildMultiFormatModV2Zip(v2Zip)

        // 1. Import V1 archive and check all formats parsed cleanly
        val projectV1 = repo.importZipFileInternal(v1Zip, v1Zip.name) {}
        val filesV1 = db.modFileDao().getFilesForProject(projectV1.id)
        val entriesV1 = db.translationEntryDao().getEntriesForProject(projectV1.id)
        assertTrue("Expected multi-format files imported >= 10", filesV1.size >= 10)
        assertTrue("Expected extracted entries >= 10", entriesV1.size >= 10)
        assertTrue(entriesV1.any { it.sourceText == "Inventory" })
        assertTrue(entriesV1.any { it.sourceText == "Carry Weight" })
        assertTrue(entriesV1.any { it.sourceText == "Press E to interact" })

        // 2. Load Order Intelligence (B41/B42 shadow + external requirement + unused files)
        val loadOrder = repo.analyzeLoadOrder(projectV1.id)
        assertTrue(loadOrder.detectedMods.any { it.contains("SurvivalPlusPZ") })
        assertTrue("Should detect B41/B42 shadowed file", loadOrder.shadowedFiles.isNotEmpty())
        assertTrue("Should detect unused non-mod files", loadOrder.unusedByGameFiles.any { it.contains("random_extra.bin") })

        // 3. Behavior Discovery & Code Dependency Graph
        val graph = repo.analyzeBehaviorAndGraph(projectV1.id)
        assertTrue(graph.entryPointFiles.any { it.endsWith("mod.info") })
        assertTrue(graph.eventHooksSummary.any { it.contains("OnGameStart") })
        assertTrue(graph.edges.isNotEmpty())
        assertTrue(graph.behaviorExplanationAr.contains("نقاط الدخول"))

        // 4. Dynamic String Discovery & Mixed Language Analyzer
        val dynamicItems = repo.scanDynamicStrings(projectV1.id)
        assertTrue("Should discover .. and string.format expressions", dynamicItems.size >= 2)
        assertTrue(dynamicItems.any { it.rawExpression.contains("string.format") })
        assertTrue(dynamicItems.any { it.rawExpression.contains("playerName") })

        val mixedSegments = repo.scanMixedLanguages(projectV1.id)
        assertTrue(mixedSegments.any { it.language == EmbeddedLanguageType.EMBEDDED_HTML })
        assertTrue(mixedSegments.any { it.language == EmbeddedLanguageType.EMBEDDED_JSON })

        // 5. Hidden / Unknown format fingerprinting + External dependencies + Licenses
        val fingerprints = repo.inspectHiddenAndUnknownFormats(projectV1.id)
        val fakeLuaFp = fingerprints.firstOrNull { it.filePath.endsWith("bad_image.lua") }
        assertNotNull(fakeLuaFp)
        assertTrue("Fake PNG inside .lua must be flagged as binary + mismatch", fakeLuaFp!!.isBinary && fakeLuaFp.extensionMismatch)
        assertTrue(fakeLuaFp.detectedSignatureType.contains("PNG"))

        val depsAndLic = repo.scanExternalDepsAndLicenses(projectV1.id)
        assertTrue(depsAndLic.externalDeps.requiredModIds.contains("FrameworkCore"))
        assertTrue(depsAndLic.externalDeps.missingAssetPaths.any { it.contains("missing_icon.png") })
        assertTrue(depsAndLic.licenses.any { it.detectedLicense == "MIT License" })
        assertTrue(depsAndLic.licenses.any { it.filePath.endsWith("CustomHud.fnt") && it.requiresReview })

        // 6. Translate entries + verify Cross-File Conflicts (global Lua table high-risk blocked vs safe divergent allowed)
        val invEntries = entriesV1.filter { it.sourceText == "Inventory" }
        assertTrue("Need >=2 Inventory entries to test divergent conflict", invEntries.size >= 2)
        repo.updateManualTranslation(invEntries[0].id, "المخزون", TranslationStatus.APPROVED, "MANUAL")
        repo.updateManualTranslation(invEntries[1].id, "حقيبة الأغراض", TranslationStatus.AUTO_TRANSLATED, "GOOGLE")

        val doorEntry = entriesV1.first { it.sourceText == "Cannot open locked door" }
        repo.updateManualTranslation(doorEntry.id, "لا يمكن فتح الباب المقفل", TranslationStatus.APPROVED, "MANUAL")

        val conflicts = repo.detectCrossFileConflicts(projectV1.id)
        val luaGlobalConflict = conflicts.firstOrNull { it.kind == CrossFileConflictKind.GLOBAL_LUA_COLLISION }
        assertNotNull(luaGlobalConflict)
        assertTrue(luaGlobalConflict!!.isHighRisk && !luaGlobalConflict.canApplySafely)

        val divConflict = conflicts.firstOrNull { it.kind == CrossFileConflictKind.DIVERGENT_TRANSLATION && it.symbolOrKey == "Inventory" }
        assertNotNull(divConflict)
        assertFalse(divConflict!!.isHighRisk)
        assertTrue(divConflict.canApplySafely)
        val unifiedCount = repo.applySafeConflictResolution(projectV1.id, divConflict)
        assertEquals(1, unifiedCount)

        // 7. Reconstruct Source Context + Duplicate Context Separation + Tone Consistency
        val contexts = repo.reconstructContexts(projectV1.id)
        assertEquals(entriesV1.size, contexts.size)
        val openUiEntry = entriesV1.first { it.keyName == "UI_Btn_Open" }
        assertEquals(UiElementRole.BUTTON, contexts[openUiEntry.id]?.uiRole)

        // Ensure "Equip" appearing as both XML header/item context or button/description conflict check runs
        val equipEntries = entriesV1.filter { it.sourceText == "Equip" }
        if (equipEntries.isNotEmpty()) {
            repo.updateManualTranslation(equipEntries.first().id, "تجهيز", TranslationStatus.APPROVED, "MANUAL")
        }
        val dupClusters = repo.detectDuplicateClusters(projectV1.id)
        assertTrue(dupClusters.isNotEmpty())

        // Tone check catches colloquial usage when FUSHA_CLEAR is active
        val openSayEntry = entriesV1.first { it.filePath.endsWith("MainUI.lua") && it.sourceText == "Open" }
        repo.updateManualTranslation(openSayEntry.id, "عشان تفتح", TranslationStatus.AUTO_TRANSLATED, "MANUAL")
        val toneReport = repo.analyzeToneConsistency(projectV1.id, ArabicStyleMode.FUSHA_CLEAR)
        assertTrue("Tone analyzer should flag colloquial word under FUSHA_CLEAR", toneReport.inconsistentEntries.any { it.first == openSayEntry.id })

        // 8. Single-Operation Recovery & Provenance Tracking
        // Perform 3 distinct edits on 3 entries, then revert ONLY operation #2
        val eA = entriesV1.first { it.sourceText == "Carry Weight" }
        val eB = entriesV1.first { it.sourceText == "Survival Setup" }
        val eC = entriesV1.first { it.sourceText == "Press E to interact" }
        repo.updateManualTranslation(eA.id, "وزن الحمل", TranslationStatus.APPROVED, "MANUAL")
        repo.updateManualTranslation(eB.id, "إعدادات البقاء القديمة", TranslationStatus.APPROVED, "MANUAL")
        repo.updateManualTranslation(eB.id, "إعدادات البقاء المعدلة", TranslationStatus.APPROVED, "MANUAL")
        repo.updateManualTranslation(eC.id, "اضغط E للتفاعل", TranslationStatus.APPROVED, "MANUAL")

        val opsBeforeRevert = db.operationRecordDao().getForProject(projectV1.id)
        val opForBSecond = opsBeforeRevert.first { it.entryId == eB.id && it.afterSnapshot == "إعدادات البقاء المعدلة" }
        val revertedOk = repo.revertSingleOperation(projectV1.id, opForBSecond.id)
        assertTrue(revertedOk)

        val reloadedA = db.translationEntryDao().getEntryById(eA.id)!!
        val reloadedB = db.translationEntryDao().getEntryById(eB.id)!!
        val reloadedC = db.translationEntryDao().getEntryById(eC.id)!!
        assertEquals("وزن الحمل", reloadedA.translatedText)
        assertEquals("إعدادات البقاء القديمة", reloadedB.translatedText)
        assertEquals("اضغط E للتفاعل", reloadedC.translatedText)

        val provenance = db.translationProvenanceDao().getForProject(projectV1.id)
        assertTrue("Provenance records must be persisted", provenance.isNotEmpty())

        // 9. Terminology Consistency + Preview Sandbox
        val clusters = repo.buildTerminologyClusters(projectV1.id)
        assertTrue(clusters.isNotEmpty())
        val invClusters = clusters.filter { it.displaySource == "Inventory" }
        assertTrue("Context-aware terminology should separate differing UI roles cleanly", invClusters.isNotEmpty())
        for (invCluster in invClusters) {
            repo.applyApprovedTerminology(projectV1.id, invCluster, "قائمة الجرد")
            invCluster.matchingEntryIds.forEach { eid ->
                assertEquals("قائمة الجرد", db.translationEntryDao().getEntryById(eid)?.translatedText)
            }
        }
        invEntries.forEach { ie ->
            assertEquals("قائمة الجرد", db.translationEntryDao().getEntryById(ie.id)?.translatedText)
        }

        val sandbox = repo.buildPreviewSandbox(projectV1.id)
        assertTrue(sandbox.items.isNotEmpty())
        assertTrue(sandbox.disclaimerAr.contains("تقديرية"))

        // 10. Runtime Log Diagnostics (imports sample console.txt + honest Android isolation disclosure)
        val sampleLog = """
            LOG : General, 100> Translation key not found: UI_Missing_Prompt
            ERROR: General, 101> Exception in media/lua/client/MainUI.lua:12 attempted index: nil
            WARN : UI, 102> missing glyph ???? in Arabic font
        """.trimIndent()
        val runtimeDiag = repo.analyzeRuntimeLog(projectV1.id, sampleLog)
        assertEquals(1, runtimeDiag.missingKeysCount)
        assertEquals(1, runtimeDiag.luaExceptionsCount)
        assertTrue(runtimeDiag.platformLimitationNoteAr.contains("Android"))
        assertTrue(runtimeDiag.findings.any { it.linkedModFile.contains("MainUI.lua") })

        // 11. Mod Update Intelligence & Semantic Change Detector
        val semFlip = SemanticChangeDetector.compare("Cannot open locked door", "Can open unlocked door")
        assertTrue(semFlip.meaningFlipped && semFlip.polarityChanged)

        val updateOutcome = repo.compareWithUpdatedZipFile(projectV1.id, v2Zip, v2Zip.name)
        val diff = updateOutcome.diffReport
        assertEquals(1, diff.newCount) // UI_New_Feature
        assertEquals(1, diff.semanticFlipCount) // Cannot -> Can open unlocked door
        assertTrue("Should preserve Inventory translation", diff.unchangedPreservedCount >= 1)
        assertTrue(diff.deletedCount >= 1)

        val v2Entries = db.translationEntryDao().getEntriesForProject(updateOutcome.newProject.id)
        val v2Inv = v2Entries.first { it.keyName == "UI_Inv_Label" }
        assertEquals("قائمة الجرد", v2Inv.translatedText)
        val v2Door = v2Entries.first { it.keyName == "UI_Door_Warning" }
        assertTrue("Flipped semantic string must be cleared for retranslation", v2Door.translatedText.isBlank())

        // 12. Evidence Checker + Integrity Guard + Resource Profiler + Fuzz Suite
        // Complete v2 remaining strings so we verify Evidence Checker checks and transitions cleanly
        val evidenceBefore = repo.evaluateTranslationEvidence(updateOutcome.newProject.id, PzArabicCodeMode.AUTO)
        assertEquals(EvidenceVerdict.FAILED, evidenceBefore.overallVerdict)

        for (e in v2Entries) {
            if (e.translatedText.isBlank()) {
                repo.updateManualTranslation(e.id, "ترجمة عربية نظيفة", TranslationStatus.APPROVED, "MANUAL")
            }
        }
        val evidenceAfter = repo.evaluateTranslationEvidence(updateOutcome.newProject.id, PzArabicCodeMode.AUTO)
        assertFalse(evidenceAfter.overallVerdict == EvidenceVerdict.FAILED)

        val integrity = repo.buildIntegritySnapshot(projectV1.id)
        assertTrue(integrity.snapshotCount > 0)

        val (profileSnap, _) = repo.profileAndCleanResources(projectV1.id, cleanTempCache = false)
        assertTrue(profileSnap.maxHeapMb > 0.0)

        val fuzzReport = repo.runParserFuzzSuite()
        assertEquals(10, fuzzReport.totalCases)
        assertEquals("All 10 fuzz cases must pass: ${fuzzReport.results.filter { !it.passed }}", 0, fuzzReport.failedCases)

        // 13. Community Extension SDK security & working sample extensions
        val badDexResult = CommunityExtensionRegistry.registerExtractor(
            object : ModExtractorExtension {
                override val manifest = ExtensionManifest(
                    id = "evil_dex_loader.dex",
                    nameAr = "إضافة خبيثة",
                    version = "1.0",
                    author = "bad",
                    capabilities = setOf(ExtensionCapability.READ_ONLY_EXTRACTOR),
                    descriptionAr = "loads .dex"
                )
                override fun supportsFile(relativePath: String) = false
                override fun extractStrings(relativePath: String, content: String) = emptyList<String>()
            }
        )
        assertFalse("Executable/DCL extension must be rejected", badDexResult.accepted)
        val renpyExt = CommunityExtensionRegistry.listRegistered().firstOrNull { it.manifest.id == "renpy_rpy_extractor" }
        assertNotNull(renpyExt)
        val corruptFlagged = CommunityExtensionRegistry.runEnabledValidators(
            listOf(
                TranslationEntryEntity(
                    id = 999L,
                    projectId = "p",
                    entryUid = "u",
                    memoryKey = "k",
                    filePath = "a.txt",
                    kind = "TRANSLATE",
                    format = "LUA_SHORT",
                    startOffset = 0,
                    endOffset = 1,
                    rawToken = "\"Test\"",
                    sourceText = "Test",
                    translatedText = "???",
                    status = TranslationStatus.AUTO_TRANSLATED.name
                )
            )
        )
        assertEquals(1, corruptFlagged.size)

        // 14. Export actual ZIP + ReleasePackageVerifier + HTML / PDF / JSON reports
        val exportReport = repo.exportProjectZip(
            projectId = updateOutcome.newProject.id,
            options = ExportOptions(allowPartial = true, createArabicFolder = true, generateLanguageTxt = true)
        )
        assertTrue(exportReport.zipIntegrityVerified)
        val pkgVerification = repo.verifyReleasePackageZip(
            projectId = updateOutcome.newProject.id,
            zipFile = exportReport.outputZipFile,
            options = ExportOptions(allowPartial = true, createArabicFolder = true, generateLanguageTxt = true),
            resolvedArabicCode = "AR"
        )
        assertTrue(pkgVerification.verified)
        assertTrue(pkgVerification.hasArabicFolder)
        assertTrue(pkgVerification.hasLanguageTxt)
        assertEquals(pkgVerification.entryCount, pkgVerification.crcVerifiedCount)

        val htmlReport = repo.buildHtmlProjectReport(updateOutcome.newProject.id, exportReport, evidenceAfter, pkgVerification)
        assertTrue(htmlReport.contains("dir=\"rtl\""))
        assertTrue(htmlReport.contains("SurvivalPlus"))

        val pdfBytes = repo.buildPdfProjectReport(updateOutcome.newProject.id, exportReport, evidenceAfter, pkgVerification)
        val pdfHeader = String(pdfBytes.copyOfRange(0, minOf(5, pdfBytes.size)), StandardCharsets.US_ASCII)
        assertEquals("%PDF-", pdfHeader)
        assertTrue(pdfBytes.size > 400)

        val jsonReport = repo.buildExtendedJsonReport(updateOutcome.newProject.id, exportReport, evidenceAfter, pkgVerification, integrity)
        assertTrue(jsonReport.contains("releaseZipVerified"))
        assertTrue(jsonReport.contains("evidenceVerdict"))
    }

    @Test
    fun `compose ui navigates across all new advanced analysis, pro tools, evidence, html and pdf panels`() {
        composeRule.waitForIdle()
        // Load Demo Mod
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("load_demo_mod_button").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("goto_files_analysis_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("goto_files_analysis_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // 1. Open Files -> Advanced Intelligence Tab -> Run deep 15-engine scan
        composeRule.onNodeWithTag("tab_files_intelligence").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_advanced_mod_scan_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("adv_section_chip_1").performClick()
        composeRule.waitForIdle()

        // 2. Open Quality & Export -> Pro Tools Tab -> Run Fuzz Suite
        composeRule.onNodeWithTag("nav_bar_quality_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tab_pro_tools").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pro_tool_chip_5").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_fuzz_suite_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // 3. Open Reports -> Verify Evidence Checker + HTML + PDF export buttons exist
        composeRule.onNodeWithTag("topbar_reports_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reports_lazy_column").performScrollToNode(hasTestTag("run_evidence_check_button"))
        composeRule.onNodeWithTag("run_evidence_check_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reports_lazy_column").performScrollToNode(hasTestTag("export_report_html_button"))
        composeRule.onNodeWithTag("export_report_html_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_report_pdf_button").assertIsDisplayed()
    }
}
