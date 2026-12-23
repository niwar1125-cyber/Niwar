package com.example

import com.example.core.parsers.CsvModParser
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.IniConfigParser
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.SpanEdit
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.XmlModParser
import com.example.core.zip.DemoModGenerator
import com.example.core.zip.ZipEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipAndParsersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `zip engine handles small, nested, Arabic filenames, binary files, and prevents zip slip`() {
        val zipFile = tempFolder.newFile("nested_arabic.zip")
        val binaryBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("media/lua/shared/Translate/EN/IGUI_EN.txt"))
            zos.write("""IGUI_EN = { IGUI_Test = "Hello" }""".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("media/مجلد_عربي/ملف_تجربة.txt"))
            zos.write("نص عربي".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("media/textures/icon.png"))
            zos.write(binaryBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("media/custom.xyz"))
            zos.write("unsupported data".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val workspace = tempFolder.newFolder("ws1")
        val res = ZipEngine.extractArchive(zipFile, "nested_arabic.zip", workspace)
        assertEquals(4, res.entries.size)
        assertTrue(File(workspace, "media/مجلد_عربي/ملف_تجربة.txt").exists())
        assertTrue(File(workspace, "media/textures/icon.png").readBytes().contentEquals(binaryBytes))

        // Corrupted ZIP detection
        val corruptZip = tempFolder.newFile("corrupt.zip")
        corruptZip.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val corruptRes = runCatching { ZipEngine.extractArchive(corruptZip, "corrupt.zip", tempFolder.newFolder("ws_corrupt")) }
        assertTrue(corruptRes.isFailure)

        // ZIP Slip detection
        val slipZip = tempFolder.newFile("slip.zip")
        ZipOutputStream(slipZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../../evil.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val slipRes = runCatching { ZipEngine.extractArchive(slipZip, "slip.zip", tempFolder.newFolder("ws_slip")) }
        assertTrue(slipRes.isFailure)
    }

    @Test
    fun `zip engine extracts large archive with 300 files across folders`() {
        val largeZip = tempFolder.newFile("large_mod.zip")
        ZipOutputStream(largeZip.outputStream()).use { zos ->
            for (i in 1..300) {
                zos.putNextEntry(ZipEntry("media/lua/shared/dir_${i % 10}/file_$i.lua"))
                zos.write("""local tooltip = "Item tooltip $i"""".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        val ws = tempFolder.newFolder("ws_large")
        val res = ZipEngine.extractArchive(largeZip, "large_mod.zip", ws)
        assertEquals(300, res.entries.size)
    }

    @Test
    fun `lua parser handles comments, quotes, long brackets, getText exclusion, and span edits`() {
        val lua = """
            -- comment with "ignored text"
            --[[ multiline comment
                 local description = "also ignored"
            ]]
            require("ISUI/ISPanel")
            local function test(player)
                local key = getText("IGUI_Demo_Welcome")
                player:Say("Hello survivor %1${'$'}s")
                local tooltip = 'Press "E" to open'
                local description = [[
            Line one
            Line two]]
                print("internal_debug_log")
            end
        """.trimIndent()

        val extracted = LuaParser.extract("media/lua/client/Test.lua", lua, FileKind.LUA)
        val texts = extracted.map { it.sourceText }
        assertTrue(texts.contains("Hello survivor %1\$s"))
        assertTrue(texts.contains("""Press "E" to open"""))
        assertTrue(texts.any { it.contains("Line one") && it.contains("Line two") })
        assertFalse(texts.contains("ISUI/ISPanel"))
        assertFalse(texts.contains("IGUI_Demo_Welcome"))
        assertFalse(texts.contains("internal_debug_log"))

        val refs = LuaParser.scanGetTextCalls(lua, "media/lua/client/Test.lua")
        assertEquals(1, refs.size)
        assertEquals("IGUI_Demo_Welcome", refs[0].key)

        // Apply span edits and validate resulting Lua syntax
        val edits = extracted.map {
            SpanEdit(
                start = it.startOffset,
                end = it.endOffset,
                original = it.rawToken,
                replacement = TranslatabilityRules.encodeTranslation(it.format, "ترجمة ${it.sourceText}", it.quoteChar)
            )
        }
        val editedLua = TranslatabilityRules.applySpanEdits(lua, edits)
        assertTrue(LuaParser.validateSyntax(editedLua).isSuccess)
        assertTrue(editedLua.contains("""require("ISUI/ISPanel")"""))
        assertTrue(editedLua.contains("""getText("IGUI_Demo_Welcome")"""))
    }

    @Test
    fun `json, xml, ini, and csv parsers extract translatable values and preserve structure`() {
        val json = """{"id":"item_1","displayName":"Wooden Plank","count":5,"ok":true,"description":"A sturdy \"plank\""}"""
        val jsonItems = JsonModParser.extract("items.json", json)
        assertEquals(listOf("Wooden Plank", """A sturdy "plank""""), jsonItems.map { it.sourceText })
        val editedJson = TranslatabilityRules.applySpanEdits(
            json,
            jsonItems.map { SpanEdit(it.startOffset, it.endOffset, it.rawToken, TranslatabilityRules.encodeTranslation(it.format, "لوح خشبي")) }
        )
        assertTrue(JsonModParser.validateSyntax(editedJson).isSuccess)

        val xml = """<panel id="main" title="Survivor &amp; Gear"><label text="Health &lt; 100%"/></panel>"""
        val xmlItems = XmlModParser.extract("ui.xml", xml)
        assertEquals(listOf("Survivor & Gear", "Health < 100%"), xmlItems.map { it.sourceText })
        val editedXml = TranslatabilityRules.applySpanEdits(
            xml,
            xmlItems.map { SpanEdit(it.startOffset, it.endOffset, it.rawToken, TranslatabilityRules.encodeTranslation(it.format, "الصحة < 100%", it.quoteChar)) }
        )
        assertTrue(XmlModParser.validateSyntax(editedXml).isSuccess)

        val ini = "# header\nname=DemoMod\ndescription=A great survival mod\nmax=10\n"
        val iniItems = IniConfigParser.extract("mod.info", ini, FileKind.INFO)
        assertEquals(listOf("A great survival mod"), iniItems.map { it.sourceText })

        val csv = "id,label,description\nplank,\"Wooden, Plank\",\"Line 1\nLine 2\"\n"
        val csvItems = CsvModParser.extract("data.csv", csv)
        assertEquals(listOf("Wooden, Plank", "Line 1\nLine 2"), csvItems.map { it.sourceText })
    }

    @Test
    fun `translate txt detects duplicates, missing keys, and safely merges existing AR`() {
        val en = """
            IGUI_EN = {
                IGUI_Existing = "Inventory",
                IGUI_New = "Wooden Plank",
                IGUI_Dup = "Take",
                IGUI_Dup = "Take",
            }
        """.trimIndent()
        val (keys, dupes) = TranslateTxtParser.parseKeysWithDuplicates(en)
        assertEquals(setOf("IGUI_Existing", "IGUI_New", "IGUI_Dup"), keys)
        assertEquals(listOf("IGUI_Dup"), dupes)

        val existingAr = """
            IGUI_AR = {
                IGUI_Existing = "المخزون المحفوظ يدوياً",
            }
        """.trimIndent()
        val incomingAr = """
            IGUI_AR = {
                IGUI_Existing = "ترجمة جديدة متعارضة",
                IGUI_New = "لوح خشبي",
            }
        """.trimIndent()

        // Safe merge preserves existing AR value and adds missing key
        val merged = TranslateTxtParser.mergeArabicTranslate(existingAr, incomingAr, overwriteExisting = false)
        assertEquals(1, merged.added)
        assertEquals(0, merged.updated)
        assertEquals(listOf("IGUI_Existing"), merged.conflictKeys)
        assertTrue(merged.content.contains("المخزون المحفوظ يدوياً"))
        assertTrue(merged.content.contains("""IGUI_New = "لوح خشبي","""))
        assertTrue(LuaParser.validateSyntax(merged.content).isSuccess)
    }

    @Test
    fun `demo mod audit finds localization keys cleanly`() {
        val demoZip = tempFolder.newFile("demo.zip")
        DemoModGenerator.createDemoModZip(demoZip)
        val ws = tempFolder.newFolder("ws_demo")
        val imported = ZipEngine.extractArchive(demoZip, "demo.zip", ws)
        val pairs = imported.entries.map { it.relativePath to File(ws, it.relativePath) }
        val audit = FileAnalyzer.auditLocalization(pairs)
        assertTrue(audit.translationKeyCount >= 9)
        assertEquals(0, audit.missingReferences.size)
    }

    @Test
    fun `zip engine and analyzer handle nested PZ mod, backslash dirs, and Windows-1252 text`() {
        val pzZip = tempFolder.newFile("real_pz_mod.zip")
        val win1252 = java.nio.charset.Charset.forName("windows-1252")
        ZipOutputStream(pzZip.outputStream()).use { zos ->
            // Explicit directory entries including backslash & root dot
            zos.putNextEntry(ZipEntry("./"))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("Contents\\mods\\CheatMenuPZ\\"))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("Contents\\mods\\CheatMenuPZ\\mod.info"))
            zos.write("name=CheatMenuPZ\ndescription=Cheat Menu mod with Windows\u2019 quote\n".toByteArray(win1252))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("Contents/mods/CheatMenuPZ/media/lua/shared/Translate/EN/IGUI_EN.txt"))
            zos.write("""IGUI_EN = { IGUI_CM_Title = "Cheat Menu Options" }""".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("Contents/mods/CheatMenuPZ/media/lua/client/Main.lua"))
            zos.write(
                """
                local function greet(player)
                    player:Say("You’re ready to play!")
                    local tooltip = "Enable god mode"
                end
                """.trimIndent().toByteArray(win1252)
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("Contents/mods/CheatMenuPZ/media/scripts/items.json"))
            zos.write("""{"id":"cm_wand","displayName":"Admin Wand"}""".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("Contents/mods/CheatMenuPZ/media/ui/panel.xml"))
            zos.write("""<panel title="Cheat Controls"><label text="Spawn Items"/></panel>""".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val ws = tempFolder.newFolder("ws_real_pz")
        val result = ZipEngine.extractArchive(pzZip, "real_pz_mod.zip", ws)
        assertEquals(5, result.entries.size)
        assertTrue(result.entries.any { it.relativePath == "Contents/mods/CheatMenuPZ/mod.info" })
        assertTrue(result.entries.any { it.relativePath == "Contents/mods/CheatMenuPZ/media/lua/client/Main.lua" })

        val extractedTexts = result.entries.flatMap { meta ->
            FileAnalyzer.analyzeFile(meta.relativePath, File(ws, meta.relativePath), meta.crc32).second
        }.map { it.sourceText }

        assertTrue(extractedTexts.contains("Cheat Menu mod with Windows’ quote"))
        assertTrue(extractedTexts.contains("Cheat Menu Options"))
        assertTrue(extractedTexts.contains("You’re ready to play!"))
        assertTrue(extractedTexts.contains("Enable god mode"))
        assertTrue(extractedTexts.contains("Admin Wand"))
        assertTrue(extractedTexts.contains("Cheat Controls"))
        assertTrue(extractedTexts.contains("Spawn Items"))
    }
}
