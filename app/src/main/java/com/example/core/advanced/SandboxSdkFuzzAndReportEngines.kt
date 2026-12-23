package com.example.core.advanced

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.example.core.exchange.ComprehensiveProjectReport
import com.example.core.files.DiffLine
import com.example.core.files.ModFileBrowserEngine
import com.example.core.games.GameType
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.FileKind
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.TranslateTxtParser
import com.example.core.parsers.XmlModParser
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.TranslationProgressCalculator
import com.example.core.zip.ExportReport
import com.example.core.zip.ZipEngine
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import org.apache.commons.compress.archivers.zip.ZipFile as CommonsZipFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

// =====================================================================
// 9 (Doc2). LOCALIZATION PREVIEW SANDBOX
// =====================================================================

data class PreviewSandboxItem(
    val entryId: Long,
    val filePath: String,
    val uiRole: UiElementRole,
    val sourceText: String,
    val translatedArabic: String,
    val rtlFormattedPreview: String,
    val mixedBidiDetected: Boolean,
    val highlightedPlaceholders: List<String>,
    val measuredSourcePx: Float,
    val measuredArabicPx: Float,
    val overflowRisk: Boolean,
    val overflowWarningAr: String,
    val beforeAfterDiff: List<DiffLine>
)

data class PreviewSandboxReport(
    val items: List<PreviewSandboxItem>,
    val overflowRiskCount: Int,
    val mixedBidiCount: Int,
    val disclaimerAr: String,
    val summaryAr: String
)

object LocalizationPreviewSandbox {
    private val LATIN_IN_AR = Regex("""[A-Za-z0-9_]{2,}""")
    private val ARABIC_CHAR = Regex("""[\u0600-\u06FF]""")

    fun generate(
        entries: List<TranslationEntryEntity>,
        contexts: Map<Long, ReconstructedSourceContext>,
        maxItems: Int = 60
    ): PreviewSandboxReport {
        val paint = runCatching { Paint().apply { textSize = 15f } }.getOrNull()
        val translatedOrPending = entries
            .filter { it.translatedText.isNotBlank() || it.sourceText.isNotBlank() }
            .sortedByDescending { it.translatedText.isNotBlank() }
            .take(maxItems)

        val items = translatedOrPending.map { e ->
            val role = contexts[e.id]?.uiRole ?: ContextAndConstraintEngine.classifyUiRole(e)
            val dst = e.translatedText
            val srcPx = paint?.measureText(e.sourceText) ?: (e.sourceText.length * 8.5f)
            val dstPx = if (dst.isNotBlank()) (paint?.measureText(dst) ?: (dst.length * 8.5f)) else 0f
            val overflow = dst.isNotBlank() &&
                ((role in setOf(UiElementRole.BUTTON, UiElementRole.MENU, UiElementRole.TITLE) && dst.length > role.maxRecommendedChars) ||
                    (srcPx > 20f && dstPx / srcPx > 1.45f))
            val mixed = dst.isNotBlank() && ARABIC_CHAR.containsMatchIn(dst) && LATIN_IN_AR.containsMatchIn(dst)
            val phs = PlaceholderProtector.extractTokens(e.sourceText)
            val rtlPreview = if (dst.isBlank()) {
                "(بانتظار الترجمة) ${e.sourceText}"
            } else {
                // Keep Unicode RTL directional isolate clean without scrambling letters
                "\u2067$dst\u2069"
            }
            val warn = if (overflow) {
                "تنبيه طول النص في ${role.labelAr}: ${dst.length} حرفاً (${dstPx.toInt()}px مقابل ${srcPx.toInt()}px)."
            } else ""
            val diff = if (dst.isNotBlank()) {
                ModFileBrowserEngine.computeLineDiff(e.sourceText, dst)
            } else emptyList()

            PreviewSandboxItem(
                entryId = e.id,
                filePath = e.filePath,
                uiRole = role,
                sourceText = e.sourceText,
                translatedArabic = dst,
                rtlFormattedPreview = rtlPreview,
                mixedBidiDetected = mixed,
                highlightedPlaceholders = phs,
                measuredSourcePx = srcPx,
                measuredArabicPx = dstPx,
                overflowRisk = overflow,
                overflowWarningAr = warn,
                beforeAfterDiff = diff
            )
        }
        val overflowCnt = items.count { it.overflowRisk }
        val bidiCnt = items.count { it.mixedBidiDetected }
        return PreviewSandboxReport(
            items = items,
            overflowRiskCount = overflowCnt,
            mixedBidiCount = bidiCnt,
            disclaimerAr = "ملاحظة أمانة تقنية: هذه معاينة تقديرية داخل التطبيق لاتجاه RTL/BiDi وطول الأزرار؛ التحقق النهائي من خطوط ومقاسات نوافذ اللعبة يتطلب التجربة داخل اللعبة نفسها.",
            summaryAr = "معاينة ${items.size} عنصراً · احتمالية تجاوز عرض الزر: $overflowCnt · نصوص مختلطة AR/EN: $bidiCnt"
        )
    }
}

// =====================================================================
// 13 (Doc2). COMMUNITY EXTENSION SDK (SAFE INTERFACES, NO DCL)
// =====================================================================

enum class ExtensionCapability(val labelAr: String) {
    READ_ONLY_EXTRACTOR("استخراج نصوص للقراءة فقط"),
    GAME_PROFILE_DESCRIPTOR("تعريف قواعد لعبة جديدة"),
    VALIDATION_RULE("قاعدة فحص جودة إضافية")
}

data class ExtensionManifest(
    val id: String,
    val nameAr: String,
    val version: String,
    val author: String,
    val capabilities: Set<ExtensionCapability>,
    val descriptionAr: String
)

data class ExtensionValidationResult(
    val accepted: Boolean,
    val reasonsAr: List<String>
)

interface ModExtractorExtension {
    val manifest: ExtensionManifest
    fun supportsFile(relativePath: String): Boolean
    fun extractStrings(relativePath: String, content: String): List<String>
}

interface GameProfileExtension {
    val manifest: ExtensionManifest
    fun createProfile(): GameRuleProfile
}

interface ValidationRuleExtension {
    val manifest: ExtensionManifest
    fun validate(entry: TranslationEntryEntity): String?
}

data class RegisteredExtensionEntry(
    val manifest: ExtensionManifest,
    val enabled: Boolean,
    val kindLabelAr: String
)

object CommunityExtensionRegistry {
    private val forbiddenIdChars = Regex("""\.\.|/|\\|\.dex|\.jar|\.so|dalvik|classloader""", RegexOption.IGNORE_CASE)
    private val extractors = linkedMapOf<String, Pair<ModExtractorExtension, Boolean>>()
    private val profiles = linkedMapOf<String, Pair<GameProfileExtension, Boolean>>()
    private val validators = linkedMapOf<String, Pair<ValidationRuleExtension, Boolean>>()

    init {
        registerExtractor(RenPyScriptSampleExtension())
        registerGameProfile(GodotSampleProfileExtension())
        registerValidationRule(NoDoubleQuestionMarkValidationExtension())
    }

    fun validateManifest(manifest: ExtensionManifest): ExtensionValidationResult {
        val reasons = mutableListOf<String>()
        if (manifest.id.isBlank() || manifest.id.length < 3) {
            reasons.add("معرف الإضافة قصير أو فارغ.")
        }
        if (forbiddenIdChars.containsMatchIn(manifest.id) ||
            forbiddenIdChars.containsMatchIn(manifest.nameAr) ||
            forbiddenIdChars.containsMatchIn(manifest.descriptionAr)
        ) {
            reasons.add("مرفوض أمنياً: يُمنع تحميل أي شيفرة تنفيذية (.dex/.jar/.so) أو مسارات خارج النطاق.")
        }
        if (manifest.capabilities.isEmpty()) {
            reasons.add("يجب تحديد صلاحية صريحة واحدة على الأقل للإضافة.")
        }
        return ExtensionValidationResult(reasons.isEmpty(), reasons)
    }

    fun registerExtractor(ext: ModExtractorExtension): ExtensionValidationResult {
        val res = validateManifest(ext.manifest)
        if (res.accepted) extractors[ext.manifest.id] = ext to true
        return res
    }

    fun registerGameProfile(ext: GameProfileExtension): ExtensionValidationResult {
        val res = validateManifest(ext.manifest)
        if (res.accepted) {
            profiles[ext.manifest.id] = ext to true
            GameRuleProfileRegistry.registerProfile(ext.createProfile())
        }
        return res
    }

    fun registerValidationRule(ext: ValidationRuleExtension): ExtensionValidationResult {
        val res = validateManifest(ext.manifest)
        if (res.accepted) validators[ext.manifest.id] = ext to true
        return res
    }

    fun setExtensionEnabled(id: String, enabled: Boolean) {
        extractors[id]?.let { extractors[id] = it.first to enabled }
        profiles[id]?.let { profiles[id] = it.first to enabled }
        validators[id]?.let { validators[id] = it.first to enabled }
    }

    fun listRegistered(): List<RegisteredExtensionEntry> = buildList {
        extractors.values.forEach { (ext, en) ->
            add(RegisteredExtensionEntry(ext.manifest, en, "محلل صيغ (ModExtractorExtension)"))
        }
        profiles.values.forEach { (ext, en) ->
            add(RegisteredExtensionEntry(ext.manifest, en, "ملف لعبة (GameProfileExtension)"))
        }
        validators.values.forEach { (ext, en) ->
            add(RegisteredExtensionEntry(ext.manifest, en, "قاعدة فحص (ValidationRuleExtension)"))
        }
    }

    fun runEnabledValidators(entries: List<TranslationEntryEntity>): List<Pair<Long, String>> {
        val activeRules = validators.values.filter { it.second }.map { it.first }
        if (activeRules.isEmpty()) return emptyList()
        val issues = mutableListOf<Pair<Long, String>>()
        for (e in entries) {
            for (rule in activeRules) {
                val err = rule.validate(e)
                if (!err.isNullOrBlank()) {
                    issues.add(e.id to "[${rule.manifest.nameAr}] $err")
                }
            }
        }
        return issues
    }

    const val SDK_DOCUMENTATION_AR: String = """
دليل تطوير إضافات Community Extension SDK (آمن متوافق مع Android / Google Play):

1. القيود الأمنية الإلزامية:
- يُمنع تحميل أي شيفرات ديناميكية (.dex أو .jar أو .so أو DexClassLoader).
- تعمل الإضافات عبر واجهات Kotlin معزولة الصلاحيات (Read-Only Extraction / Profiles / Validation Rules) ولا تملك حذف ملفات المود الخام.

2. الواجهات المتاحة:
- ModExtractorExtension: لتعريف صيغ ملفات ألعاب جديدة عبر supportsFile() و extractStrings().
- GameProfileExtension: لتزويد المحرك بمسارات اللغة وقواعد التصدير عبر createProfile().
- ValidationRuleExtension: لإضافة قواعد فحص لغوية أو برمجية مخصصة عبر validate().

3. الإضافات النموذجية المدمجة فعلياً:
- renpy_rpy_extractor (استخراج حوارات .rpy)
- godot_loc_profile (تعريف ملف قواعد Godot CSV/PO)
- no_corrupt_qmark_rule (كشف علامات ??? أو محارف U+FFFD التالفة)
"""
}

class RenPyScriptSampleExtension : ModExtractorExtension {
    override val manifest = ExtensionManifest(
        id = "renpy_rpy_extractor",
        nameAr = "مستخرج نصوص Ren'Py (.rpy)",
        version = "1.0.0",
        author = "Community SDK Sample",
        capabilities = setOf(ExtensionCapability.READ_ONLY_EXTRACTOR),
        descriptionAr = "إضافة نموذجية عاملة لاستخراج جمل الحوار داخل ملفات .rpy دون تعديل منطق المشاهد."
    )
    private val lineQuoted = Regex("""(?:say|narrator|"[A-Za-z0-9_]+")?\s*"([^"\n]{2,})"|old\s+"([^"\n]{2,})"""")
    override fun supportsFile(relativePath: String): Boolean = relativePath.endsWith(".rpy", ignoreCase = true)
    override fun extractStrings(relativePath: String, content: String): List<String> =
        lineQuoted.findAll(content).mapNotNull { m -> (m.groupValues[1].ifBlank { m.groupValues[2] }).takeIf { it.isNotBlank() } }.toList()
}

class GodotSampleProfileExtension : GameProfileExtension {
    override val manifest = ExtensionManifest(
        id = "godot_loc_profile",
        nameAr = "ملف قواعد Godot (.csv / .po)",
        version = "1.0.0",
        author = "Community SDK Sample",
        capabilities = setOf(ExtensionCapability.GAME_PROFILE_DESCRIPTOR),
        descriptionAr = "يضيف تعريف محرك Godot 4 (CSV & Gettext PO) إلى سجل ملفات قواعد الألعاب."
    )
    override fun createProfile(): GameRuleProfile = GameRuleProfile(
        id = "godot_csv_po",
        gameType = GameType.GENERIC_JSON_INI_MOD,
        gameNameAr = "Godot Engine (CSV / Gettext PO)",
        fileTypesAr = ".csv, .po, .pot, .json",
        languagePathsAr = "localization/*.csv (أعمدة en/ar) أو locale/ar.po",
        loadingMechanismAr = "TranslationServer يقرأ مفاتيح rows/msgid تلقائياً حسب رمز اللغة ar.",
        extractionRulesAr = "استخراج عمود en في CSV أو msgid/msgstr في PO مع حماية {0} و %s.",
        generationRulesAr = "تعبئة عمود ar أو msgstr بترميز UTF-8 مع الحفاظ على معرفات المفاتيح.",
        saveRulesAr = "التحقق من علامات الاقتباس في CSV وهياكل Gettext قبل حفظ الملف.",
        testingProcedureAr = "إعادة وضع ملفات .csv/.po داخل حزمة المود واختبار تبديل اللغة إلى العربية."
    )
}

class NoDoubleQuestionMarkValidationExtension : ValidationRuleExtension {
    override val manifest = ExtensionManifest(
        id = "no_corrupt_qmark_rule",
        nameAr = "كاشف الترميز التالف (???)",
        version = "1.0.0",
        author = "Community SDK Sample",
        capabilities = setOf(ExtensionCapability.VALIDATION_RULE),
        descriptionAr = "قاعدة فحص تمنع مرور أي ترجمة تحتوي على ??? غير موجودة في النص الأصلي."
    )
    override fun validate(entry: TranslationEntryEntity): String? {
        if (entry.translatedText.isBlank()) return null
        val srcQ = entry.sourceText.contains("???")
        return if (!srcQ && (entry.translatedText.contains("???") || entry.translatedText.contains('\uFFFD'))) {
            "وجود علامات ترميز تالفة (??? أو U+FFFD) في الترجمة."
        } else null
    }
}

// =====================================================================
// 14 (Doc2). PARSER FUZZ TESTING SUITE
// =====================================================================

data class FuzzCaseResult(
    val caseId: String,
    val titleAr: String,
    val passed: Boolean,
    val detailAr: String,
    val durationMs: Long
)

data class FuzzSuiteReport(
    val totalCases: Int,
    val passedCases: Int,
    val failedCases: Int,
    val totalDurationMs: Long,
    val results: List<FuzzCaseResult>,
    val summaryAr: String
)

object ParserFuzzTestingEngine {
    fun runFullSuite(tempCacheDir: File): FuzzSuiteReport {
        val suiteStart = System.currentTimeMillis()
        val results = mutableListOf<FuzzCaseResult>()

        fun executeCase(id: String, title: String, block: () -> Pair<Boolean, String>) {
            val t0 = System.currentTimeMillis()
            val outcome = runCatching(block)
            val elapsed = System.currentTimeMillis() - t0
            if (outcome.isSuccess) {
                val (ok, msg) = outcome.getOrThrow()
                results.add(FuzzCaseResult(id, title, ok, msg, elapsed))
            } else {
                results.add(
                    FuzzCaseResult(
                        id,
                        title,
                        false,
                        "انهيار غير متوقع: ${outcome.exceptionOrNull()?.message}",
                        elapsed
                    )
                )
            }
        }

        // 1. Empty file
        executeCase("fuzz_empty", "ملف فارغ تماماً (0 بايت)") {
            val f = File(tempCacheDir, "fuzz_empty.lua").apply { writeText("") }
            try {
                val (_, list) = FileAnalyzer.analyzeFile("media/lua/fuzz_empty.lua", f, 0L)
                true to "اجتاز بأمان دون انهيار (استخرج ${list.size} عنصراً)."
            } finally {
                f.delete()
            }
        }

        // 2. Huge 220KB file
        executeCase("fuzz_huge", "ملف ضخم (220KB من النصوص المتصلة)") {
            val big = buildString(225_000) {
                append("UI_EN = {\n")
                repeat(4500) { idx -> append("  UI_Key_$idx = \"Sample mod text line $idx\",\n") }
                append("}\n")
            }
            val parsed = TranslateTxtParser.readEntries(big)
            (parsed.size == 4500) to "عولج ملف 220KB بنجاح واستخرج ${parsed.size} نصاً."
        }

        // 3. Truncated Lua string / unclosed long bracket
        executeCase("fuzz_unclosed_lua", "ملف Lua مقطوع وأقواس غير مغلقة") {
            val broken = """
                local title = "Unclosed quote string
                local block = [[Long bracket without end...
                function BrokenMod()
            """.trimIndent()
            val v = LuaParser.validateSyntax(broken)
            val tmpLua = File(tempCacheDir, "fuzz_broken.lua").apply { writeText(broken) }
            try {
                val (rep, ext) = FileAnalyzer.analyzeFile("media/lua/client/broken.lua", tmpLua, 1L)
                (!v.isSuccess && rep.skipOrErrorReason != null) to "رصد الخطأ التركيبي بأمان عبر FileAnalyzer دون انهيار (${ext.size} عنصر): ${rep.skipOrErrorReason}"
            } finally {
                tmpLua.delete()
            }
        }

        // 4. Unclosed braces in Translate table
        executeCase("fuzz_unclosed_translate", "جدول Translate مقطوع النهاية") {
            val broken = "UI_EN = {\n  UI_Open = \"Open\",\n  UI_Close = \"Close\""
            val v = LuaParser.validateSyntax(broken)
            (!v.isSuccess) to "كشف عدم إغلاق الأقواس دون استثناءات."
        }

        // 5. Corrupt UTF-8 bytes
        executeCase("fuzz_bad_utf8", "بايتات UTF-8 معطوبة ومختلطة") {
            val rawBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xC3.toByte(), 0x28, 0x48, 0x65, 0x6C, 0x6C, 0x6F)
            val f = File(tempCacheDir, "fuzz_bad.txt").apply { writeBytes(rawBytes) }
            try {
                val decoded = FileAnalyzer.decodeModTextWithFallback(rawBytes)
                val (rep, _) = FileAnalyzer.analyzeFile("media/lua/shared/Translate/EN/UI_EN.txt", f, 1L)
                decoded.isNotEmpty() to "تمت المعالجة الآمنة للترميز المختلط (${rep.statusLabel})."
            } finally {
                f.delete()
            }
        }

        // 6. Malformed JSON & XML
        executeCase("fuzz_broken_json_xml", "JSON و XML مشوّهة") {
            val jOk = JsonModParser.validateSyntax("{\"title\": \"Open\", ").isFailure
            val xOk = XmlModParser.validateSyntax("<root><item>Hello").isFailure
            (jOk && xOk) to "رفض JSON و XML المعطوبين بدقة دون توقف."
        }

        // 7. Corrupt ZIP bytes
        executeCase("fuzz_corrupt_zip", "ملف ZIP تالف / مبتور") {
            val badZip = File(tempCacheDir, "fuzz_corrupt.zip").apply {
                writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x11, 0x22, 0x33))
            }
            val dest = File(tempCacheDir, "fuzz_corrupt_out")
            val caught = try {
                ZipEngine.extractArchive(badZip, "fuzz_corrupt.zip", dest)
                false
            } catch (_: Exception) {
                true
            } finally {
                badZip.delete()
                dest.deleteRecursively()
            }
            caught to "اكتُشف الأرشيف التالف ورُفض بأمان."
        }

        // 8. ZIP Slip path traversal
        executeCase("fuzz_zip_slip", "مسار خبيث ZIP Slip (../../evil)") {
            val blocked = runCatching { ZipEngine.sanitizeZipPath("../../etc/passwd") }.isFailure &&
                runCatching { ZipEngine.sanitizeZipPath("/absolute/path.lua") }.isFailure
            blocked to "صُدّت مسارات الاختراق ../../ والمسارات المطلقة بنجاح."
        }

        // 9. PNG disguised as .lua
        executeCase("fuzz_png_as_lua", "صورة PNG مموّهة بامتداد .lua") {
            val fakeLua = File(tempCacheDir, "fake_image.lua").apply {
                writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01))
            }
            try {
                val fp = SecurityAndResourceEngines.scanUnknownFormatsAndHiddenResources(
                    tempCacheDir,
                    listOf(ModFileEntity(projectId = "fuzz", relativePath = "fake_image.lua", kind = "LUA", sizeBytes = 10, crc32 = 1L, extractedCount = 0, statusLabel = "متجاهل"))
                ).firstOrNull()
                val ok = fp != null && fp.isBinary && fp.extensionMismatch && fp.detectedSignatureType.contains("PNG")
                ok to (fp?.recommendedAnalyzerAr ?: "فشل التعرف على التمويه")
            } finally {
                fakeLua.delete()
            }
        }

        // 10. Compiled Lua bytecode disguised as .txt
        executeCase("fuzz_luac_as_txt", "ملف Bytecode مترجم (LUAC) مموّه كـ .txt") {
            val fakeTxt = File(tempCacheDir, "compiled.txt").apply {
                writeBytes(byteArrayOf(0x1B, 0x4C, 0x75, 0x61, 0x51, 0x00, 0x01))
            }
            try {
                val fp = SecurityAndResourceEngines.scanUnknownFormatsAndHiddenResources(
                    tempCacheDir,
                    listOf(ModFileEntity(projectId = "fuzz", relativePath = "compiled.txt", kind = "TEXT", sizeBytes = 7, crc32 = 1L, extractedCount = 0, statusLabel = "متجاهل"))
                ).firstOrNull()
                val ok = fp != null && fp.isBinary && fp.detectedSignatureType.contains("LUAC")
                ok to (fp?.recommendedAnalyzerAr ?: "فشل التعرف")
            } finally {
                fakeTxt.delete()
            }
        }

        val passed = results.count { it.passed }
        val failed = results.size - passed
        val totalMs = System.currentTimeMillis() - suiteStart
        return FuzzSuiteReport(
            totalCases = results.size,
            passedCases = passed,
            failedCases = failed,
            totalDurationMs = totalMs,
            results = results,
            summaryAr = "اختبار الضغط والمدخلات الشاذة: اجتاز $passed من ${results.size} (${totalMs}ms)"
        )
    }
}

// =====================================================================
// 14 (Doc1). RELEASE PACKAGE VERIFICATION (OPEN & AUDIT ACTUAL ZIP)
// =====================================================================

data class ReleasePackageVerificationReport(
    val verified: Boolean,
    val archiveName: String,
    val archiveSizeBytes: Long,
    val entryCount: Int,
    val crcVerifiedCount: Int,
    val hasArabicFolder: Boolean,
    val hasLanguageTxt: Boolean,
    val missingCriticalFiles: List<String>,
    val issuesAr: List<String>,
    val summaryAr: String
)

object ReleasePackageVerifier {
    fun verifyZipPackage(
        zipFile: File,
        expectedOriginalFiles: List<String>,
        expectedArabicCode: String = "AR",
        requireArabicFolder: Boolean = true,
        requireLanguageTxt: Boolean = true
    ): ReleasePackageVerificationReport {
        val issues = mutableListOf<String>()
        if (!zipFile.exists() || zipFile.length() == 0L) {
            return ReleasePackageVerificationReport(
                verified = false,
                archiveName = zipFile.name,
                archiveSizeBytes = 0L,
                entryCount = 0,
                crcVerifiedCount = 0,
                hasArabicFolder = false,
                hasLanguageTxt = false,
                missingCriticalFiles = emptyList(),
                issuesAr = listOf("ملف ZIP الناتج غير موجود أو فارغ."),
                summaryAr = "فشل التحقق: ملف الحزمة غير موجود."
            )
        }

        val foundPaths = linkedSetOf<String>()
        var crcOk = 0
        var entryTotal = 0

        @Suppress("DEPRECATION")
        val openRes = runCatching {
            CommonsZipFile(zipFile, "UTF-8", true).use { zf ->
                val enumEntries = zf.entries
                while (enumEntries.hasMoreElements()) {
                    val entry = enumEntries.nextElement()
                    if (entry.isDirectory) continue
                    val safe = runCatching { ZipEngine.sanitizeZipPath(entry.name) }.getOrNull()
                    if (safe == null) {
                        issues.add("مسار غير آمن داخل الأرشيف: ${entry.name}")
                        continue
                    }
                    entryTotal++
                    foundPaths.add(safe)
                    val crc = CRC32()
                    val buf = ByteArray(16 * 1024)
                    zf.getInputStream(entry).use { inp ->
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            crc.update(buf, 0, r)
                        }
                    }
                    if (entry.crc == -1L || crc.value == entry.crc) {
                        crcOk++
                    } else {
                        issues.add("اختلاف CRC32 للملف: $safe")
                    }
                }
            }
        }
        if (openRes.isFailure) {
            issues.add("تعذر فتح الأرشيف وفحصه: ${openRes.exceptionOrNull()?.message}")
        }

        if (entryTotal == 0) {
            issues.add("الأرشيف فارغ ولا يحتوي على أي ملفات.")
        }

        val missingCritical = expectedOriginalFiles.filter { orig ->
            val low = orig.lowercase(Locale.ROOT)
            (low.endsWith("mod.info") || low.endsWith(".lua") || TranslateTxtParser.isEnglishTranslatePath(orig)) &&
                orig !in foundPaths
        }
        if (missingCritical.isNotEmpty()) {
            issues.add("نقص ${missingCritical.size} ملفاً أساسياً بعد البناء (مثل ${missingCritical.first()}).")
        }

        val arMarker = "/Translate/${expectedArabicCode.lowercase(Locale.ROOT)}/"
        val hasArDir = foundPaths.any { p ->
            val low = p.lowercase(Locale.ROOT)
            low.contains("/translate/ar/") || low.contains("/translate/arb/") || low.contains(arMarker)
        }
        val hasLangTxt = foundPaths.any { p ->
            val low = p.lowercase(Locale.ROOT)
            low.endsWith("/language.txt") && (low.contains("/ar/") || low.contains("/arb/"))
        }

        if (requireArabicFolder && !hasArDir && expectedOriginalFiles.any { TranslateTxtParser.isTranslatePath(it) }) {
            issues.add("لم يُعثر على مجلد Translate/$expectedArabicCode داخل الحزمة النهائية.")
        }
        if (requireLanguageTxt && hasArDir && !hasLangTxt) {
            issues.add("ملف language.txt مفقود داخل مجلد اللغة العربية.")
        }

        val verified = issues.isEmpty() && entryTotal > 0 && crcOk == entryTotal
        val summary = if (verified) {
            "تم فتح الأرشيف (${zipFile.name}) والتحقق من $entryTotal ملفاً (CRC32 سليم $crcOk/$entryTotal · العربية: ${if (hasArDir) "نعم" else "مضمن"} · language.txt: ${if (hasLangTxt) "موجود" else "-"})"
        } else {
            "تنبيه سلامة الحزمة: ${issues.firstOrNull() ?: "راجع التحذيرات"}"
        }
        return ReleasePackageVerificationReport(
            verified = verified,
            archiveName = zipFile.name,
            archiveSizeBytes = zipFile.length(),
            entryCount = entryTotal,
            crcVerifiedCount = crcOk,
            hasArabicFolder = hasArDir,
            hasLanguageTxt = hasLangTxt,
            missingCriticalFiles = missingCritical,
            issuesAr = issues,
            summaryAr = summary
        )
    }
}

// =====================================================================
// 15 (Doc1). MULTI-FORMAT PROJECT REPORT EXPORTER (HTML / PDF / JSON)
// =====================================================================

object MultiFormatReportExporter {

    fun buildHtmlReport(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        comprehensive: ComprehensiveProjectReport,
        evidenceReport: TranslationEvidenceReport?,
        releaseVerification: ReleasePackageVerificationReport?
    ): String {
        val metrics = TranslationProgressCalculator.calculate(project, files, entries, null)
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        val modifiedFiles = files.filter { f ->
            entries.any { it.filePath == f.relativePath && it.translatedText.isNotBlank() }
        }

        return buildString {
            appendLine("""<!DOCTYPE html>""")
            appendLine("""<html dir="rtl" lang="ar">""")
            appendLine("""<head><meta charset="UTF-8"><title>تقرير تعريب ${esc(project.modDisplayName.ifBlank { project.archiveName })}</title>""")
            appendLine("""<style>body{font-family:sans-serif;background:#f7f8fa;color:#1d2430;margin:24px;line-height:1.6} .card{background:#fff;border:1px solid #d9e0ea;border-radius:10px;padding:16px;margin-bottom:16px} h1,h2{color:#0f4c81} table{width:100%;border-collapse:collapse;margin-top:8px} th,td{border:1px solid #dde3ec;padding:8px;text-align:right;font-size:13px} th{background:#eef4fb} .ok{color:#1b7f43;font-weight:bold} .warn{color:#b26a00;font-weight:bold} .bad{color:#b3261e;font-weight:bold}</style></head><body>""")
            appendLine("""<div class="card"><h1>تقرير مشروع التعريب الاحترافي</h1>""")
            appendLine("""<p><strong>اسم اللعبة:</strong> ${esc(project.gameType)} | <strong>المود:</strong> ${esc(project.modDisplayName.ifBlank { project.archiveName })} (${esc(project.modVersion.ifBlank { "1.0" })}) | <strong>التاريخ:</strong> $dateStr</p>""")
            appendLine("""<p><strong>الملفات:</strong> إجمالي ${files.size} (مدعومة ${project.supportedFiles} · محللة ${metrics.analyzedFilesCount})</p>""")
            appendLine("""<p><strong>النصوص:</strong> إجمالي ${metrics.totalStrings} · <span class="ok">مترجمة ${metrics.translatedSuccessCount}</span> · <span class="warn">قيد المراجعة ${metrics.needsReviewCount}</span> · غير مترجمة ${metrics.untranslatedCount} · <span class="bad">فاشلة ${metrics.failedCount}</span></p>""")
            appendLine("""<p><strong>نسبة الإنجاز الحقيقية:</strong> ${"%.1f".format(Locale.US, metrics.completionPercent)}% | <strong>نسبة النجاح:</strong> ${"%.1f".format(Locale.US, metrics.successRatePercent)}%</p></div>""")

            if (evidenceReport != null) {
                appendLine("""<div class="card"><h2>فاحص الأدلة (Evidence Checker): ${esc(evidenceReport.overallVerdict.labelAr)}</h2><ul>""")
                evidenceReport.checks.forEach { chk ->
                    appendLine("""<li><strong>${esc(chk.titleAr)}</strong> [${esc(chk.verdict.labelAr)}]: ${esc(chk.detailAr)}</li>""")
                }
                appendLine("""</ul></div>""")
            }

            if (releaseVerification != null) {
                appendLine("""<div class="card"><h2>التحقق من حزمة التصدير النهائية (ZIP)</h2>""")
                appendLine("""<p>${esc(releaseVerification.summaryAr)}</p></div>""")
            }

            if (comprehensive.engineStats.isNotEmpty()) {
                appendLine("""<div class="card"><h2>تقرير محركات الترجمة</h2><table><tr><th>المحرك</th><th>ناجحة</th><th>فاشلة</th><th>فوز بالمقارنة</th><th>نسبة النجاح</th></tr>""")
                comprehensive.engineStats.forEach { st ->
                    appendLine("""<tr><td>${esc(st.engineLabelAr)}</td><td>${st.successCount}</td><td>${st.failureCount}</td><td>${st.wonComparisonCount}</td><td>${st.successRatePercent}%</td></tr>""")
                }
                appendLine("""</table></div>""")
            }

            appendLine("""<div class="card"><h2>الملفات المعدّلة والمفحوصة (${modifiedFiles.size})</h2><table><tr><th>المسار</th><th>النوع</th><th>نصوص مستخرجة</th></tr>""")
            modifiedFiles.take(150).forEach { f ->
                appendLine("""<tr><td>${esc(f.relativePath)}</td><td>${esc(f.kind)}</td><td>${f.extractedCount}</td></tr>""")
            }
            appendLine("""</table></div></body></html>""")
        }
    }

    fun buildExtendedJsonReport(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        comprehensive: ComprehensiveProjectReport,
        evidenceReport: TranslationEvidenceReport?,
        releaseVerification: ReleasePackageVerificationReport?,
        integrityReport: IntegrityGuardReport?
    ): String {
        val metrics = TranslationProgressCalculator.calculate(project, files, entries, null)
        val root = JSONObject(comprehensive.toJsonString())
        root.put("gameType", project.gameType)
        root.put("modDisplayName", project.modDisplayName)
        root.put("modVersion", project.modVersion)
        root.put("filesDiscovered", files.size)
        root.put("filesAnalyzed", metrics.analyzedFilesCount)
        root.put("translatableStrings", metrics.totalStrings)
        root.put("translatedStrings", metrics.translatedSuccessCount)
        root.put("untranslatedStrings", metrics.untranslatedCount)
        root.put("reviewStrings", metrics.needsReviewCount)
        root.put("failedStrings", metrics.failedCount)
        root.put("realCompletionPercent", metrics.completionPercent)
        root.put("successRatePercent", metrics.successRatePercent)
        if (evidenceReport != null) {
            root.put("evidenceVerdict", evidenceReport.overallVerdict.name)
            root.put("evidenceSummary", evidenceReport.summaryAr)
        }
        if (integrityReport != null) {
            root.put("integritySummary", integrityReport.summaryAr)
        }
        if (releaseVerification != null) {
            root.put("releaseZipVerified", releaseVerification.verified)
            root.put("releaseZipEntryCount", releaseVerification.entryCount)
            root.put("releaseZipCrcVerifiedCount", releaseVerification.crcVerifiedCount)
            root.put("releaseZipSummary", releaseVerification.summaryAr)
        }
        val modifiedArr = JSONArray()
        files.filter { f -> entries.any { it.filePath == f.relativePath && it.translatedText.isNotBlank() } }
            .forEach { modifiedArr.put(it.relativePath) }
        root.put("modifiedFiles", modifiedArr)
        return root.toString(2)
    }

    fun buildPdfBytes(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        comprehensive: ComprehensiveProjectReport,
        evidenceReport: TranslationEvidenceReport?,
        releaseVerification: ReleasePackageVerificationReport?
    ): ByteArray {
        val metrics = TranslationProgressCalculator.calculate(project, files, entries, null)
        val lines = buildList {
            add("AI Project Developer - Localization Report")
            add("Mod: ${project.modDisplayName.ifBlank { project.archiveName }} (v${project.modVersion.ifBlank { "1.0" }})")
            add("Game: ${project.gameType}")
            add("--------------------------------------------------")
            add("Files: total=${files.size}, supported=${project.supportedFiles}, analyzed=${metrics.analyzedFilesCount}")
            add("Strings: total=${metrics.totalStrings}, translated=${metrics.translatedSuccessCount}, untranslated=${metrics.untranslatedCount}")
            add("Waiting/Review=${metrics.needsReviewCount}, failed=${metrics.failedCount}")
            add("Completion: ${"%.1f".format(Locale.US, metrics.completionPercent)}% | Success Rate: ${"%.1f".format(Locale.US, metrics.successRatePercent)}%")
            if (comprehensive.bestEngineLabelAr.isNotBlank()) {
                add("Best Engine: ${comprehensive.bestEngineLabelAr}")
            }
            if (evidenceReport != null) {
                add("Evidence Verdict: ${evidenceReport.overallVerdict.name} (pass=${evidenceReport.passedCount}, review=${evidenceReport.reviewCount}, fail=${evidenceReport.failedCount})")
                evidenceReport.checks.forEach { chk ->
                    add("  - [${chk.verdict.name}] ${chk.titleAr}: ${chk.detailAr}")
                }
            }
            if (releaseVerification != null) {
                add("Release ZIP Check: verified=${releaseVerification.verified}, files=${releaseVerification.entryCount}, crcOk=${releaseVerification.crcVerifiedCount}")
            }
            add("--------------------------------------------------")
            add("Modified Files:")
            files.filter { f -> entries.any { it.filePath == f.relativePath && it.translatedText.isNotBlank() } }
                .take(40)
                .forEach { add("  * ${it.relativePath} (${it.extractedCount} strings)") }
        }

        val nativePdf = runCatching {
            val doc = PdfDocument()
            try {
                val pageW = 595
                val pageH = 842
                val titlePaint = Paint().apply {
                    color = Color.BLACK
                    textSize = 15f
                    isFakeBoldText = true
                    isAntiAlias = true
                }
                val bodyPaint = Paint().apply {
                    color = Color.DKGRAY
                    textSize = 10.5f
                    isAntiAlias = true
                }

                var pageNum = 1
                var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                var canvas: Canvas = page.canvas
                var y = 44f
                canvas.drawText(lines.first(), 36f, y, titlePaint)
                y += 24f

                for (ln in lines.drop(1)) {
                    if (y > pageH - 42f) {
                        doc.finishPage(page)
                        pageNum++
                        page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                        canvas = page.canvas
                        y = 44f
                    }
                    canvas.drawText(ln.take(92), 36f, y, bodyPaint)
                    y += 16f
                }
                doc.finishPage(page)

                val baos = ByteArrayOutputStream()
                doc.writeTo(baos)
                baos.toByteArray()
            } finally {
                runCatching { doc.close() }
            }
        }.getOrNull()

        if (nativePdf != null && nativePdf.size > 100) {
            return nativePdf
        }
        return buildFallbackPdf14Bytes(lines)
    }

    private fun buildFallbackPdf14Bytes(lines: List<String>): ByteArray {
        val streamContent = buildString {
            append("BT\n/F1 11 Tf\n40 790 Td\n15 TL\n")
            lines.take(45).forEachIndexed { idx, raw ->
                val ascii = raw.map { ch ->
                    when {
                        ch in ' '..'~' -> ch
                        ch == '\t' -> ' '
                        else -> '?'
                    }
                }.joinToString("").take(90)
                    .replace("\\", "\\\\")
                    .replace("(", "\\(")
                    .replace(")", "\\)")
                if (idx == 0) {
                    append("($ascii) Tj\n")
                } else {
                    append("T* ($ascii) Tj\n")
                }
            }
            append("ET\n")
        }
        val streamBytes = streamContent.toByteArray(StandardCharsets.US_ASCII)
        val baos = ByteArrayOutputStream()
        fun writeAscii(s: String) = baos.write(s.toByteArray(StandardCharsets.US_ASCII))

        writeAscii("%PDF-1.4\n")
        val offsets = mutableListOf<Int>()

        offsets.add(baos.size())
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        offsets.add(baos.size())
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")

        offsets.add(baos.size())
        writeAscii("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n")

        offsets.add(baos.size())
        writeAscii("4 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n")
        baos.write(streamBytes)
        writeAscii("\nendstream\nendobj\n")

        offsets.add(baos.size())
        writeAscii("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")

        val xrefStart = baos.size()
        writeAscii("xref\n0 ${offsets.size + 1}\n")
        writeAscii("0000000000 65535 f \n")
        offsets.forEach { off ->
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", off))
        }
        writeAscii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
        return baos.toByteArray()
    }
}
