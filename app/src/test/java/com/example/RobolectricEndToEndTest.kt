package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.zip.ExportOptions
import com.example.data.local.AppDatabase
import com.example.data.repository.ModTranslatorRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class RobolectricEndToEndTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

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
    fun `full workflow import demo, translate, backup, restore, reject wrong mod, export and verify zip crc32`() = runBlocking {
        val repo = ModTranslatorRepository(context, db)

        // 1. Import Demo Mod
        val project = repo.importDemoMod { }
        val entriesBefore = db.translationEntryDao().getEntriesForProject(project.id)
        assertTrue(entriesBefore.isNotEmpty())

        // 2. Manual / engine translation updates
        for (e in entriesBefore) {
            if (e.translatedText.isBlank()) {
                val safeTr = when (e.sourceText) {
                    "Inventory" -> "المخزون"
                    "Bandage" -> "ضمادة"
                    else -> e.sourceText
                        .replace("Hello survivor", "مرحباً أيها الناجي")
                        .replace("Welcome to the demo mod", "مرحباً بك في المود التجريبي")
                }
                val finalTr = if (safeTr.any { it in '\u0600'..'\u06FF' }) safeTr else "عربي: $safeTr"
                repo.updateManualTranslation(e.id, finalTr)
            }
        }

        // 3. Export CSV & re-import
        val csv = repo.exportCsvString(project.id)
        val csvSummary = repo.importCsvString(project.id, csv)
        assertEquals(0, csvSummary.identityMismatches)

        // 4. Session backup & restore + reject mismatched archive fingerprint
        val sessionBackup = repo.exportSessionBackupJsonString(project.id)
        val restored = repo.restoreSessionBackupJsonString(project.id, sessionBackup)
        assertEquals(entriesBefore.size, restored.appliedUpdates.size)
        assertEquals(0, restored.invalidRows)

        val fakeOtherProject = project.copy(id = "other_id", fingerprint = "different_fp_999")
        db.modProjectDao().upsertProject(fakeOtherProject)
        val wrongRestore = runCatching { repo.restoreSessionBackupJsonString(fakeOtherProject.id, sessionBackup) }
        assertTrue(wrongRestore.isFailure)

        // 5. Export ZIP with AR folder + safe AR merge + CRC32 verification
        val exportReport = repo.exportProjectZip(
            projectId = project.id,
            options = ExportOptions(allowPartial = true, createArabicFolder = true)
        )
        assertTrue(exportReport.zipIntegrityVerified)
        assertTrue(exportReport.outputZipFile.exists())
        assertTrue(exportReport.outputFileCount >= exportReport.originalFileCount)

        ZipFile(exportReport.outputZipFile).use { zip ->
            val arIgui = zip.getEntry("media/lua/shared/Translate/AR/IGUI_AR.txt")
            val arTooltip = zip.getEntry("media/lua/shared/Translate/AR/Tooltip_AR.txt")
            val origEn = zip.getEntry("media/lua/shared/Translate/EN/IGUI_EN.txt")
            assertTrue(arIgui != null)
            assertTrue(arTooltip != null)
            assertTrue(origEn != null)
            val arText = zip.getInputStream(arIgui).bufferedReader().readText()
            // Existing Arabic value "المخزون" must be preserved!
            assertTrue(arText.contains("المخزون"))
        }

        // 6. Comprehensive report generation
        val compReport = repo.buildComprehensiveReport(project.id, exportReport)
        assertTrue(compReport.toJsonString().contains(project.fingerprint))
        assertTrue(compReport.toPlainText().contains("تقرير التعريب الشامل"))
    }

    @Test
    fun `compose ui navigates home, import, loads demo mod and displays translated workspace`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_import_mod_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("load_demo_mod_button").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("goto_translate_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("goto_translate_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("start_api_translation_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("translation_search_input").performScrollTo().assertIsDisplayed()

        // Verify SettingsScreen requires NO API key input and exposes Google Translate batch settings
        composeRule.onNodeWithTag("topbar_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_batch_size_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_delay_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_apikey_input").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_endpoint_input").assertDoesNotExist()
    }

    @Test
    fun `repository imports real nested PZ mod zip and makes all subdirectory entries reviewable`() = runBlocking {
        val repo = ModTranslatorRepository(context, db)
        val zipFile = File(context.cacheDir, "test_nested_pz.zip")
        java.util.zip.ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("Contents/mods/NestedMod/mod.info"))
            zos.write("name=NestedMod\ndescription=Deep folder survival mod\n".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("Contents/mods/NestedMod/media/lua/shared/Translate/EN/UI_EN.txt"))
            zos.write("""UI_EN = { UI_Nested_Title = "Nested Options" }""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("Contents/mods/NestedMod/media/lua/client/ClientUI.lua"))
            zos.write("""player:Say("Subfolder dialogue line")""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("Contents/mods/NestedMod/media/scripts/bag.json"))
            zos.write("""{"displayName":"Tactical Backpack"}""".toByteArray())
            zos.closeEntry()
        }

        try {
            val project = repo.importZipFileInternal(zipFile, "test_nested_pz.zip") {}
            assertEquals(4, project.totalFiles)
            val entries = db.translationEntryDao().getEntriesForProject(project.id)
            val sources = entries.map { it.sourceText }
            assertTrue(sources.contains("Deep folder survival mod"))
            assertTrue(sources.contains("Nested Options"))
            assertTrue(sources.contains("Subfolder dialogue line"))
            assertTrue(sources.contains("Tactical Backpack"))
        } finally {
            zipFile.delete()
        }
    }
}
