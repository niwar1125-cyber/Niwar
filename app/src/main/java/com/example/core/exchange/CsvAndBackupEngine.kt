package com.example.core.exchange

import com.example.core.api.TranslationEngine
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.QaSeverity
import com.example.core.qa.QualityReport
import com.example.core.qa.TranslationProgressCalculator
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CsvRow(
    val key: String,
    val path: String,
    val kind: String,
    val source: String,
    val translation: String
)

data class CsvImportSummary(
    val appliedUpdates: List<Pair<Long, String>>,
    val conflicts: Int,
    val missing: Int,
    val identityMismatches: Int
)

data class MemoryImportSummary(
    val appliedUpdates: List<Pair<Long, String>>,
    val ignoredConflicts: Int,
    val totalInFile: Int
)

data class SessionRestoreSummary(
    val appliedUpdates: List<Pair<Long, String>>,
    val invalidRows: Int,
    val archiveName: String
)

enum class FileReportOutcome(val labelAr: String, val shortHintAr: String) {
    TRANSLATED_SUCCESS(
        labelAr = "تمت ترجمتها بنجاح",
        shortHintAr = "اكتملت ترجمة جميع نصوص الملف بلا أخطاء"
    ),
    FAILED(
        labelAr = "فشلت ترجمتها",
        shortHintAr = "فشل محرك الترجمة في واحد أو أكثر من نصوص الملف"
    ),
    UNABLE_OR_INCOMPLETE(
        labelAr = "لم تستطع الترجمة",
        shortHintAr = "ملفات تحتوي نصوصاً لم تترجم أو غير مكتملة"
    ),
    SKIPPED_NO_TEXT(
        labelAr = "تم تجاوزها (بلا نصوص)",
        shortHintAr = "ملفات ثنائية أو لا تحتوي نصوصاً قابلة للترجمة"
    ),
    HAS_ERRORS(
        labelAr = "أخطاء تحتاج إصلاح",
        shortHintAr = "أخطاء برمجية/جودة أو مفاتيح مكررة أو ترميز يحتاج إصلاحاً"
    )
}

data class EnginePerformanceSummary(
    val engineName: String,
    val engineLabelAr: String,
    val successCount: Int,
    val failureCount: Int,
    val acceptedCount: Int,
    val wonComparisonCount: Int,
    val avgLatencyMs: Long,
    val successRatePercent: Int,
    val lastError: String? = null
)

data class FileStatusSummary(
    val path: String,
    val outcome: FileReportOutcome,
    val extractedCount: Int,
    val translatedCount: Int,
    val failedCount: Int,
    val errorOrReviewCount: Int,
    val detailAr: String,
    val primaryEngine: String = "",
    val engineBreakdown: Map<String, Int> = emptyMap()
)

data class ComprehensiveProjectReport(
    val modName: String,
    val fingerprint: String,
    val analyzedAtFormatted: String,
    val totalFiles: Int,
    val supportedFiles: Int,
    val ignoredFiles: Int,
    val extractedStringsCount: Int,
    val translatedCount: Int,
    val needsReviewCount: Int,
    val failedCount: Int,
    val newArabicKeysCount: Int,
    val existingArabicKeysCount: Int,
    val conflictsCount: Int,
    val modifiedFilesCount: Int,
    val preservedFilesCount: Int,
    val qualitySummary: String,
    val zipVerificationSummary: String,
    val errorsAndWarnings: List<String>,
    val fileStatuses: List<FileStatusSummary> = emptyList(),
    val languageProfileSummary: String = "",
    val diffAuditSummary: String = "",
    val completionPercent: Double = 0.0,
    val totalSuccessfulTranslations: Int = 0,
    val totalFailedTranslations: Int = 0,
    val bestEngineName: String = "",
    val bestEngineLabelAr: String = "",
    val bestEngineReasonAr: String = "",
    val engineStats: List<EnginePerformanceSummary> = emptyList()
) {
    fun toJsonString(): String {
        val root = JSONObject()
        root.put("modName", modName)
        root.put("fingerprint", fingerprint)
        root.put("analyzedAt", analyzedAtFormatted)
        root.put("totalFiles", totalFiles)
        root.put("supportedFiles", supportedFiles)
        root.put("ignoredFiles", ignoredFiles)
        root.put("extractedStringsCount", extractedStringsCount)
        root.put("translatedCount", translatedCount)
        root.put("needsReviewCount", needsReviewCount)
        root.put("failedCount", failedCount)
        root.put("completionPercent", completionPercent)
        root.put("totalSuccessfulTranslations", totalSuccessfulTranslations)
        root.put("totalFailedTranslations", totalFailedTranslations)
        root.put("bestEngineName", bestEngineName)
        root.put("bestEngineLabelAr", bestEngineLabelAr)
        root.put("bestEngineReasonAr", bestEngineReasonAr)
        root.put("newArabicKeysCount", newArabicKeysCount)
        root.put("existingArabicKeysCount", existingArabicKeysCount)
        root.put("conflictsCount", conflictsCount)
        root.put("modifiedFilesCount", modifiedFilesCount)
        root.put("preservedFilesCount", preservedFilesCount)
        root.put("qualitySummary", qualitySummary)
        root.put("zipVerificationSummary", zipVerificationSummary)
        root.put("languageProfileSummary", languageProfileSummary)
        root.put("diffAuditSummary", diffAuditSummary)
        root.put("errorsAndWarnings", JSONArray(errorsAndWarnings))
        val engArray = JSONArray()
        engineStats.forEach { st ->
            engArray.put(
                JSONObject().apply {
                    put("engineName", st.engineName)
                    put("engineLabelAr", st.engineLabelAr)
                    put("successCount", st.successCount)
                    put("failureCount", st.failureCount)
                    put("acceptedCount", st.acceptedCount)
                    put("wonComparisonCount", st.wonComparisonCount)
                    put("avgLatencyMs", st.avgLatencyMs)
                    put("successRatePercent", st.successRatePercent)
                    if (!st.lastError.isNullOrBlank()) put("lastError", st.lastError)
                }
            )
        }
        root.put("engineStats", engArray)
        val fsArray = JSONArray()
        fileStatuses.forEach { fs ->
            fsArray.put(
                JSONObject().apply {
                    put("path", fs.path)
                    put("outcome", fs.outcome.name)
                    put("outcomeLabelAr", fs.outcome.labelAr)
                    put("primaryEngine", fs.primaryEngine)
                    put("engineBreakdown", JSONObject(fs.engineBreakdown))
                    put("extractedCount", fs.extractedCount)
                    put("translatedCount", fs.translatedCount)
                    put("failedCount", fs.failedCount)
                    put("errorOrReviewCount", fs.errorOrReviewCount)
                    put("detailAr", fs.detailAr)
                }
            )
        }
        root.put("fileStatuses", fsArray)
        return root.toString(2)
    }

    fun toPlainText(): String = buildString {
        appendLine("==========================================")
        appendLine("تقرير التعريب الشامل — نظام المحركات المتعددة")
        appendLine("==========================================")
        appendLine("اسم المود: $modName")
        appendLine("بصمة المود (SHA-256): $fingerprint")
        appendLine("تاريخ التحليل: $analyzedAtFormatted")
        if (languageProfileSummary.isNotBlank()) {
            appendLine("نظام اللغة المعتمد: $languageProfileSummary")
        }
        appendLine("------------------------------------------")
        appendLine("نسبة الإنجاز الكلية: ${String.format(Locale.US, "%.1f", completionPercent)}%")
        appendLine("الترجمات الناجحة: $totalSuccessfulTranslations | المحاولات الفاشلة: $totalFailedTranslations")
        if (bestEngineLabelAr.isNotBlank()) {
            appendLine("أفضل محرك أداءً: $bestEngineLabelAr — $bestEngineReasonAr")
        }
        if (engineStats.isNotEmpty()) {
            appendLine("إحصائيات المحركات:")
            engineStats.forEach { st ->
                appendLine("  • ${st.engineLabelAr}: نجاح ${st.successCount} | فشل ${st.failureCount} | فوز بالمقارنة ${st.wonComparisonCount} (${st.successRatePercent}%)")
            }
        }
        appendLine("------------------------------------------")
        appendLine("إجمالي الملفات: $totalFiles")
        appendLine("الملفات المدعومة: $supportedFiles")
        appendLine("الملفات المتجاهلة / المحفوظة كما هي: $ignoredFiles")
        if (fileStatuses.isNotEmpty()) {
            appendLine("تصنيف حالة الملفات:")
            FileReportOutcome.entries.forEach { outcome ->
                val count = fileStatuses.count { it.outcome == outcome }
                appendLine("  • ${outcome.labelAr}: $count")
            }
            appendLine("المحرك المعتمد لكل ملف:")
            fileStatuses.filter { it.primaryEngine.isNotBlank() }.forEach { fs ->
                appendLine("  • ${fs.path} -> ${fs.primaryEngine}")
            }
        }
        appendLine("النصوص المستخرجة: $extractedStringsCount")
        appendLine("النصوص المترجمة: $translatedCount")
        appendLine("تحتاج مراجعة: $needsReviewCount")
        appendLine("النصوص الفاشلة: $failedCount")
        appendLine("------------------------------------------")
        appendLine("المفاتيح العربية الجديدة: $newArabicKeysCount")
        appendLine("المفاتيح العربية الموجودة مسبقاً: $existingArabicKeysCount")
        appendLine("التعارضات: $conflictsCount")
        appendLine("الملفات المعدلة / المضافة: $modifiedFilesCount")
        appendLine("الملفات التي تم الحفاظ عليها: $preservedFilesCount")
        appendLine("------------------------------------------")
        appendLine("نتيجة فحص الجودة: $qualitySummary")
        appendLine("نتيجة فحص ZIP: $zipVerificationSummary")
        if (diffAuditSummary.isNotBlank()) {
            appendLine("فحص مطابقة الأصل: $diffAuditSummary")
        }
        appendLine("------------------------------------------")
        if (errorsAndWarnings.isEmpty()) {
            appendLine("الأخطاء والتحذيرات: لا توجد.")
        } else {
            appendLine("الأخطاء والتحذيرات:")
            errorsAndWarnings.forEach { appendLine("- $it") }
        }
    }
}

object CsvAndBackupEngine {

    private val CSV_HEADERS = listOf("key", "path", "kind", "source", "translation")

    fun exportCsv(entries: List<TranslationEntryEntity>): String {
        val sb = StringBuilder("\uFEFF")
        sb.append(CSV_HEADERS.joinToString(",")).append("\r\n")
        for (e in entries) {
            val cells = listOf(e.memoryKey, e.filePath, e.kind, e.sourceText, e.translatedText)
            sb.append(cells.joinToString(",") { escapeCsvCell(it) }).append("\r\n")
        }
        return sb.toString()
    }

    private fun escapeCsvCell(value: String): String =
        if (value.any { it == '"' || it == ',' || it == '\r' || it == '\n' }) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }

    fun parseCsv(text: String): List<CsvRow> {
        val clean = text.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < clean.length) {
            val c = clean[i]
            if (quoted) {
                if (c == '"' && i + 1 < clean.length && clean[i + 1] == '"') {
                    field.append('"')
                    i += 2
                    continue
                } else if (c == '"') {
                    quoted = false
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> {
                        require(field.isEmpty()) { "علامة اقتباس غير متوقعة داخل حقل CSV" }
                        quoted = true
                    }
                    ',' -> {
                        currentRow.add(field.toString())
                        field.clear()
                    }
                    '\n', '\r' -> {
                        if (c == '\r' && i + 1 < clean.length && clean[i + 1] == '\n') i++
                        currentRow.add(field.toString())
                        field.clear()
                        if (currentRow.any { it.isNotEmpty() }) {
                            rows.add(currentRow.toList())
                        }
                        currentRow.clear()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        require(!quoted) { "حقل CSV يحتوي علامة اقتباس غير مغلقة" }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
        }
        require(rows.isNotEmpty() && rows[0] == CSV_HEADERS) {
            "عناوين CSV غير صحيحة؛ يجب أن تكون: key,path,kind,source,translation"
        }
        return rows.drop(1).map { r ->
            CsvRow(
                key = r.getOrElse(0) { "" },
                path = r.getOrElse(1) { "" },
                kind = r.getOrElse(2) { "" },
                source = r.getOrElse(3) { "" },
                translation = r.getOrElse(4) { "" }
            )
        }
    }

    fun applyCsv(
        csvRows: List<CsvRow>,
        currentEntries: List<TranslationEntryEntity>,
        overwriteConflicts: Boolean = false
    ): CsvImportSummary {
        val byKey = LinkedHashMap<String, CsvRow>()
        for (row in csvRows) {
            if (row.key.isBlank()) continue
            require(!byKey.containsKey(row.key)) { "مفتاح مكرر في ملف CSV: ${row.key}" }
            byKey[row.key] = row
        }

        val updates = mutableListOf<Pair<Long, String>>()
        var conflicts = 0
        var missing = 0
        var mismatches = 0

        for (entry in currentEntries) {
            val row = byKey[entry.memoryKey]
            if (row == null) {
                missing++
                continue
            }
            if (row.path != entry.filePath || row.kind != entry.kind || row.source != entry.sourceText) {
                mismatches++
                continue
            }
            if (row.translation.isBlank()) continue
            if (entry.translatedText.isNotBlank() && entry.translatedText != row.translation && !overwriteConflicts) {
                conflicts++
                continue
            }
            updates.add(entry.id to row.translation)
        }
        return CsvImportSummary(updates, conflicts, missing, mismatches)
    }

    fun exportTranslationMemoryJson(
        archiveName: String,
        entries: List<TranslationEntryEntity>
    ): String {
        val root = JSONObject()
        root.put("format", "PZ-TRANSLATION-MEMORY")
        root.put("version", 1)
        root.put("createdAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
        root.put("archive", archiveName)
        val arr = JSONArray()
        for (e in entries.filter { it.translatedText.isNotBlank() }) {
            arr.put(
                JSONObject().apply {
                    put("key", e.memoryKey)
                    put("path", e.filePath)
                    put("kind", e.kind)
                    put("source", e.sourceText)
                    put("translation", e.translatedText)
                }
            )
        }
        root.put("entries", arr)
        return root.toString(2)
    }

    fun parseAndMatchMemoryJson(
        jsonText: String,
        currentEntries: List<TranslationEntryEntity>
    ): MemoryImportSummary {
        val root = JSONTokener(jsonText.trim()).nextValue() as? JSONObject
            ?: throw IllegalArgumentException("ملف ذاكرة الترجمات غير صالح.")
        require(root.optString("format") == "PZ-TRANSLATION-MEMORY") {
            "صيغة ذاكرة الترجمات غير معروفة."
        }
        val arr = root.optJSONArray("entries")
            ?: throw IllegalArgumentException("ملف ذاكرة الترجمات لا يحتوي entries.")

        val byKey = HashMap<String, String>()
        val bySource = HashMap<String, String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val k = obj.optString("key")
            val s = obj.optString("source")
            val t = obj.optString("translation")
            if (t.isNotBlank()) {
                if (k.isNotBlank()) byKey[k] = t
                if (s.isNotBlank() && !bySource.containsKey(s)) bySource[s] = t
            }
        }

        val updates = mutableListOf<Pair<Long, String>>()
        var ignored = 0
        for (entry in currentEntries) {
            val found = byKey[entry.memoryKey] ?: bySource[entry.sourceText] ?: continue
            if (entry.translatedText.isBlank() || entry.translatedText == found) {
                updates.add(entry.id to found)
            } else {
                ignored++
            }
        }
        return MemoryImportSummary(updates, ignored, arr.length())
    }

    fun exportSessionBackupJson(
        project: ModProjectEntity,
        entries: List<TranslationEntryEntity>
    ): String {
        val root = JSONObject()
        root.put("format", "PZ-MOD-TRANSLATOR-SESSION")
        root.put("version", 1)
        root.put("createdAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
        root.put("projectId", project.id)
        root.put("archiveFingerprint", project.fingerprint)
        root.put("archiveName", project.archiveName)
        root.put("archiveFiles", project.totalFiles)
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject().apply {
                    put("key", e.memoryKey)
                    put("path", e.filePath)
                    put("kind", e.kind)
                    put("source", e.sourceText)
                    put("translation", e.translatedText)
                    put("status", e.status)
                }
            )
        }
        root.put("entries", arr)
        return root.toString(2)
    }

    fun parseAndValidateSessionBackup(
        jsonText: String,
        currentProject: ModProjectEntity,
        currentEntries: List<TranslationEntryEntity>
    ): SessionRestoreSummary {
        val root = JSONTokener(jsonText.trim()).nextValue() as? JSONObject
            ?: throw IllegalArgumentException("ملف النسخة الاحتياطية غير صالح.")
        require(root.optString("format") == "PZ-MOD-TRANSLATOR-SESSION" && root.optInt("version") == 1) {
            "ملف النسخة الاحتياطية غير معروف أو إصداره غير مدعوم."
        }
        val fp = root.optString("archiveFingerprint")
        require(fp == currentProject.fingerprint) {
            "هذه النسخة الاحتياطية تخص أرشيفاً مختلفاً (البصمة $fp مقابل ${currentProject.fingerprint})؛ لم تُطبّق أي تغييرات لحماية المشروع."
        }
        val arr = root.optJSONArray("entries")
            ?: throw IllegalArgumentException("النسخة الاحتياطية لا تحتوي مصفوفة entries.")

        val byKey = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val k = obj.optString("key")
            require(k.isNotBlank() && !byKey.containsKey(k)) {
                "النسخة الاحتياطية تحتوي مفاتيح فارغة أو مكررة."
            }
            byKey[k] = obj
        }

        val updates = mutableListOf<Pair<Long, String>>()
        var invalid = 0
        for (entry in currentEntries) {
            val row = byKey[entry.memoryKey] ?: continue
            val path = row.optString("path")
            val kind = row.optString("kind")
            val source = row.optString("source")
            if (path != entry.filePath || kind != entry.kind || source != entry.sourceText) {
                invalid++
                continue
            }
            updates.add(entry.id to row.optString("translation", ""))
        }

        return SessionRestoreSummary(
            appliedUpdates = updates,
            invalidRows = invalid,
            archiveName = root.optString("archiveName", currentProject.archiveName)
        )
    }

    private fun resolveEngineLabelAr(code: String): String {
        val clean = code.trim()
        if (clean.isEmpty()) return ""
        val parsed = runCatching { TranslationEngine.valueOf(clean) }.getOrNull()
        if (parsed != null) return parsed.labelAr
        return when (clean.uppercase(Locale.ROOT)) {
            "MEMORY" -> "ذاكرة الترجمات"
            "MANUAL" -> "تحرير يدوي"
            "CSV_IMPORT" -> "استيراد CSV"
            "SESSION_RESTORE" -> "استعادة جلسة"
            else -> clean
        }
    }

    fun buildComprehensiveReport(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        qaReport: QualityReport,
        lastExportSummary: String?,
        newArKeys: Int,
        existingArKeys: Int,
        conflictsCount: Int,
        languageProfileSummary: String = "",
        diffAuditSummary: String = "",
        engineUsageStats: List<EngineUsageStatEntity> = emptyList()
    ): ComprehensiveProjectReport {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val analyzedAt = fmt.format(Date(project.updatedAtMillis))
        val modifiedFiles = entries
            .filter { it.translatedText.isNotBlank() }
            .map { it.filePath }
            .distinct()
            .size
        val preserved = maxOf(0, project.totalFiles - modifiedFiles)
        val warnings = mutableListOf<String>()
        files.filter { !it.skipOrErrorReason.isNullOrBlank() && it.statusLabel.contains("خطأ") }
            .forEach { warnings.add("خطأ ملف ${it.relativePath}: ${it.skipOrErrorReason}") }
        files.filter { it.duplicateKeysCsv.isNotBlank() }
            .forEach { warnings.add("مفاتيح مكررة في ${it.relativePath}: ${it.duplicateKeysCsv}") }
        qaReport.issues.take(30).forEach {
            warnings.add("[${it.severity.labelAr}] ${it.filePath}: ${it.message}")
        }

        val entriesByFile = entries.groupBy { it.filePath }
        val entryById = entries.associateBy { it.id }
        val qaByFile = qaReport.issues.groupBy { it.filePath }

        val fileStatuses = files.map { f ->
            val fEntries = entriesByFile[f.relativePath].orEmpty()
            val fQaSerious = qaByFile[f.relativePath].orEmpty().filter { issue ->
                if (issue.code == com.example.core.qa.QaIssueCode.EMPTY) {
                    val st = entryById[issue.entryId]?.status
                    st != TranslationStatus.PENDING.name &&
                        st != TranslationStatus.FAILED.name &&
                        st != TranslationStatus.SKIPPED.name &&
                        st != TranslationStatus.REJECTED.name
                } else {
                    issue.severity == QaSeverity.ERROR || issue.severity == QaSeverity.WARNING
                }
            }

            val extracted = if (fEntries.isNotEmpty()) fEntries.size else f.extractedCount
            val failedCount = fEntries.count { it.status == TranslationStatus.FAILED.name }
            val reviewCount = fEntries.count { it.status == TranslationStatus.NEEDS_REVIEW.name }
            val errorOrReview = maxOf(reviewCount, fQaSerious.count { it.severity == QaSeverity.ERROR || it.severity == QaSeverity.WARNING }) +
                if (f.duplicateKeysCsv.isNotBlank()) 1 else 0
            val translatedOkCount = fEntries.count {
                it.translatedText.isNotBlank() &&
                    it.status != TranslationStatus.FAILED.name &&
                    it.status != TranslationStatus.NEEDS_REVIEW.name &&
                    it.status != TranslationStatus.REJECTED.name &&
                    it.status != TranslationStatus.SKIPPED.name
            }
            val untranslatedCount = fEntries.count {
                it.status == TranslationStatus.PENDING.name ||
                    it.status == TranslationStatus.SKIPPED.name ||
                    it.status == TranslationStatus.REJECTED.name ||
                    (it.translatedText.isBlank() && it.status != TranslationStatus.FAILED.name)
            }

            val engineCounts = fEntries
                .mapNotNull { it.translatedByEngine.trim().takeIf(String::isNotBlank) }
                .groupingBy { resolveEngineLabelAr(it) }
                .eachCount()
            val primaryEngineLabel = engineCounts.maxByOrNull { it.value }?.key.orEmpty()

            val hasFileParseError = f.statusLabel.contains("خطأ") ||
                (f.statusLabel == "متجاهل" && f.skipOrErrorReason?.contains("تعذر") == true)

            val (outcome, detail) = when {
                hasFileParseError || errorOrReview > 0 || fQaSerious.isNotEmpty() -> {
                    val reason = when {
                        hasFileParseError -> f.skipOrErrorReason ?: "خطأ في قراءة أو تحليل الملف"
                        f.duplicateKeysCsv.isNotBlank() -> "مفاتيح مكررة (${f.duplicateKeysCsv}) و/أو أخطاء جودة: $errorOrReview"
                        else -> fQaSerious.firstOrNull()?.message ?: "توجد $errorOrReview ملاحظات/أخطاء جودة تحتاج مراجعة"
                    }
                    FileReportOutcome.HAS_ERRORS to reason
                }
                extracted == 0 -> {
                    FileReportOutcome.SKIPPED_NO_TEXT to (f.skipOrErrorReason?.ifBlank { null } ?: "ملف بدون نصوص قابلة للترجمة (${f.statusLabel})")
                }
                failedCount > 0 -> {
                    val sampleErr = fEntries.firstOrNull { it.status == TranslationStatus.FAILED.name }?.lastError
                    val msg = if (!sampleErr.isNullOrBlank()) {
                        "فشلت ترجمة $failedCount من أصل $extracted نصاً ($sampleErr)"
                    } else {
                        "فشلت ترجمة $failedCount من أصل $extracted نصاً"
                    }
                    FileReportOutcome.FAILED to msg
                }
                untranslatedCount > 0 -> {
                    FileReportOutcome.UNABLE_OR_INCOMPLETE to "مترجم $translatedOkCount/$extracted · يتبقى $untranslatedCount نصاً لم يترجم بعد"
                }
                else -> {
                    FileReportOutcome.TRANSLATED_SUCCESS to "تمت ترجمة جميع النصوص ($translatedOkCount/$extracted) بنجاح"
                }
            }

            FileStatusSummary(
                path = f.relativePath,
                outcome = outcome,
                extractedCount = extracted,
                translatedCount = translatedOkCount,
                failedCount = failedCount,
                errorOrReviewCount = errorOrReview,
                detailAr = detail,
                primaryEngine = primaryEngineLabel,
                engineBreakdown = engineCounts
            )
        }

        // Compute engine telemetry summary (using DB stats or deriving from entries if DB stats are empty)
        val engineSummaries: List<EnginePerformanceSummary> = if (engineUsageStats.isNotEmpty()) {
            engineUsageStats.map { st ->
                val attempts = maxOf(1, st.successCount + st.failureCount)
                val avgLat = st.totalLatencyMs / attempts
                val rate = ((st.successCount * 100.0) / attempts).toInt().coerceIn(0, 100)
                EnginePerformanceSummary(
                    engineName = st.engineName,
                    engineLabelAr = resolveEngineLabelAr(st.engineName),
                    successCount = st.successCount,
                    failureCount = st.failureCount,
                    acceptedCount = st.acceptedCount,
                    wonComparisonCount = st.wonComparisonCount,
                    avgLatencyMs = avgLat,
                    successRatePercent = rate,
                    lastError = st.lastError
                )
            }
        } else {
            entries
                .mapNotNull { e ->
                    val name = e.translatedByEngine.trim()
                    if (name.isBlank()) null else e
                }
                .groupBy { it.translatedByEngine.trim() }
                .map { (name, list) ->
                    val ok = list.count { it.status != TranslationStatus.FAILED.name && it.translatedText.isNotBlank() }
                    val fail = list.count { it.status == TranslationStatus.FAILED.name }
                    val acc = list.count { it.status == TranslationStatus.AUTO_TRANSLATED.name || it.status == TranslationStatus.APPROVED.name }
                    val total = maxOf(1, ok + fail)
                    EnginePerformanceSummary(
                        engineName = name,
                        engineLabelAr = resolveEngineLabelAr(name),
                        successCount = ok,
                        failureCount = fail,
                        acceptedCount = acc,
                        wonComparisonCount = acc,
                        avgLatencyMs = 0L,
                        successRatePercent = ((ok * 100.0) / total).toInt().coerceIn(0, 100)
                    )
                }
        }.sortedByDescending { it.wonComparisonCount * 3 + it.acceptedCount * 2 + it.successRatePercent }

        val bestEngine = engineSummaries.firstOrNull { it.successCount > 0 || it.wonComparisonCount > 0 }
        val bestReason = if (bestEngine != null) {
            "نسبة نجاح ${bestEngine.successRatePercent}% · فوز بالمقارنة: ${bestEngine.wonComparisonCount} · مقبول جودة: ${bestEngine.acceptedCount}"
        } else {
            ""
        }

        val translatableEntries = entries.count { it.status != TranslationStatus.SKIPPED.name }
        val succeededEntries = entries.count {
            it.translatedText.isNotBlank() &&
                (it.status == TranslationStatus.AUTO_TRANSLATED.name || it.status == TranslationStatus.APPROVED.name)
        }
        val completionPct = if (translatableEntries <= 0) 0.0 else {
            ((succeededEntries.toDouble() / translatableEntries.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        }
        return ComprehensiveProjectReport(
            modName = project.archiveName,
            fingerprint = project.fingerprint,
            analyzedAtFormatted = analyzedAt,
            totalFiles = project.totalFiles,
            supportedFiles = project.supportedFiles,
            ignoredFiles = project.ignoredFiles,
            extractedStringsCount = entries.size,
            translatedCount = qaReport.translatedCount,
            needsReviewCount = qaReport.needsReviewCount,
            failedCount = qaReport.failedCount,
            newArabicKeysCount = newArKeys,
            existingArabicKeysCount = existingArKeys,
            conflictsCount = conflictsCount,
            modifiedFilesCount = modifiedFiles,
            preservedFilesCount = preserved,
            qualitySummary = "أخطاء: ${qaReport.errorCount} | تحذيرات: ${qaReport.warningCount} | ملاحظات: ${qaReport.infoCount}",
            zipVerificationSummary = lastExportSummary ?: "لم يتم التصدير بعد",
            errorsAndWarnings = warnings,
            fileStatuses = fileStatuses,
            languageProfileSummary = languageProfileSummary,
            diffAuditSummary = diffAuditSummary,
            completionPercent = completionPct,
            totalSuccessfulTranslations = succeededEntries,
            totalFailedTranslations = qaReport.failedCount,
            bestEngineName = bestEngine?.engineName.orEmpty(),
            bestEngineLabelAr = bestEngine?.engineLabelAr.orEmpty(),
            bestEngineReasonAr = bestReason,
            engineStats = engineSummaries
        )
    }
}
