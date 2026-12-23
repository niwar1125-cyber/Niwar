package com.example.core.zip

import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.SpanEdit
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslateTxtParser
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile as CommonsZipFile
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

data class ExportTranslationItem(
    val filePath: String,
    val kind: FileKind,
    val format: com.example.core.parsers.StringFormat,
    val startOffset: Int,
    val endOffset: Int,
    val rawToken: String,
    val sourceText: String,
    val translatedText: String,
    val quoteChar: Char
)

data class ExportOptions(
    val allowPartial: Boolean = false,
    val createArabicFolder: Boolean = true,
    val overwriteExistingArabicConflicts: Boolean = false,
    val shapeArabicForGame: Boolean = false,
    val visualRtlForGame: Boolean = true,
    val arabicCodeMode: PzArabicCodeMode = PzArabicCodeMode.AUTO,
    val generateLanguageTxt: Boolean = true,
    val externalizeLuaStringsToTranslate: Boolean = true
)

data class ExportReport(
    val outputZipFile: File,
    val originalFileCount: Int,
    val outputFileCount: Int,
    val modifiedDirectFiles: Int,
    val newArabicFiles: Int,
    val mergedArabicFiles: Int,
    val mergedKeysUpdated: Int,
    val mergedKeysAdded: Int,
    val arConflictsCount: Int,
    val arConflictDetails: List<String>,
    val appliedTranslationsCount: Int,
    val remainingUntranslatedCount: Int,
    val preflightCheckedFiles: Int,
    val zipIntegrityVerified: Boolean,
    val logs: List<String>,
    val resolvedArabicCode: String = "AR",
    val languageTxtFilesCount: Int = 0,
    val codePreservationVerified: Boolean = true,
    val diffAuditSummary: String = "",
    val externalizedLuaKeysCount: Int = 0
)

object ZipExporter {

    private val LUA_FUNCTION_DECL = Regex("""\bfunction\b""")
    private val LUA_REQUIRE_CALL = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")
    private val CORRUPT_QMARK_RUN = Regex("""\?{2,}""")

    fun exportProject(
        originalWorkspaceDir: File,
        originalFiles: List<String>,
        items: List<ExportTranslationItem>,
        outputZipFile: File,
        options: ExportOptions,
        placeholderChecker: (source: String, translated: String) -> Boolean
    ): ExportReport {
        val logs = mutableListOf<String>()
        require(originalWorkspaceDir.exists()) { "مجلد عمل المشروع غير موجود." }
        require(originalFiles.isNotEmpty()) { "لا توجد ملفات أصلية للتصدير." }

        val langProfile = PzLanguageDetector.analyze(
            relativePaths = originalFiles,
            workspaceDir = originalWorkspaceDir,
            mode = options.arabicCodeMode
        )
        val resolvedCode = langProfile.resolvedArabicCode
        logs.add("نظام اللغة المكتشف: ${langProfile.detectionSummaryAr}")

        val translatedItems = items.filter { it.translatedText.isNotBlank() }
        val untranslatedCount = items.size - translatedItems.size
        require(translatedItems.isNotEmpty()) { "لا توجد أي نصوص مترجمة للتصدير." }
        if (untranslatedCount > 0 && !options.allowPartial) {
            throw IllegalStateException("يوجد $untranslatedCount نصاً غير مترجم. أكملها أو فعّل خيار التصدير الجزئي.")
        }

        for (item in translatedItems) {
            require(!placeholderChecker(item.sourceText, item.translatedText)) {
                "يوجد اختلاف في الرموز المحمية في الملف ${item.filePath}. أصلحها قبل التصدير."
            }
        }

        val groupedByPath = translatedItems.groupBy { it.filePath }
        val overrides = linkedMapOf<String, ByteArray>()
        val originalPathSet = originalFiles.toSet()
        val originalToArabicTargetMap = linkedMapOf<String, String>()
        val externalEnByRoot = linkedMapOf<String, LinkedHashMap<String, String>>()
        val externalArByRoot = linkedMapOf<String, LinkedHashMap<String, String>>()
        val externalizedKeysByLuaFile = linkedMapOf<String, MutableSet<String>>()

        val isPzMod = langProfile.translateRoots.isNotEmpty() ||
            originalFiles.any {
                val n = it.replace('\\', '/')
                n.contains("media/lua/", ignoreCase = true) ||
                    n.substringAfterLast('/').equals("mod.info", ignoreCase = true)
            }

        var modifiedDirectFiles = 0
        var newArabicFiles = 0
        var mergedArabicFiles = 0
        var mergedKeysUpdated = 0
        var mergedKeysAdded = 0
        var externalizedLuaKeysCount = 0
        val arConflictDetails = mutableListOf<String>()

        for ((path, fileItems) in groupedByPath) {
            val origFile = File(originalWorkspaceDir, path)
            require(origFile.exists()) { "الملف الأصلي مفقود: $path" }
            val sourceText = FileAnalyzer.decodeModTextWithFallback(origFile.readBytes())
            val allTranslate = fileItems.all { it.kind == FileKind.TRANSLATE }
            val anyLua = fileItems.any { it.kind == FileKind.LUA }

            val directEdits = fileItems.map { item ->
                val allowLegacyShaping = options.shapeArabicForGame &&
                    (item.kind == FileKind.TRANSLATE || item.kind == FileKind.LUA)
                val finalText = if (allowLegacyShaping) {
                    com.example.core.arabic.ArabicPzShaper.prepareForProjectZomboid(
                        text = item.translatedText,
                        visualRtlForLtrRenderer = options.visualRtlForGame
                    )
                } else {
                    com.example.core.arabic.ArabicPzShaper.unshapeToStandardArabic(item.translatedText)
                }
                SpanEdit(
                    start = item.startOffset,
                    end = item.endOffset,
                    original = item.rawToken,
                    replacement = TranslatabilityRules.encodeTranslation(item.format, finalText, item.quoteChar)
                )
            }
            val directEditedText = TranslatabilityRules.applySpanEdits(sourceText, directEdits)

            // Guard against injected Lua function declarations before externalization
            if (anyLua && path.endsWith(".lua", ignoreCase = true)) {
                val origFuncs = LUA_FUNCTION_DECL.findAll(sourceText).count()
                val directFuncs = LUA_FUNCTION_DECL.findAll(directEditedText).count()
                require(origFuncs == directFuncs) {
                    "$path: تغير عدد دوال Lua ($origFuncs ⇢ $directFuncs) — أُوقف التصدير لحماية الكود."
                }
            }

            val normPath = path.replace('\\', '/')
            val shouldExternalizeLua = anyLua &&
                path.endsWith(".lua", ignoreCase = true) &&
                !TranslateTxtParser.isTranslatePath(normPath) &&
                options.externalizeLuaStringsToTranslate &&
                options.createArabicFolder &&
                isPzMod &&
                normPath.contains("media/lua/", ignoreCase = true)

            val editedText = if (shouldExternalizeLua) {
                val luaIdx = normPath.indexOf("media/lua/", ignoreCase = true)
                val translateRoot = if (luaIdx >= 0) {
                    normPath.substring(0, luaIdx) + "media/lua/shared/Translate"
                } else {
                    langProfile.translateRoots.firstOrNull()?.translateBasePath ?: "media/lua/shared/Translate"
                }
                val keySetForFile = externalizedKeysByLuaFile.getOrPut(path) { linkedSetOf() }
                val arBucket = externalArByRoot.getOrPut(translateRoot) { linkedMapOf() }
                val enBucket = externalEnByRoot.getOrPut(translateRoot) { linkedMapOf() }

                val luaEdits = fileItems.map { item ->
                    val normalizedOrShaped = if (options.shapeArabicForGame) {
                        com.example.core.arabic.ArabicPzShaper.prepareForProjectZomboid(
                            text = item.translatedText,
                            visualRtlForLtrRenderer = options.visualRtlForGame
                        )
                    } else {
                        com.example.core.arabic.ArabicPzShaper.unshapeToStandardArabic(item.translatedText)
                    }
                    val hasNonAscii = normalizedOrShaped.any { it.code > 0x7F }
                    val safeExpr = LuaParser.isSafeLuaExpressionPosition(sourceText, item.startOffset, item.endOffset)
                    if (hasNonAscii && safeExpr) {
                        val key = buildDeterministicLuaKey(normPath, item.startOffset)
                        keySetForFile.add(key)
                        arBucket[key] = normalizedOrShaped
                        enBucket[key] = item.sourceText
                        externalizedLuaKeysCount++
                        SpanEdit(
                            start = item.startOffset,
                            end = item.endOffset,
                            original = item.rawToken,
                            replacement = LuaParser.buildLuaGetTextReplacement(sourceText, item.startOffset, key)
                        )
                    } else {
                        SpanEdit(
                            start = item.startOffset,
                            end = item.endOffset,
                            original = item.rawToken,
                            replacement = TranslatabilityRules.encodeTranslation(item.format, normalizedOrShaped, item.quoteChar)
                        )
                    }
                }
                TranslatabilityRules.applySpanEdits(sourceText, luaEdits)
            } else {
                directEditedText
            }

            if (allTranslate && options.createArabicFolder) {
                val targetArPath = TranslateTxtParser.getArabicTranslatePath(path, resolvedCode)
                val localizedAr = TranslateTxtParser.renameEnglishTableToArabic(editedText, resolvedCode)
                originalToArabicTargetMap[targetArPath] = path
                val existingArBytes = overrides[targetArPath]
                    ?: if (targetArPath in originalPathSet) File(originalWorkspaceDir, targetArPath).readBytes() else null

                if (existingArBytes != null) {
                    val existingArText = FileAnalyzer.decodeModTextWithFallback(existingArBytes)
                    val merged = TranslateTxtParser.mergeArabicTranslate(
                        existingArabic = existingArText,
                        incomingTranslated = localizedAr,
                        overwriteExisting = options.overwriteExistingArabicConflicts,
                        targetCode = resolvedCode
                    )
                    overrides[targetArPath] = merged.content.toByteArray(StandardCharsets.UTF_8)
                    mergedArabicFiles++
                    mergedKeysUpdated += merged.updated
                    mergedKeysAdded += merged.added
                    if (merged.conflictKeys.isNotEmpty()) {
                        arConflictDetails.add("$targetArPath: ${merged.conflictKeys.joinToString(", ")}")
                    }
                    logs.add("دمج $resolvedCode آمن: $targetArPath (مضاف ${merged.added}، محدث ${merged.updated}، محفوظ ${merged.retained})")
                } else {
                    overrides[targetArPath] = localizedAr.toByteArray(StandardCharsets.UTF_8)
                    newArabicFiles++
                    logs.add("إنشاء ملف $resolvedCode جديد: $targetArPath (مع إبقاء $path)")
                }
            } else {
                overrides[path] = editedText.toByteArray(StandardCharsets.UTF_8)
                modifiedDirectFiles++
                val extSuffix = externalizedKeysByLuaFile[path]?.size?.takeIf { it > 0 }?.let {
                    " (تم تحويل $it نصاً إلى getText لحمايتها من تشويه Kahlua)"
                }.orEmpty()
                logs.add("تعديل ملف مباشر: $path (${fileItems.size} نصاً)$extSuffix")
            }
        }

        // Write/merge externalized Lua UI strings into <translateRoot>/<AR|ARB>/UI_<AR|ARB>.txt and EN/UI_EN.txt
        for ((translateRoot, arEntries) in externalArByRoot) {
            if (arEntries.isEmpty()) continue
            val uiArPath = "$translateRoot/$resolvedCode/UI_${resolvedCode}.txt"
            val existingArText = overrides[uiArPath]?.let { FileAnalyzer.decodeModTextWithFallback(it) }
                ?: if (uiArPath in originalPathSet) {
                    FileAnalyzer.decodeModTextWithFallback(File(originalWorkspaceDir, uiArPath).readBytes())
                } else null
            val updatedAr = TranslateTxtParser.appendKeysToTranslateTable(
                existingContent = existingArText,
                tableName = "UI_$resolvedCode",
                entries = arEntries,
                overwriteExisting = true
            )
            overrides[uiArPath] = updatedAr.toByteArray(StandardCharsets.UTF_8)
            if (existingArText == null) newArabicFiles++ else mergedArabicFiles++
            mergedKeysAdded += arEntries.size
            logs.add("حفظ ${arEntries.size} نص Lua خارجياً في $uiArPath لتفادي تشويه Kahlua (B'&E / ???)")

            val enEntries = externalEnByRoot[translateRoot].orEmpty()
            if (enEntries.isNotEmpty()) {
                val uiEnPath = "$translateRoot/EN/UI_EN.txt"
                val existingEnText = overrides[uiEnPath]?.let { FileAnalyzer.decodeModTextWithFallback(it) }
                    ?: if (uiEnPath in originalPathSet) {
                        FileAnalyzer.decodeModTextWithFallback(File(originalWorkspaceDir, uiEnPath).readBytes())
                    } else null
                val updatedEn = TranslateTxtParser.appendKeysToTranslateTable(
                    existingContent = existingEnText,
                    tableName = "UI_EN",
                    entries = enEntries,
                    overwriteExisting = false
                )
                overrides[uiEnPath] = updatedEn.toByteArray(StandardCharsets.UTF_8)
            }
        }

        // Auto-generate / repair language.txt in every active Translate/<AR|ARB>/ root
        var languageTxtCount = 0
        if (options.createArabicFolder && options.generateLanguageTxt) {
            val activeLangRoots = linkedSetOf<String>()
            val arFolderRegex = Regex("""^((?:.+/)?Translate/$resolvedCode)/""", RegexOption.IGNORE_CASE)
            for (p in overrides.keys + originalFiles) {
                arFolderRegex.find(p.replace('\\', '/'))?.let { m ->
                    activeLangRoots.add(m.groupValues[1])
                }
            }
            for (root in activeLangRoots) {
                val langTxtPath = "$root/language.txt"
                val existingBytes = if (langTxtPath in originalPathSet) {
                    File(originalWorkspaceDir, langTxtPath).readBytes()
                } else null
                val needsWrite = if (existingBytes == null) {
                    true
                } else {
                    val existingTxt = runCatching { FileAnalyzer.decodeModTextWithFallback(existingBytes) }.getOrDefault("")
                    !PzLanguageDetector.isValidLanguageTxt(existingTxt)
                }
                if (needsWrite) {
                    overrides[langTxtPath] = PzLanguageDetector.buildLanguageTxtBytes()
                    logs.add("توليد ملف ربط اللغة الرسمي: $langTxtPath (text = Arabic, charset = UTF-8)")
                }
                languageTxtCount++
            }
        }

        // Pre-export syntax + Original vs Translated Diff Safety Check on all modified or newly created files
        val preflightErrors = mutableListOf<String>()
        var luaFunctionsVerified = 0
        var translateTablesVerified = 0

        for ((path, bytes) in overrides) {
            val validation = FileAnalyzer.validateTextContent(path, bytes)
            if (validation.isFailure) {
                preflightErrors.add("$path: ${validation.exceptionOrNull()?.message}")
                continue
            }

            val modifiedText = FileAnalyzer.decodeUtf8Strict(bytes)
            if (!TranslateTxtParser.isLanguageMetadataFile(path)) {
                val origRelPath = originalToArabicTargetMap[path] ?: path
                if (origRelPath in originalPathSet) {
                    val origText = FileAnalyzer.decodeModTextWithFallback(File(originalWorkspaceDir, origRelPath).readBytes())

                    if (CORRUPT_QMARK_RUN.containsMatchIn(modifiedText) && !CORRUPT_QMARK_RUN.containsMatchIn(origText)) {
                        preflightErrors.add("$path: رُصدت علامات استفهام متكررة (???) مشبوهة في المخرج.")
                    }

                    if (path.endsWith(".lua", ignoreCase = true)) {
                        val origFuncs = LUA_FUNCTION_DECL.findAll(origText).count()
                        val modFuncs = LUA_FUNCTION_DECL.findAll(modifiedText).count()
                        if (origFuncs != modFuncs) {
                            preflightErrors.add("$path: تغير عدد دوال Lua ($origFuncs ⇢ $modFuncs) — أُوقف التصدير لحماية الكود.")
                        }
                        val origReqs = LUA_REQUIRE_CALL.findAll(origText).map { it.groupValues[1] }.toList()
                        val modReqs = LUA_REQUIRE_CALL.findAll(modifiedText).map { it.groupValues[1] }.toList()
                        if (origReqs != modReqs) {
                            preflightErrors.add("$path: تغيرت استدعاءات require البرمجية — أُوقف التصدير لحماية المود.")
                        }
                        val origGetText = LuaParser.scanGetTextCalls(origText, path).map { it.key }
                        val modGetText = LuaParser.scanGetTextCalls(modifiedText, path).map { it.key }
                        val allowedAdded = externalizedKeysByLuaFile[path].orEmpty()
                        val modWithoutExternalized = modGetText.filter { it !in allowedAdded }
                        if (origGetText != modWithoutExternalized) {
                            preflightErrors.add("$path: تغيرت مفاتيح getText() البرمجية — أُوقف التصدير.")
                        }
                        luaFunctionsVerified++
                    } else if (FileAnalyzer.classifyFile(path) == FileKind.TRANSLATE &&
                        originalToArabicTargetMap.containsKey(path)
                    ) {
                        val hasTargetTable = Regex("""\b[A-Za-z_][A-Za-z0-9_]*_$resolvedCode\s*=\s*\{""").containsMatchIn(modifiedText)
                        if (!hasTargetTable) {
                            preflightErrors.add("$path: ترويسة الجدول لا تنتهي بـ _$resolvedCode.")
                        }
                        val (origKeys, _) = TranslateTxtParser.parseKeysWithDuplicates(origText)
                        val (modKeys, modDupes) = TranslateTxtParser.parseKeysWithDuplicates(modifiedText)
                        val missingKeys = origKeys - modKeys
                        if (missingKeys.isNotEmpty()) {
                            preflightErrors.add("$path: مفاتيح مفقودة مقارنة بالأصل (${missingKeys.take(3).joinToString(", ")})")
                        }
                        if (modDupes.isNotEmpty()) {
                            logs.add("تنبيه: مفاتيح مكررة موروثة في $path: ${modDupes.take(3).joinToString(", ")}")
                        }
                        translateTablesVerified++
                    }
                } else if (CORRUPT_QMARK_RUN.containsMatchIn(modifiedText)) {
                    preflightErrors.add("$path: رُصدت علامات استفهام متكررة (???) مشبوهة في المخرج.")
                }
            }
        }
        if (preflightErrors.isNotEmpty()) {
            throw IllegalStateException(
                "أوقفنا التصدير لحماية المود؛ توجد ملفات معدلة غير سليمة:\n" +
                    preflightErrors.take(12).joinToString("\n")
            )
        }
        val diffAuditText = "مطابقة الأصل: ${overrides.size} ملفاً (UTF-8 بدون BOM)، دوال Lua سليمة ($luaFunctionsVerified)، مفاتيح getText المولّدة ($externalizedLuaKeysCount)، جداول $resolvedCode سليمة ($translateTablesVerified)، language.txt ($languageTxtCount)."
        logs.add("فحص ما قبل التصدير والمقارنة: $diffAuditText")

        // Build final path order: all original files + newly added AR/ARB/language.txt files
        val finalPaths = LinkedHashSet<String>(originalFiles)
        finalPaths.addAll(overrides.keys)

        outputZipFile.parentFile?.mkdirs()
        val expectedCrcMap = LinkedHashMap<String, Pair<Long, Long>>()

        ZipArchiveOutputStream(outputZipFile).use { zos ->
            zos.encoding = StandardCharsets.UTF_8.name()
            zos.setUseLanguageEncodingFlag(true)
            zos.setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.ALWAYS)
            @Suppress("UNCHECKED_CAST")
            val archiveOut = zos as ArchiveOutputStream<ArchiveEntry>
            val rawOut: OutputStream = zos
            val buf = ByteArray(32 * 1024)
            for (path in finalPaths) {
                val overrideBytes = overrides[path]
                if (overrideBytes != null) {
                    val crc = ZipEngine.computeBytesCrc32(overrideBytes)
                    archiveOut.putArchiveEntry(ZipArchiveEntry(path))
                    rawOut.write(overrideBytes)
                    zos.closeArchiveEntry()
                    expectedCrcMap[path] = crc to overrideBytes.size.toLong()
                } else {
                    val origFile = File(originalWorkspaceDir, path)
                    val crc = ZipEngine.computeFileCrc32(origFile)
                    val size = origFile.length()
                    archiveOut.putArchiveEntry(ZipArchiveEntry(path))
                    origFile.inputStream().buffered(32 * 1024).use { input ->
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            rawOut.write(buf, 0, r)
                        }
                    }
                    zos.closeArchiveEntry()
                    expectedCrcMap[path] = crc to size
                }
            }
            zos.finish()
        }

        // Post-export verification: re-open generated ZIP via Commons Compress and verify count, sizes, and CRC32
        var verifiedCount = 0
        @Suppress("DEPRECATION")
        CommonsZipFile(outputZipFile, StandardCharsets.UTF_8.name(), true).use { zip ->
            val entries = zip.entries.toList().filter { !it.isDirectory }
            require(entries.size == expectedCrcMap.size) {
                "فشل التحقق من عدد الملفات في ZIP الناتج: المتوقع ${expectedCrcMap.size}، الفعلي ${entries.size}"
            }
            for (entry in entries) {
                val expected = expectedCrcMap[entry.name]
                    ?: throw IllegalStateException("مسار غير متوقع في ZIP الناتج: ${entry.name}")
                val crc = CRC32()
                var actualSize = 0L
                zip.getInputStream(entry).use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        actualSize += r
                        crc.update(buf, 0, r)
                    }
                }
                require(actualSize == expected.second && crc.value == expected.first) {
                    "فشل التحقق من CRC32 أو الحجم للملف بعد إعادة فتح ZIP: ${entry.name}"
                }
                verifiedCount++
            }
        }
        logs.add("تمت إعادة فتح ZIP الناتج (Commons Compress) والتحقق من CRC32 لجميع الملفات ($verifiedCount/${expectedCrcMap.size}).")

        return ExportReport(
            outputZipFile = outputZipFile,
            originalFileCount = originalFiles.size,
            outputFileCount = finalPaths.size,
            modifiedDirectFiles = modifiedDirectFiles,
            newArabicFiles = newArabicFiles,
            mergedArabicFiles = mergedArabicFiles,
            mergedKeysUpdated = mergedKeysUpdated,
            mergedKeysAdded = mergedKeysAdded,
            arConflictsCount = arConflictDetails.size,
            arConflictDetails = arConflictDetails,
            appliedTranslationsCount = translatedItems.size,
            remainingUntranslatedCount = untranslatedCount,
            preflightCheckedFiles = overrides.size,
            zipIntegrityVerified = true,
            logs = logs,
            resolvedArabicCode = resolvedCode,
            languageTxtFilesCount = languageTxtCount,
            codePreservationVerified = true,
            diffAuditSummary = diffAuditText,
            externalizedLuaKeysCount = externalizedLuaKeysCount
        )
    }

    private fun buildDeterministicLuaKey(normPath: String, startOffset: Int): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$normPath#$startOffset".toByteArray(StandardCharsets.UTF_8))
        val hex = digest.take(4).joinToString("") { "%02x".format(it) }
        return "UI_PZMod_${hex}_$startOffset"
    }
}
