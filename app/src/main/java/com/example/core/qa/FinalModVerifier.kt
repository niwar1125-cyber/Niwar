package com.example.core.qa

import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.parsers.PzLanguageDetector
import com.example.core.parsers.TranslationStatus
import com.example.data.local.CodePatchEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipFile

data class VerificationCheckItem(
    val id: String,
    val titleAr: String,
    val passed: Boolean,
    val detailAr: String,
    val isBlocker: Boolean = !passed
)

data class FinalModVerificationReport(
    val checks: List<VerificationCheckItem>,
    val passedCount: Int,
    val totalChecks: Int,
    val autoFixedCount: Int,
    val remainingIssuesCount: Int,
    val requiresInGameTest: Boolean,
    val inGameTestNoteAr: String,
    val overallReadyForExport: Boolean,
    val summaryAr: String
)

object FinalModVerifier {

    private val CORRUPT_QMARK_RUN = Regex("""\?{3,}""")

    fun verify(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        codePatches: List<CodePatchEntity>,
        resolvedArabicCode: String = "AR"
    ): FinalModVerificationReport {
        val workspaceDir = File(project.workspaceDirPath)
        val relPaths = files.map { it.relativePath }
        val codeReport = LuaCodeRepairEngine.inspectProjectCode(workspaceDir, relPaths, resolvedArabicCode)
        val langProfile = PzLanguageDetector.analyze(relPaths, workspaceDir)

        val checks = mutableListOf<VerificationCheckItem>()

        // 1. Forgotten translatable strings
        val remainingEntries = entries.count {
            it.status != TranslationStatus.SKIPPED.name &&
                (it.translatedText.isBlank() || it.status == TranslationStatus.FAILED.name || it.status == TranslationStatus.PENDING.name)
        }
        checks.add(
            VerificationCheckItem(
                id = "untranslated",
                titleAr = "اكتمال النصوص القابلة للترجمة",
                passed = remainingEntries == 0,
                detailAr = if (remainingEntries == 0) {
                    "جميع النصوص (${entries.size}) مترجمة ولا توجد نصوص منسية."
                } else {
                    "يتبقى $remainingEntries نصاً غير مترجم أو فاشلاً."
                },
                isBlocker = false
            )
        )

        // 2. Missing getText keys
        val missingGetText = codeReport.issues.count { it.type == CodeIssueType.MISSING_GETTEXT_KEY }
        checks.add(
            VerificationCheckItem(
                id = "gettext_keys",
                titleAr = "سلامة مفاتيح getText",
                passed = missingGetText == 0,
                detailAr = if (missingGetText == 0) {
                    "جميع استدعاءات getText مطابقة لمفاتيح Translate/EN."
                } else {
                    "يوجد $missingGetText مفتاحاً مفقوداً في Translate/EN (يمكن إصلاحها تلقائياً)."
                }
            )
        )

        // 3. Corrupt ??? or U+FFFD text
        val corruptEntries = entries.count {
            it.translatedText.contains('\uFFFD') ||
                (CORRUPT_QMARK_RUN.containsMatchIn(it.translatedText) && !CORRUPT_QMARK_RUN.containsMatchIn(it.sourceText))
        }
        val corruptFiles = codeReport.issues.count { it.type == CodeIssueType.CORRUPT_TEXT }
        val totalCorrupt = corruptEntries + corruptFiles
        checks.add(
            VerificationCheckItem(
                id = "corrupt_chars",
                titleAr = "خلو النصوص من ??? أو ترميز تالف",
                passed = totalCorrupt == 0,
                detailAr = if (totalCorrupt == 0) {
                    "لا توجد أي علامات استفهام مشبوهة أو محارف تالفة."
                } else {
                    "تم رصد $totalCorrupt موضعاً يحتوي ??? أو ترميزاً تالفاً."
                }
            )
        )

        // 4. Lua, JSON & XML syntax valid
        val luaSyntaxErrs = codeReport.issues.count { it.type == CodeIssueType.LUA_SYNTAX_ERROR }
        val structuredSyntaxErrs = codeReport.issues.count {
            it.type == CodeIssueType.JSON_SYNTAX_ERROR || it.type == CodeIssueType.XML_SYNTAX_ERROR
        }
        val totalSyntaxErrs = luaSyntaxErrs + structuredSyntaxErrs
        checks.add(
            VerificationCheckItem(
                id = "lua_syntax",
                titleAr = "صحة صياغة Lua وJSON وXML",
                passed = totalSyntaxErrs == 0,
                detailAr = if (totalSyntaxErrs == 0) {
                    "جميع ملفات Lua (${codeReport.luaFilesCount}) وJSON وXML سليمة الصياغة والأقواس."
                } else {
                    "توجد أخطاء صياغة تتطلب مراجعة: Lua=$luaSyntaxErrs · JSON/XML=$structuredSyntaxErrs."
                }
            )
        )

        // 5. language.txt validity
        val missingLangTxt = codeReport.issues.count { it.type == CodeIssueType.MISSING_LANGUAGE_TXT }
        val langCheckOk = missingLangTxt == 0 || langProfile.translateRoots.isEmpty()
        checks.add(
            VerificationCheckItem(
                id = "language_txt",
                titleAr = "صحة ملف language.txt الرسمي",
                passed = langCheckOk,
                detailAr = if (langCheckOk) {
                    "ملف language.txt متوفر وبصيغة UTF-8 (أو سيُنشأ تلقائياً عند التصدير)."
                } else {
                    "ملف language.txt مفقود أو ناقص في $missingLangTxt جذور؛ شغّل الإصلاح أو التصدير."
                },
                isBlocker = false
            )
        )

        // 6. BOM / Encoding / Safe Paths
        val encodingIssues = codeReport.issues.count {
            it.type == CodeIssueType.UTF8_BOM_PRESENT || it.type == CodeIssueType.NON_UTF8_ENCODING
        }
        val badPaths = relPaths.count { it.contains("..") || it.startsWith("/") }
        checks.add(
            VerificationCheckItem(
                id = "encoding_paths",
                titleAr = "ترميز UTF-8 بدون BOM وسلامة المسارات",
                passed = encodingIssues == 0 && badPaths == 0,
                detailAr = if (encodingIssues == 0 && badPaths == 0) {
                    "جميع المسارات آمنة والملفات نظيفة من UTF-8 BOM."
                } else {
                    "مشاكل ترميز/BOM: $encodingIssues · مسارات غير صالحة: $badPaths."
                }
            )
        )

        // 7. No conflicting AR + ARB tables
        val arConflicts = codeReport.issues.count {
            it.type == CodeIssueType.CONFLICTING_AR_ARB || it.type == CodeIssueType.TRANSLATE_TABLE_MISMATCH
        }
        checks.add(
            VerificationCheckItem(
                id = "duplicate_langs",
                titleAr = "عدم تعارض جداول AR و ARB",
                passed = arConflicts == 0,
                detailAr = if (arConflicts == 0) {
                    "لا يوجد تضارب في أسماء الجداول أو مجلدات اللغة."
                } else {
                    "رُصد $arConflicts تعارضاً في الجداول أو مجلدات AR/ARB."
                }
            )
        )

        // 8. Functions preserved
        val activePatches = codePatches.filter { !it.reverted }
        val qaPlaceholdersOk = entries.none {
            it.translatedText.isNotBlank() && PlaceholderProtector.hasMismatch(it.sourceText, it.translatedText)
        }
        checks.add(
            VerificationCheckItem(
                id = "functions_placeholders",
                titleAr = "سلامة دوال المود والمتغيرات (%1\$s)",
                passed = qaPlaceholdersOk && luaSyntaxErrs == 0,
                detailAr = if (qaPlaceholdersOk) {
                    "تمت المحافظة على ${codeReport.totalFunctionsCount} دالة Lua و ${codeReport.totalRequireCount} استدعاء require وجميع المتغيرات."
                } else {
                    "يوجد اختلاف في بعض المتغيرات المحمية (%s / <LINE>)."
                }
            )
        )

        // 9. ZIP integrity check (if already exported)
        val zipFile = project.lastExportedPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        var zipOk = false
        var zipDetail = "لم يُصدّر ملف ZIP النهائي بعد — صدّر الأرشيف للتحقق من CRC32."
        if (zipFile != null) {
            runCatching {
                var verifiedEntries = 0
                ZipFile(zipFile, StandardCharsets.UTF_8).use { zf ->
                    val buf = ByteArray(16 * 1024)
                    for (e in zf.entries().asSequence()) {
                        if (e.isDirectory) continue
                        val crc = CRC32()
                        zf.getInputStream(e).use { input ->
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                crc.update(buf, 0, r)
                            }
                        }
                        require(e.crc == -1L || crc.value == e.crc) { "CRC غير متطابق: ${e.name}" }
                        verifiedEntries++
                    }
                }
                zipOk = verifiedEntries > 0
                zipDetail = "تم فتح ${zipFile.name} والتحقق من CRC32 لـ $verifiedEntries ملفاً بنجاح."
            }.onFailure { err ->
                zipOk = false
                zipDetail = "فشل فحص ZIP: ${err.message}"
            }
        }
        checks.add(
            VerificationCheckItem(
                id = "zip_crc32",
                titleAr = "سلامة حزمة ZIP (CRC32)",
                passed = zipOk,
                detailAr = zipDetail,
                isBlocker = false
            )
        )

        val passed = checks.count { it.passed }
        val blockers = checks.count { !it.passed && it.isBlocker }
        val autoFixed = activePatches.size
        val inGameNote = "ملاحظة تقنية: التحقق البرمجي وفحص UTF-8 وCRC32 يضمنان سلامة الملفات، لكن العرض الفعلي للخط العربي داخل محرك Project Zomboid يتطلب اختبار المود على اللعبة."

        return FinalModVerificationReport(
            checks = checks,
            passedCount = passed,
            totalChecks = checks.size,
            autoFixedCount = autoFixed,
            remainingIssuesCount = checks.count { !it.passed },
            requiresInGameTest = true,
            inGameTestNoteAr = inGameNote,
            overallReadyForExport = blockers == 0,
            summaryAr = "اجتاز $passed/${checks.size} فحوصات · إصلاحات مطبقة: $autoFixed · مشاكل مانعة: $blockers"
        )
    }
}
