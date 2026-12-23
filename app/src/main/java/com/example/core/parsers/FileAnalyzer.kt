package com.example.core.parsers

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object FileAnalyzer {

    private val BINARY_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "webp", "bmp", "gif", "dds", "tga", "ico",
        "ogg", "wav", "mp3", "bank", "fsb", "fbx", "x", "obj", "glb", "gltf",
        "ttf", "otf", "woff", "woff2", "fnt", "zip", "jar", "class", "dll", "so", "exe", "bin"
    )

    fun classifyFile(path: String): FileKind {
        val ext = path.substringAfterLast('.', "").lowercase()
        return when {
            ext == "lua" -> FileKind.LUA
            ext == "txt" && TranslateTxtParser.isTranslatePath(path) -> FileKind.TRANSLATE
            ext == "txt" && PzScriptAndMapParser.isPzScriptOrNarrativeTxt(path) -> FileKind.PZ_SCRIPT
            ext == "json" -> FileKind.JSON
            ext == "xml" -> FileKind.XML
            ext == "ini" -> FileKind.INI
            ext == "cfg" -> FileKind.CFG
            ext == "info" -> FileKind.INFO
            ext == "properties" -> FileKind.PROPERTIES
            ext == "yml" || ext == "yaml" -> FileKind.YAML
            ext == "po" || ext == "pot" -> FileKind.PO
            ext == "csv" -> FileKind.CSV
            ext in BINARY_EXTENSIONS -> FileKind.BINARY
            else -> FileKind.UNSUPPORTED_TEXT
        }
    }

    fun decodeUtf8Strict(bytes: ByteArray): String {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    }

    fun decodeModTextWithFallback(bytes: ByteArray): String {
        return try {
            decodeUtf8Strict(bytes)
        } catch (_: CharacterCodingException) {
            val win1252 = runCatching { java.nio.charset.Charset.forName("windows-1252") }
                .getOrDefault(StandardCharsets.ISO_8859_1)
            win1252.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        }
    }

    fun analyzeFile(
        path: String,
        file: File,
        crc32: Long
    ): Pair<AnalyzedFileReport, List<ExtractedString>> {
        val kind = classifyFile(path)
        val size = file.length()
        if (kind == FileKind.BINARY) {
            return AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "محفوظ كما هو",
                skipOrErrorReason = "ملف ثنائي / وسائط (لا يُعدّل)"
            ) to emptyList()
        }
        if (kind == FileKind.UNSUPPORTED_TEXT) {
            return AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "محفوظ كما هو",
                skipOrErrorReason = "امتداد غير مشمول باستخراج النصوص"
            ) to emptyList()
        }
        if (kind == FileKind.TRANSLATE && TranslateTxtParser.isLanguageMetadataFile(path)) {
            return AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "ملف تعريف لغة PZ (language.txt)",
                skipOrErrorReason = "ملف ربط لغة رسمي داخل Project Zomboid (يُتحقق من UTF-8)"
            ) to emptyList()
        }
        if (kind == FileKind.TRANSLATE && TranslateTxtParser.isArabicTranslatePath(path)) {
            return AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "ملف تعريب AR موجود",
                skipOrErrorReason = "ملف عربي موجود مسبقاً (محفوظ للدمج الآمن)"
            ) to emptyList()
        }

        val text = try {
            decodeModTextWithFallback(file.readBytes())
        } catch (e: Exception) {
            return AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "متجاهل",
                skipOrErrorReason = "تعذر فك ترميز الملف النصي: ${e.message ?: "ترميز غير معروف"}"
            ) to emptyList()
        }

        return try {
            val extracted = when (kind) {
                FileKind.LUA, FileKind.TRANSLATE -> LuaParser.extract(path, text, kind)
                FileKind.PZ_SCRIPT -> PzScriptAndMapParser.extract(path, text)
                FileKind.JSON -> JsonModParser.extract(path, text)
                FileKind.XML -> XmlModParser.extract(path, text)
                FileKind.INI, FileKind.CFG, FileKind.INFO -> IniConfigParser.extract(path, text, kind)
                FileKind.PROPERTIES -> PropertiesModParser.extract(path, text)
                FileKind.YAML -> YamlModParser.extract(path, text)
                FileKind.PO -> PoModParser.extract(path, text)
                FileKind.CSV -> CsvModParser.extract(path, text)
                FileKind.BINARY, FileKind.UNSUPPORTED_TEXT -> emptyList()
            }
            val dupes = if (kind == FileKind.TRANSLATE) {
                TranslateTxtParser.parseKeysWithDuplicates(text).second
            } else emptyList()

            AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = extracted.size,
                statusLabel = if (extracted.isNotEmpty()) "تم التحليل" else "لا توجد نصوص واجهة",
                skipOrErrorReason = if (extracted.isEmpty()) "لم يُعثر على نصوص قابلة للترجمة" else null,
                duplicateKeys = dupes
            ) to extracted
        } catch (e: Exception) {
            AnalyzedFileReport(
                path = path,
                kind = kind,
                sizeBytes = size,
                crc32 = crc32,
                extractedCount = 0,
                statusLabel = "خطأ في التحليل",
                skipOrErrorReason = e.message ?: "خطأ غير معروف أثناء التحليل"
            ) to emptyList()
        }
    }

    fun validateTextContent(path: String, bytes: ByteArray): Result<Unit> = runCatching {
        val kind = classifyFile(path)
        if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) return@runCatching
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            throw IllegalStateException("يحتوي الملف على UTF-8 BOM الذي قد يكسر محرك Project Zomboid.")
        }
        val text = decodeUtf8Strict(bytes)
        if (text.contains('\uFFFD')) {
            throw IllegalStateException("يحتوي الملف محارف ترميز تالفة (U+FFFD).")
        }
        if (TranslateTxtParser.isLanguageMetadataFile(path)) {
            require(PzLanguageDetector.isValidLanguageTxt(text)) {
                "ملف language.txt غير صالح؛ يجب أن يحتوي text = Arabic و charset = UTF-8."
            }
            return@runCatching
        }
        when (kind) {
            FileKind.LUA, FileKind.TRANSLATE -> LuaParser.validateSyntax(text).getOrThrow()
            FileKind.PZ_SCRIPT -> if (path.replace('\\', '/').contains("/media/scripts/", ignoreCase = true) || path.replace('\\', '/').startsWith("media/scripts/", ignoreCase = true)) {
                PzScriptAndMapParser.validateSyntax(text).getOrThrow()
            }
            FileKind.JSON -> JsonModParser.validateSyntax(text).getOrThrow()
            FileKind.XML -> XmlModParser.validateSyntax(text).getOrThrow()
            FileKind.YAML -> YamlModParser.validateSyntax(text).getOrThrow()
            FileKind.PO -> PoModParser.validateSyntax(text).getOrThrow()
            else -> Unit
        }
    }

    fun auditLocalization(
        fileEntries: List<Pair<String, File>>
    ): LocalizationAuditResult {
        val enKeys = linkedSetOf<String>()
        val duplicatesByFile = linkedMapOf<String, List<String>>()
        val refs = mutableListOf<GetTextReference>()

        for ((path, file) in fileEntries) {
            if (TranslateTxtParser.isEnglishTranslatePath(path)) {
                val text = runCatching { decodeModTextWithFallback(file.readBytes()) }.getOrNull() ?: continue
                val (keys, dupes) = TranslateTxtParser.parseKeysWithDuplicates(text)
                enKeys.addAll(keys)
                if (dupes.isNotEmpty()) duplicatesByFile[path] = dupes
            }
        }

        for ((path, file) in fileEntries) {
            if (path.endsWith(".lua", ignoreCase = true)) {
                val text = runCatching { decodeModTextWithFallback(file.readBytes()) }.getOrNull() ?: continue
                refs.addAll(LuaParser.scanGetTextCalls(text, path))
            }
        }

        val referencedKeys = refs.map { it.key }.toSet()
        val missing = refs.filter { it.key !in enKeys }
        val unused = enKeys.filter { it !in referencedKeys }.sorted()

        return LocalizationAuditResult(
            translationKeyCount = enKeys.size,
            referenceCount = refs.size,
            foundCount = refs.size - missing.size,
            missingReferences = missing,
            unusedKeys = unused,
            duplicateKeysByFile = duplicatesByFile,
            allKeys = enKeys.sorted()
        )
    }
}
