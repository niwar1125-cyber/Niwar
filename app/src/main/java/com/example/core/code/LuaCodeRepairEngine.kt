package com.example.core.code

import com.example.core.files.DiffKind
import com.example.core.files.ModFileBrowserEngine
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.SpanEdit
import com.example.core.parsers.TranslatabilityRules
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.XmlModParser
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CodeIssueType(val labelAr: String, val autoFixable: Boolean) {
    UTF8_BOM_PRESENT("وجود UTF-8 BOM غير متوافق", true),
    NON_UTF8_ENCODING("ترميز غير قياسي (ليس UTF-8)", true),
    MISSING_LANGUAGE_TXT("ملف language.txt مفقود أو غير صالح", true),
    TRANSLATE_TABLE_MISMATCH("ترويسة جدول لغة خاطئة (_EN داخل AR)", true),
    MISSING_GETTEXT_KEY("مفتاح getText مفقود من ملفات اللغة", true),
    HARDCODED_UI_STRING("نص واجهة مضمّن داخل Lua دون getText", true),
    LUA_SYNTAX_ERROR("خطأ صياغة في كود Lua", false),
    JSON_SYNTAX_ERROR("خطأ صياغة في ملف JSON", true),
    XML_SYNTAX_ERROR("خطأ صياغة في ملف XML", true),
    CORRUPT_TEXT("محارف تالفة (??? أو U+FFFD)", false),
    CONFLICTING_AR_ARB("تعارض مجلدي AR و ARB معاً", true),
    ARABIC_LUA_SHAPER_BUG("خلل ربط حروف عربية غير متصلة يساراً في Lua", true)
}

enum class CodeIssueSeverity(val labelAr: String) {
    ERROR("حرج"),
    WARNING("تحذير"),
    INFO("تحسين")
}

data class CodeIssue(
    val id: String,
    val filePath: String,
    val lineNumber: Int,
    val type: CodeIssueType,
    val severity: CodeIssueSeverity,
    val titleAr: String,
    val descriptionAr: String,
    val snippet: String = "",
    val targetKey: String = "",
    val offsetStart: Int = -1,
    val offsetEnd: Int = -1,
    val autoFixable: Boolean = type.autoFixable
)

data class CodeAnalysisReport(
    val issues: List<CodeIssue>,
    val luaFilesCount: Int,
    val syntaxValidLuaCount: Int,
    val totalFunctionsCount: Int,
    val totalRequireCount: Int,
    val autoFixableCount: Int,
    val summaryAr: String
)

data class CodePatchResult(
    val primaryFilePath: String,
    val createdOrModifiedFiles: List<String>,
    val backupPath: String,
    val issueType: CodeIssueType,
    val summaryAr: String,
    val beforeContent: String,
    val afterContent: String,
    val diffPreview: String,
    val functionsPreserved: Boolean,
    val syntaxVerified: Boolean
)

object LuaCodeRepairEngine {

    private val LUA_FUNCTION_DECL = Regex("""\bfunction\b""")
    private val LUA_REQUIRE_CALL = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")
    private val CORRUPT_QMARK_RUN = Regex("""\?{3,}""")

    fun inspectProjectCode(
        workspaceDir: File,
        relativePaths: List<String>,
        resolvedArabicCode: String = "AR"
    ): CodeAnalysisReport {
        val issues = mutableListOf<CodeIssue>()
        var luaFilesCount = 0
        var syntaxValidLuaCount = 0
        var totalFunctions = 0
        var totalRequires = 0

        val normPaths = relativePaths.map { it.replace('\\', '/') }.distinct()
        val langProfile = PzLanguageDetector.analyze(normPaths, workspaceDir)

        for (root in langProfile.translateRoots) {
            if (root.existingArFilesCount > 0 && root.existingArbFilesCount > 0) {
                issues.add(
                    CodeIssue(
                        id = "CONFLICT:${root.translateBasePath}",
                        filePath = root.translateBasePath,
                        lineNumber = 1,
                        type = CodeIssueType.CONFLICTING_AR_ARB,
                        severity = CodeIssueSeverity.WARNING,
                        titleAr = "وجود AR و ARB معاً",
                        descriptionAr = "يحتوي المسار ${root.translateBasePath} على مجلد AR ومجلد ARB معاً؛ يفضّل توحيد التصدير على $resolvedArabicCode."
                    )
                )
            }
            val expectedLangTxt = "${root.translateBasePath}/$resolvedArabicCode/language.txt"
            val hasLang = if (resolvedArabicCode == "ARB") root.hasArbLanguageTxt else root.hasArLanguageTxt
            val langFile = File(workspaceDir, expectedLangTxt)
            if (!hasLang || !langFile.exists()) {
                issues.add(
                    CodeIssue(
                        id = "LANGTXT:$expectedLangTxt",
                        filePath = expectedLangTxt,
                        lineNumber = 1,
                        type = CodeIssueType.MISSING_LANGUAGE_TXT,
                        severity = CodeIssueSeverity.WARNING,
                        titleAr = "ملف language.txt مفقود",
                        descriptionAr = "ملف $expectedLangTxt غير موجود؛ بدونه قد لا يظهر الخيار العربي بقائمة لغات اللعبة."
                    )
                )
            } else {
                val txt = runCatching { FileAnalyzer.decodeUtf8Strict(langFile.readBytes()) }.getOrDefault("")
                if (!PzLanguageDetector.isValidLanguageTxt(txt)) {
                    issues.add(
                        CodeIssue(
                            id = "LANGTXT_INVALID:$expectedLangTxt",
                            filePath = expectedLangTxt,
                            lineNumber = 1,
                            type = CodeIssueType.MISSING_LANGUAGE_TXT,
                            severity = CodeIssueSeverity.WARNING,
                            titleAr = "ملف language.txt ناقص",
                            descriptionAr = "الملف $expectedLangTxt لا يحدد text = Arabic و charset = UTF-8."
                        )
                    )
                }
            }
        }

        val auditFiles = mutableListOf<Pair<String, File>>()
        for (rel in normPaths) {
            val file = File(workspaceDir, rel)
            if (!file.exists() || !file.isFile) continue
            val kind = FileAnalyzer.classifyFile(rel)
            if (kind == FileKind.BINARY || kind == FileKind.UNSUPPORTED_TEXT) continue
            auditFiles.add(rel to file)

            val bytes = file.readBytes()
            val hasBom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            if (hasBom) {
                issues.add(
                    CodeIssue(
                        id = "BOM:$rel",
                        filePath = rel,
                        lineNumber = 1,
                        type = CodeIssueType.UTF8_BOM_PRESENT,
                        severity = CodeIssueSeverity.ERROR,
                        titleAr = "ملف يحتوي UTF-8 BOM",
                        descriptionAr = "تبدأ بايتات $rel بعلامة BOM (EF BB BF) التي قد تسبب فشل قراءة جدول Lua داخل Project Zomboid."
                    )
                )
            }

            val strictDecoded = runCatching { FileAnalyzer.decodeUtf8Strict(bytes) }
            if (strictDecoded.isFailure) {
                issues.add(
                    CodeIssue(
                        id = "ENC:$rel",
                        filePath = rel,
                        lineNumber = 1,
                        type = CodeIssueType.NON_UTF8_ENCODING,
                        severity = CodeIssueSeverity.ERROR,
                        titleAr = "ترميز الملف ليس UTF-8",
                        descriptionAr = "تعذر فك ترميز $rel كـ UTF-8 قياسي؛ سيُحوّل تلقائياً لـ UTF-8 صافي."
                    )
                )
            }

            val text = strictDecoded.getOrElse { FileAnalyzer.decodeModTextWithFallback(bytes) }
            if (text.contains('\uFFFD') || CORRUPT_QMARK_RUN.containsMatchIn(text)) {
                val lineNo = text.lines().indexOfFirst { it.contains('\uFFFD') || CORRUPT_QMARK_RUN.containsMatchIn(it) } + 1
                issues.add(
                    CodeIssue(
                        id = "CORRUPT:$rel:$lineNo",
                        filePath = rel,
                        lineNumber = maxOf(1, lineNo),
                        type = CodeIssueType.CORRUPT_TEXT,
                        severity = CodeIssueSeverity.ERROR,
                        titleAr = "محارف تالفة أو علامات استفهام",
                        descriptionAr = "رُصدت علامات ??? أو محرف  داخل $rel؛ راجع الترميز أو النص العربي."
                    )
                )
            }

            if (kind == FileKind.TRANSLATE && TranslateTxtParser.isArabicTranslatePath(rel)) {
                val targetCode = if (rel.contains("/ARB/", ignoreCase = true)) "ARB" else "AR"
                if (Regex("""\b[A-Za-z_][A-Za-z0-9_]*_EN\s*=\s*\{""").containsMatchIn(text)) {
                    issues.add(
                        CodeIssue(
                            id = "TBL:$rel",
                            filePath = rel,
                            lineNumber = 1,
                            type = CodeIssueType.TRANSLATE_TABLE_MISMATCH,
                            severity = CodeIssueSeverity.ERROR,
                            titleAr = "اسم جدول _EN داخل مجلد $targetCode",
                            descriptionAr = "الملف $rel موجود داخل مجلد العربية ولكنه يعلن جدول *_EN؛ يجب تغييره إلى *_$targetCode."
                        )
                    )
                }
            }

            if (kind == FileKind.LUA) {
                luaFilesCount++
                val syntaxRes = LuaParser.validateSyntax(text)
                if (syntaxRes.isFailure) {
                    issues.add(
                        CodeIssue(
                            id = "SYNTAX:$rel",
                            filePath = rel,
                            lineNumber = 1,
                            type = CodeIssueType.LUA_SYNTAX_ERROR,
                            severity = CodeIssueSeverity.ERROR,
                            titleAr = "خطأ صياغة في Lua",
                            descriptionAr = syntaxRes.exceptionOrNull()?.message ?: "خطأ في أقواس أو سلاسل Lua."
                        )
                    )
                } else {
                    syntaxValidLuaCount++
                }
                totalFunctions += LUA_FUNCTION_DECL.findAll(text).count()
                totalRequires += LUA_REQUIRE_CALL.findAll(text).count()

                val arabicShaperAudit = ArabicLuaShaperRepairEngine.inspectLuaArabicShaper(rel, text)
                if (arabicShaperAudit.isArabicShaperScript && arabicShaperAudit.findings.isNotEmpty()) {
                    issues.add(
                        CodeIssue(
                            id = "ARABIC_SHAPER:$rel",
                            filePath = rel,
                            lineNumber = arabicShaperAudit.firstBugLine,
                            type = CodeIssueType.ARABIC_LUA_SHAPER_BUG,
                            severity = CodeIssueSeverity.ERROR,
                            titleAr = "خلل وصل الحروف العربية غير المتصلة يساراً (${arabicShaperAudit.findings.size})",
                            descriptionAr = arabicShaperAudit.findings.take(3).joinToString("؛ "),
                            autoFixable = arabicShaperAudit.autoFixable
                        )
                    )
                }

                // Detect direct user-facing hardcoded English strings inside Lua files
                val tokens = runCatching { LuaParser.tokenizeStrings(text) }.getOrDefault(emptyList())
                for (tok in tokens) {
                    val (eligible, _) = LuaParser.isTokenEligible(text, tok, rel)
                    if (!eligible) continue
                    val lineNo = text.substring(0, tok.start).count { it == '\n' } + 1
                    // Only flag ASCII-English hardcoded UI texts (not already Arabic)
                    if (tok.value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                        !tok.value.any { it in '\u0600'..'\u06FF' }
                    ) {
                        val suggestedKey = buildAutoUiKey(tok.value)
                        issues.add(
                            CodeIssue(
                                id = "HARD:$rel:${tok.start}",
                                filePath = rel,
                                lineNumber = lineNo,
                                type = CodeIssueType.HARDCODED_UI_STRING,
                                severity = CodeIssueSeverity.INFO,
                                titleAr = "نص واجهة إنجليزي مضمّن داخل Lua",
                                descriptionAr = "النص '${tok.value.take(50)}' مكتوب مباشرة داخل الكود؛ يمكن تحويله بأمان إلى getText(\"$suggestedKey\").",
                                snippet = tok.raw,
                                targetKey = suggestedKey,
                                offsetStart = tok.start,
                                offsetEnd = tok.end
                            )
                        )
                    }
                }
            } else if (kind == FileKind.JSON) {
                val jsonRes = JsonModParser.validateSyntax(text)
                if (jsonRes.isFailure) {
                    val repairProbe = StructuredSyntaxRepairEngine.repairJsonSafely(text)
                    issues.add(
                        CodeIssue(
                            id = "JSON_SYNTAX:$rel",
                            filePath = rel,
                            lineNumber = 1,
                            type = CodeIssueType.JSON_SYNTAX_ERROR,
                            severity = CodeIssueSeverity.ERROR,
                            titleAr = "خطأ صياغة في JSON",
                            descriptionAr = jsonRes.exceptionOrNull()?.message ?: "خطأ بنيوي في JSON.",
                            autoFixable = repairProbe.fixed
                        )
                    )
                }
            } else if (kind == FileKind.XML) {
                val xmlRes = XmlModParser.validateSyntax(text)
                if (xmlRes.isFailure) {
                    val repairProbe = StructuredSyntaxRepairEngine.repairXmlSafely(text)
                    issues.add(
                        CodeIssue(
                            id = "XML_SYNTAX:$rel",
                            filePath = rel,
                            lineNumber = 1,
                            type = CodeIssueType.XML_SYNTAX_ERROR,
                            severity = CodeIssueSeverity.ERROR,
                            titleAr = "خطأ صياغة في XML",
                            descriptionAr = xmlRes.exceptionOrNull()?.message ?: "خطأ بنيوي في XML.",
                            autoFixable = repairProbe.fixed
                        )
                    )
                }
            }
        }

        val locAudit = FileAnalyzer.auditLocalization(auditFiles)
        for (missing in locAudit.missingReferences.distinctBy { "${it.filePath}:${it.key}" }) {
            issues.add(
                CodeIssue(
                    id = "GETTEXT:${missing.filePath}:${missing.key}",
                    filePath = missing.filePath,
                    lineNumber = missing.line,
                    type = CodeIssueType.MISSING_GETTEXT_KEY,
                    severity = CodeIssueSeverity.WARNING,
                    titleAr = "مفتاح getText(\"${missing.key}\") غير معرف",
                    descriptionAr = "يستدعي ${missing.filePath} (سطر ${missing.line}) المفتاح '${missing.key}' غير الموجود في Translate/EN.",
                    targetKey = missing.key
                )
            )
        }

        val autoFixable = issues.count { it.autoFixable }
        val summary = buildString {
            append("ملفات Lua: $luaFilesCount ($syntaxValidLuaCount سليمة الصياغة)")
            append(" · الدوال: $totalFunctions · require: $totalRequires")
            append(" · المشاكل: ${issues.size} (قابلة للإصلاح الآمن: $autoFixable)")
        }

        return CodeAnalysisReport(
            issues = issues,
            luaFilesCount = luaFilesCount,
            syntaxValidLuaCount = syntaxValidLuaCount,
            totalFunctionsCount = totalFunctions,
            totalRequireCount = totalRequires,
            autoFixableCount = autoFixable,
            summaryAr = summary
        )
    }

    fun applySafeRepair(
        workspaceDir: File,
        relativePaths: List<String>,
        issue: CodeIssue,
        resolvedArabicCode: String = "AR"
    ): CodePatchResult {
        require(issue.autoFixable) { "هذه المشكلة تتطلب مراجعة يدوية: ${issue.titleAr}" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

        return when (issue.type) {
            CodeIssueType.UTF8_BOM_PRESENT, CodeIssueType.NON_UTF8_ENCODING -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(target.exists()) { "الملف غير موجود: ${issue.filePath}" }
                val backup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                val beforeBytes = target.readBytes()
                val beforeText = FileAnalyzer.decodeModTextWithFallback(beforeBytes)
                val cleanText = beforeText.removePrefix("\uFEFF")
                verifyFileIntegrityBeforeWrite(issue.filePath, beforeText, cleanText)
                target.writeText(cleanText, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = "تم تنظيف BOM وتحويل ${issue.filePath} إلى UTF-8 بدون BOM.",
                    beforeContent = beforeText,
                    afterContent = cleanText,
                    diffPreview = formatDiffPreview(beforeText, cleanText),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.MISSING_LANGUAGE_TXT -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                val beforeText = if (target.exists()) FileAnalyzer.decodeModTextWithFallback(target.readBytes()) else ""
                val backup = if (target.exists()) ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp) else null
                val newText = PzLanguageDetector.buildLanguageTxtContent("Arabic", "UTF-8")
                target.parentFile?.mkdirs()
                target.writeText(newText, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = "تم إنشاء/تحديث ${issue.filePath} بصيغة UTF-8 الرسمية للعبة.",
                    beforeContent = beforeText,
                    afterContent = newText,
                    diffPreview = formatDiffPreview(beforeText, newText),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.TRANSLATE_TABLE_MISMATCH -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(target.exists()) { "الملف غير موجود: ${issue.filePath}" }
                val backup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                val beforeText = FileAnalyzer.decodeModTextWithFallback(target.readBytes())
                val code = if (issue.filePath.contains("/ARB/", ignoreCase = true)) "ARB" else resolvedArabicCode
                val fixed = TranslateTxtParser.renameEnglishTableToArabic(beforeText, code)
                verifyFileIntegrityBeforeWrite(issue.filePath, beforeText, fixed)
                target.writeText(fixed, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = "تم تصحيح اسم الجدول إلى _$code في ${issue.filePath}.",
                    beforeContent = beforeText,
                    afterContent = fixed,
                    diffPreview = formatDiffPreview(beforeText, fixed),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.MISSING_GETTEXT_KEY -> {
                val key = issue.targetKey
                require(key.isNotBlank()) { "اسم المفتاح المفقود غير محدد." }
                val enTargetPath = resolveTargetEnglishUiFile(relativePaths)
                val enFile = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, enTargetPath)
                val beforeText = if (enFile.exists()) FileAnalyzer.decodeModTextWithFallback(enFile.readBytes()) else "UI_EN = {\n}\n"
                val backup = if (enFile.exists()) ModFileBrowserEngine.createBackupForFile(workspaceDir, enTargetPath, stamp) else null
                val humanFallback = key.substringAfterLast('_').replace('_', ' ').ifBlank { key }
                val afterText = insertKeyIntoTranslateTable(beforeText, key, humanFallback, "EN")
                LuaParser.validateSyntax(afterText).getOrThrow()
                enFile.parentFile?.mkdirs()
                enFile.writeText(afterText, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = enTargetPath,
                    createdOrModifiedFiles = listOf(enTargetPath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = "تمت إضافة المفتاح '$key' بأمان إلى $enTargetPath تمهيداً لترجمته.",
                    beforeContent = beforeText,
                    afterContent = afterText,
                    diffPreview = formatDiffPreview(beforeText, afterText),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.HARDCODED_UI_STRING -> {
                val luaFile = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(luaFile.exists()) { "ملف Lua غير موجود: ${issue.filePath}" }
                val beforeLua = FileAnalyzer.decodeModTextWithFallback(luaFile.readBytes())
                val tokens = LuaParser.tokenizeStrings(beforeLua)
                val matchedTok = tokens.firstOrNull {
                    it.start == issue.offsetStart && it.end == issue.offsetEnd
                } ?: tokens.firstOrNull { it.raw == issue.snippet }
                ?: throw IllegalStateException("تعذر تحديد موضع النص المضمّن داخل ${issue.filePath}؛ ربما تغير الملف.")

                val key = issue.targetKey.ifBlank { buildAutoUiKey(matchedTok.value) }
                val luaBackup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                val enTargetPath = resolveTargetEnglishUiFile(relativePaths)
                val enFile = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, enTargetPath)
                val beforeEn = if (enFile.exists()) FileAnalyzer.decodeModTextWithFallback(enFile.readBytes()) else "UI_EN = {\n}\n"
                if (enFile.exists()) ModFileBrowserEngine.createBackupForFile(workspaceDir, enTargetPath, stamp)

                val afterLua = TranslatabilityRules.applySpanEdits(
                    beforeLua,
                    listOf(
                        SpanEdit(
                            start = matchedTok.start,
                            end = matchedTok.end,
                            original = matchedTok.raw,
                            replacement = "getText(\"$key\")"
                        )
                    )
                )
                verifyFileIntegrityBeforeWrite(issue.filePath, beforeLua, afterLua)

                val afterEn = insertKeyIntoTranslateTable(beforeEn, key, matchedTok.value, "EN")
                LuaParser.validateSyntax(afterEn).getOrThrow()

                luaFile.writeText(afterLua, StandardCharsets.UTF_8)
                enFile.parentFile?.mkdirs()
                enFile.writeText(afterEn, StandardCharsets.UTF_8)

                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath, enTargetPath),
                    backupPath = luaBackup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = "تم ربط النص '${matchedTok.value.take(30)}' بـ getText(\"$key\") وإضافته إلى $enTargetPath دون المساس بدوال Lua.",
                    beforeContent = beforeLua,
                    afterContent = afterLua,
                    diffPreview = formatDiffPreview(beforeLua, afterLua),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.JSON_SYNTAX_ERROR -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(target.exists()) { "الملف غير موجود: ${issue.filePath}" }
                val beforeText = FileAnalyzer.decodeModTextWithFallback(target.readBytes())
                val outcome = StructuredSyntaxRepairEngine.repairJsonSafely(beforeText)
                require(outcome.fixed) { outcome.errorAr ?: outcome.summaryAr }
                val backup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                target.writeText(outcome.afterContent, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = outcome.summaryAr,
                    beforeContent = beforeText,
                    afterContent = outcome.afterContent,
                    diffPreview = formatDiffPreview(beforeText, outcome.afterContent),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.XML_SYNTAX_ERROR -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(target.exists()) { "الملف غير موجود: ${issue.filePath}" }
                val beforeText = FileAnalyzer.decodeModTextWithFallback(target.readBytes())
                val outcome = StructuredSyntaxRepairEngine.repairXmlSafely(beforeText)
                require(outcome.fixed) { outcome.errorAr ?: outcome.summaryAr }
                val backup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                target.writeText(outcome.afterContent, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = outcome.summaryAr,
                    beforeContent = beforeText,
                    afterContent = outcome.afterContent,
                    diffPreview = formatDiffPreview(beforeText, outcome.afterContent),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            CodeIssueType.CONFLICTING_AR_ARB -> {
                StructuredSyntaxRepairEngine.unifyArArbConflictSafely(
                    workspaceDir = workspaceDir,
                    translateBasePath = issue.filePath,
                    resolvedArabicCode = resolvedArabicCode
                )
            }

            CodeIssueType.ARABIC_LUA_SHAPER_BUG -> {
                val target = ModFileBrowserEngine.resolveSafeWorkspaceFile(workspaceDir, issue.filePath)
                require(target.exists()) { "الملف غير موجود: ${issue.filePath}" }
                val beforeText = FileAnalyzer.decodeModTextWithFallback(target.readBytes())
                val res = ArabicLuaShaperRepairEngine.repairLuaArabicShaper(issue.filePath, beforeText)
                require(res.fixed) { res.errorAr ?: res.summaryAr }
                verifyFileIntegrityBeforeWrite(issue.filePath, beforeText, res.afterContent)
                val backup = ModFileBrowserEngine.createBackupForFile(workspaceDir, issue.filePath, stamp)
                target.writeText(res.afterContent, StandardCharsets.UTF_8)
                CodePatchResult(
                    primaryFilePath = issue.filePath,
                    createdOrModifiedFiles = listOf(issue.filePath),
                    backupPath = backup?.absolutePath.orEmpty(),
                    issueType = issue.type,
                    summaryAr = res.summaryAr,
                    beforeContent = beforeText,
                    afterContent = res.afterContent,
                    diffPreview = formatDiffPreview(beforeText, res.afterContent),
                    functionsPreserved = true,
                    syntaxVerified = true
                )
            }

            else -> throw IllegalStateException("لا يوجد إصلاح تلقائي لهذا النوع: ${issue.type.labelAr}")
        }
    }

    fun applyAllSafeRepairs(
        workspaceDir: File,
        relativePaths: List<String>,
        resolvedArabicCode: String = "AR"
    ): List<CodePatchResult> {
        val report = inspectProjectCode(workspaceDir, relativePaths, resolvedArabicCode)
        val patches = mutableListOf<CodePatchResult>()
        val workingPaths = relativePaths.toMutableList()
        // Process file-level fixes first before offset-based hardcoded string patches (sorted descending by offset per file)
        val ordered = report.issues
            .filter { it.autoFixable }
            .sortedWith(
                compareBy<CodeIssue> {
                    if (it.type == CodeIssueType.HARDCODED_UI_STRING) 1 else 0
                }.thenByDescending { it.offsetStart }
            )

        for (issue in ordered) {
            runCatching {
                applySafeRepair(workspaceDir, workingPaths, issue, resolvedArabicCode)
            }.onSuccess { patch ->
                patches.add(patch)
                patch.createdOrModifiedFiles.forEach { p ->
                    if (p !in workingPaths) workingPaths.add(p)
                }
            }
        }
        return patches
    }

    private fun verifyFileIntegrityBeforeWrite(path: String, beforeText: String, afterText: String) {
        val kind = FileAnalyzer.classifyFile(path)
        if (kind == FileKind.LUA || kind == FileKind.TRANSLATE) {
            LuaParser.validateSyntax(afterText).getOrThrow()
        }
        if (kind == FileKind.LUA) {
            val origFuncs = LUA_FUNCTION_DECL.findAll(beforeText).count()
            val modFuncs = LUA_FUNCTION_DECL.findAll(afterText).count()
            require(origFuncs == modFuncs) {
                "تغير عدد دوال Lua في $path ($origFuncs ⇢ $modFuncs)؛ أُلغي التعديل تلقائياً."
            }
            val origReqs = LUA_REQUIRE_CALL.findAll(beforeText).map { it.groupValues[1] }.toList()
            val modReqs = LUA_REQUIRE_CALL.findAll(afterText).map { it.groupValues[1] }.toList()
            require(origReqs == modReqs) {
                "تغيرت استدعاءات require في $path؛ أُلغي التعديل تلقائياً."
            }
        }
    }

    private fun resolveTargetEnglishUiFile(relativePaths: List<String>): String {
        val existing = relativePaths
            .map { it.replace('\\', '/') }
            .firstOrNull {
                TranslateTxtParser.isEnglishTranslatePath(it) &&
                    it.substringAfterLast('/').startsWith("UI_", ignoreCase = true)
            }
        if (existing != null) return existing

        val anyEn = relativePaths
            .map { it.replace('\\', '/') }
            .firstOrNull { TranslateTxtParser.isEnglishTranslatePath(it) }
        if (anyEn != null) {
            val dir = anyEn.substringBeforeLast('/')
            return "$dir/UI_EN.txt"
        }

        val build42 = relativePaths.any { it.replace('\\', '/').contains("42/media/", ignoreCase = true) }
        return if (build42) "42/media/lua/shared/Translate/EN/UI_EN.txt" else "media/lua/shared/Translate/EN/UI_EN.txt"
    }

    private fun insertKeyIntoTranslateTable(
        source: String,
        key: String,
        value: String,
        tableSuffix: String
    ): String {
        val (existingKeys, _) = TranslateTxtParser.parseKeysWithDuplicates(source)
        if (key in existingKeys) return source

        val safeSource = if (source.isBlank() || !Regex("""\b[A-Za-z_][A-Za-z0-9_]*_$tableSuffix\s*=\s*\{""").containsMatchIn(source)) {
            "UI_$tableSuffix = {\n}\n"
        } else {
            source
        }

        val tableMatch = Regex("""\b[A-Za-z_][A-Za-z0-9_]*_$tableSuffix\s*=\s*\{""").find(safeSource)
            ?: throw IllegalStateException("تعذر تحديد جدول _$tableSuffix")
        val openBrace = tableMatch.value.lastIndexOf('{') + tableMatch.range.first
        val tokens = LuaParser.tokenizeStrings(safeSource)
        val tokenRanges = tokens.associate { it.start to it.end }
        var depth = 1
        var i = openBrace + 1
        var closeIdx = -1
        while (i < safeSource.length) {
            val tEnd = tokenRanges[i]
            if (tEnd != null) {
                i = tEnd
                continue
            }
            when (safeSource[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        closeIdx = i
                        break
                    }
                }
            }
            i++
        }
        require(closeIdx >= 0) { "جدول _$tableSuffix غير مغلق بـ '}'." }

        val newline = if (safeSource.contains("\r\n")) "\r\n" else "\n"
        val before = safeSource.substring(0, closeIdx)
        val needsComma = Regex("""[^,\s{]\s*$""").containsMatchIn(before)
        val encodedVal = TranslatabilityRules.encodeTranslation(com.example.core.parsers.StringFormat.LUA_SHORT, value, '"')
        val row = "    $key = $encodedVal,"
        val prefix = before.trimEnd()
        return prefix + (if (needsComma) "," else "") + newline + row + newline + safeSource.substring(closeIdx)
    }

    private fun buildAutoUiKey(text: String): String {
        val slug = text.trim()
            .replace(Regex("""[^A-Za-z0-9]+"""), "_")
            .trim('_')
            .take(28)
            .ifBlank { "Text" }
        val hash = text.hashCode().toUInt().toString(16).take(4)
        return "UI_Auto_${slug}_$hash"
    }

    private fun formatDiffPreview(before: String, after: String): String {
        val diff = ModFileBrowserEngine.computeLineDiff(before, after, maxLines = 120)
        val changed = diff.filter { it.kind != DiffKind.EQUAL }
        if (changed.isEmpty()) return "لا توجد فروقات نصية."
        return changed.take(18).joinToString("\n") { line ->
            when (line.kind) {
                DiffKind.REMOVED -> "- [${line.oldLineNumber ?: "?"}] ${line.content}"
                DiffKind.ADDED -> "+ [${line.newLineNumber ?: "?"}] ${line.content}"
                DiffKind.EQUAL -> "  ${line.content}"
            }
        }
    }
}
