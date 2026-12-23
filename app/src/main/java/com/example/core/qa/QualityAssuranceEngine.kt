package com.example.core.qa

import com.example.core.parsers.TranslationStatus
import org.json.JSONArray
import org.json.JSONObject

data class PlaceholderCheckResult(
    val isValid: Boolean,
    val missingTokens: List<String>,
    val extraTokens: List<String>,
    val orderMismatch: Boolean,
    val message: String?
)

object PlaceholderProtector {

    // Protects printf tokens (%s, %1$s), curly tokens ({0}, {name}), PZ tags (<color=red>, </color>, <RGB:...>), and escapes (\n, \t)
    private val TOKEN_REGEX = Regex(
        """%(?:\d+\$)?[+#0\- ]*(?:\d+|\*)?(?:\.(?:\d+|\*))?[sdifouxXcFeEgGaA]|\\[nrt]|\\u[0-9a-fA-F]{4}|\\x[0-9a-fA-F]{2}|\{\d+\}|\{[A-Za-z_][\w.\-]*\}|</?[A-Za-z_][A-Za-z0-9_=:.,#\-]*>"""
    )

    private val ORDERED_PRINTF_REGEX = Regex(
        """%(?:\d+\$)?[+#0\- ]*(?:\d+|\*)?(?:\.(?:\d+|\*))?[sdifouxXcFeEgGaA]|\{\d+\}"""
    )

    fun extractTokens(text: String): List<String> =
        TOKEN_REGEX.findAll(text).map { it.value }.toList()

    fun protectWithMarkers(
        text: String,
        protectedTerms: List<String> = emptyList()
    ): Pair<String, List<String>> {
        val matches = mutableListOf<Pair<IntRange, String>>()

        // 1. Collect all formatting/tag/escape placeholders
        for (m in TOKEN_REGEX.findAll(text)) {
            matches.add(m.range to m.value)
        }

        // 2. Collect keepUntranslated glossary terms that do not overlap placeholders
        if (protectedTerms.isNotEmpty()) {
            val sortedTerms = protectedTerms
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }
                .sortedByDescending { it.length }

            for (term in sortedTerms) {
                val termRegex = Regex("""(?<![A-Za-z0-9_])${Regex.escape(term)}(?![A-Za-z0-9_])""", RegexOption.IGNORE_CASE)
                for (m in termRegex.findAll(text)) {
                    val overlaps = matches.any { (existingRange, _) ->
                        m.range.first <= existingRange.last && m.range.last >= existingRange.first
                    }
                    if (!overlaps) {
                        matches.add(m.range to m.value)
                    }
                }
            }
        }

        if (matches.isEmpty()) return text to emptyList()

        matches.sortBy { it.first.first }
        val tokens = mutableListOf<String>()
        val sb = StringBuilder(text.length + 16)
        var cursor = 0
        for ((range, value) in matches) {
            if (range.first < cursor) continue
            sb.append(text, cursor, range.first)
            val idx = tokens.size
            tokens.add(value)
            sb.append("[PH_").append(idx).append(']')
            cursor = range.last + 1
        }
        if (cursor < text.length) {
            sb.append(text, cursor, text.length)
        }
        return sb.toString() to tokens
    }

    private fun digitVariantsPattern(idx: Int): String = idx.toString().map { ch ->
        val d = ch - '0'
        val ar = '\u0660' + d
        val fa = '\u06F0' + d
        "[$ch$ar$fa]"
    }.joinToString("""\s*""")

    fun restoreMarkers(text: String, tokens: List<String>): String {
        var result = text
        for (idx in tokens.indices.reversed()) {
            val original = tokens[idx]
            val numPat = digitVariantsPattern(idx)
            val pattern = Regex(
                """(?:[\[［【]{1,2}\s*P\s*H[\s_\-]*$numPat\s*[\]］】]{1,2})|(?<![A-Za-z0-9_])P\s*H[\s_\-]+$numPat(?![0-9\u0660-\u0669\u06F0-\u06F9])""",
                RegexOption.IGNORE_CASE
            )
            result = pattern.replace(result) { original }
        }
        return result
    }

    fun verify(source: String, translated: String): PlaceholderCheckResult {
        val srcTokens = extractTokens(source)
        val dstTokens = extractTokens(translated)

        val srcCounts = srcTokens.groupingBy { it }.eachCount()
        val dstCounts = dstTokens.groupingBy { it }.eachCount()

        val missing = mutableListOf<String>()
        val extra = mutableListOf<String>()

        for ((token, count) in srcCounts) {
            val diff = count - dstCounts.getOrDefault(token, 0)
            repeat(maxOf(0, diff)) { missing.add(token) }
        }
        for ((token, count) in dstCounts) {
            val diff = count - srcCounts.getOrDefault(token, 0)
            repeat(maxOf(0, diff)) { extra.add(token) }
        }

        // Check order preservation for unindexed %s/%d if there are 2+ positional tokens
        val srcUnindexed = ORDERED_PRINTF_REGEX.findAll(source)
            .map { it.value }
            .filter { it.startsWith("%") && !it.contains('$') }
            .toList()
        val dstUnindexed = ORDERED_PRINTF_REGEX.findAll(translated)
            .map { it.value }
            .filter { it.startsWith("%") && !it.contains('$') }
            .toList()
        val orderMismatch = srcUnindexed.size > 1 && srcUnindexed != dstUnindexed

        val isValid = missing.isEmpty() && extra.isEmpty() && !orderMismatch
        val msg = when {
            missing.isNotEmpty() -> "رموز مفقودة: ${missing.distinct().joinToString(" ")}"
            extra.isNotEmpty() -> "رموز مضافة غير أصلية: ${extra.distinct().joinToString(" ")}"
            orderMismatch -> "تغير ترتيب رموز التنسيق (%s/%d) غير المرقمة."
            else -> null
        }

        return PlaceholderCheckResult(
            isValid = isValid,
            missingTokens = missing,
            extraTokens = extra,
            orderMismatch = orderMismatch,
            message = msg
        )
    }

    fun hasMismatch(source: String, translated: String): Boolean =
        !verify(source, translated).isValid
}

enum class QaSeverity(val labelAr: String) {
    ERROR("خطأ"),
    WARNING("تحذير"),
    INFO("معلومة")
}

enum class QaIssueCode(val labelAr: String) {
    EMPTY("نص فارغ"),
    UNCHANGED("غير مترجم (مطابق للأصل)"),
    NO_ARABIC("لا يحتوي أحرف عربية"),
    PLACEHOLDER_MISMATCH("اختلاف الرموز المحمية"),
    PUNCTUATION_MISMATCH("اختلاف علامات الترقيم"),
    REPEATED_WORD("تكرار كلمة متتالية"),
    LITERAL_OR_BAD_ORDER("ترجمة حرفية أو خلل ترتيب الكلمات"),
    LEFTOVER_ENGLISH("كلمات إنجليزية متبقية دون ضرورة"),
    GRAMMAR_OR_SPELLING("خلل إملائي أو نحوي"),
    INCOMPREHENSIBLE_GARBLED("جملة غير مفهومة أو مشوهة"),
    TERMINOLOGY_INCONSISTENCY("عدم توحيد المصطلحات"),
    LENGTH_OUTLIER("طول مبالغ فيه"),
    DUPLICATE_TARGET("ترجمة متكررة لنصوص مختلفة")
}

data class EntryQaEvaluation(
    val passed: Boolean,
    val primaryReason: String?,
    val issues: List<QaIssue>
)

data class QaIssue(
    val entryId: Long,
    val entryUid: String,
    val filePath: String,
    val sourceText: String,
    val translatedText: String,
    val code: QaIssueCode,
    val severity: QaSeverity,
    val message: String
)

data class QualityReport(
    val totalEntries: Int,
    val translatedCount: Int,
    val pendingCount: Int,
    val approvedCount: Int,
    val needsReviewCount: Int,
    val failedCount: Int,
    val errorCount: Int,
    val warningCount: Int,
    val infoCount: Int,
    val countsByCode: Map<QaIssueCode, Int>,
    val issues: List<QaIssue>,
    val filesWithErrors: List<String>
) {
    fun toJsonString(): String {
        val root = JSONObject()
        root.put("version", "2.0")
        root.put("totalEntries", totalEntries)
        root.put("translatedCount", translatedCount)
        root.put("pendingCount", pendingCount)
        root.put("approvedCount", approvedCount)
        root.put("needsReviewCount", needsReviewCount)
        root.put("failedCount", failedCount)
        root.put("errorCount", errorCount)
        root.put("warningCount", warningCount)
        root.put("infoCount", infoCount)
        val issuesArr = JSONArray()
        for (issue in issues) {
            issuesArr.put(
                JSONObject().apply {
                    put("entryUid", issue.entryUid)
                    put("filePath", issue.filePath)
                    put("code", issue.code.name)
                    put("severity", issue.severity.name)
                    put("message", issue.message)
                    put("source", issue.sourceText)
                    put("translated", issue.translatedText)
                }
            )
        }
        root.put("issues", issuesArr)
        return root.toString(2)
    }
}

data class QaInputItem(
    val id: Long,
    val entryUid: String,
    val filePath: String,
    val sourceText: String,
    val translatedText: String,
    val status: TranslationStatus
)

object QualityAssuranceEngine {

    private val ARABIC_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\uFE70-\uFEFF]""")
    private val PURE_LATIN_WORD_REGEX = Regex("""[A-Za-z]{2,}""")
    private val REPEATED_WORD_REGEX = Regex("""(?<!\S)([\p{L}\p{M}]{2,})\s+\1(?=$|\s|[.,!?:;؟،"'()])""", RegexOption.IGNORE_CASE)
    private val LEAKED_MARKER_REGEX = Regex(
        """(?:[\[［【]{1,2}\s*P\s*H[\s_\-]*[0-9\u0660-\u0669\u06F0-\u06F9]+\s*[\]］】]{1,2}|\bP\s*H[\s_\-]+[0-9\u0660-\u0669\u06F0-\u06F9]+\b|\[\s*\[\s*[9٩]\s*[1١]\s*[8٨]\s*[2٢]\s*[0٠]\s*\]\s*\]|PZ_9182_SEP|\uFFFD)""",
        RegexOption.IGNORE_CASE
    )
    private val BROKEN_MIXED_SCRIPT_REGEX = Regex("""[\u0600-\u06FF][A-Za-z]+[\u0600-\u06FF]|[A-Za-z]+[\u0600-\u06FF]+[A-Za-z]+""")
    private val DOUBLE_PUNCT_REGEX = Regex("""[؟?!]{3,}|\.{4,}|،،+""")
    private val CORRUPT_QMARK_REGEX = Regex("""\?{2,}""")
    private val SPACED_LETTERS_REGEX = Regex("""(?:^|\s)[\u0621-\u064A](?:\s+[\u0621-\u064A]){3,}(?=$|\s|[.،!؟:])""")
    private val INVISIBLE_CHAR_REGEX = Regex("""[\u061C\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD]""")
    private val DANGLING_PREP_REGEX = Regex("""(?:^|\s)(في|من|إلى|على|عن|مع)\s*[.،!؟]\s*$""")
    private val INVERTED_DEGREE_CALQUE_REGEX = Regex("""(?:^|\s)(أنت|أنا|هو|هي|نحن|هم)\s+جداً\s+[\u0600-\u06FF]+""")
    private val INFINITIVE_CALQUE_REGEX = Regex("""(متعب|منهك|ثقيل|بطيء|جداً|لا يستطيع)\s+إلى\s+(تشغيل|ركض|فتح|أكل|شرب|حمل|قتال)""")

    private val ALLOWED_TECHNICAL_WORDS = setOf(
        "project", "zomboid", "steam", "workshop", "lua", "json", "xml", "csv", "txt", "ini",
        "fps", "gps", "usb", "hud", "npc", "rpg", "pvp", "pve", "ui", "ok", "hp", "xp",
        "mp", "sp", "km", "kg", "ml", "vs", "mod", "id", "rgb", "ak", "mp5", "ar", "en"
    )

    fun hasPunctuationIssue(source: String, translated: String): String? {
        val src = source.trim()
        val dst = translated.trim()
        if (src.isEmpty() || dst.isEmpty()) return null
        val srcOpenParen = src.count { it == '(' }
        val srcCloseParen = src.count { it == ')' }
        val dstOpenParen = dst.count { it == '(' }
        val dstCloseParen = dst.count { it == ')' }
        if (srcOpenParen == srcCloseParen && dstOpenParen != dstCloseParen) {
            return "أقواس () غير متوازنة في الترجمة."
        }
        val srcLast = src.last()
        val dstLast = dst.last()
        if ((srcLast == '?' && dstLast != '?' && dstLast != '؟') ||
            (srcLast == '!' && dstLast != '!') ||
            (srcLast == ':' && dstLast != ':')
        ) {
            return "علامة الترقيم الختامية ('$srcLast') غير مطابقة في نهاية الترجمة."
        }
        return null
    }

    fun hasRepeatedConsecutiveWord(text: String): String? {
        val m = REPEATED_WORD_REGEX.find(text) ?: return null
        return m.groupValues[1]
    }

    fun detectLiteralOrOrderIssue(source: String, translated: String, filePath: String = ""): String? {
        val srcLower = source.trim().lowercase()
        val dst = translated.trim()
        if (dst.isEmpty()) return null

        if (INVERTED_DEGREE_CALQUE_REGEX.containsMatchIn(dst) ||
            Regex("""^جداً\s+[\u0600-\u06FF]+""").containsMatchIn(dst)
        ) {
            return "ترتيب كلمات غير طبيعي (تقديم «جداً» على الصفة)."
        }
        if (INFINITIVE_CALQUE_REGEX.containsMatchIn(dst)) {
            return "ترجمة حرفية لعبارة (too ... to ...) باستخدام «إلى» بدلاً من التركيب العربي الصحيح."
        }
        if ((srcLower.contains("run") && !srcLower.contains("script") && !srcLower.contains("command")) &&
            dst.contains("تشغيل")
        ) {
            return "ترجمة غير سياقية لكلمة run بـ «تشغيل» بدلاً من «الركض»."
        }
        if (srcLower.startsWith("press ") && (dst.startsWith("صحافة") || dst.contains(" الصحافة "))) {
            return "ترجمة حرفية خاطئة لكلمة Press بـ «صحافة» بدلاً من «اضغط»."
        }
        if (srcLower.contains("from the bag") && (dst.contains("خذ العناصر") || dst.contains("أخذ العناصر"))) {
            return "صياغة آلية حرفية («خذ العناصر»)؛ الأفضل في السياق «أخرج الأغراض»."
        }
        if (srcLower.contains("magazine") &&
            (filePath.contains("weapon", true) || filePath.contains("gun", true) ||
                filePath.contains("ammo", true) || srcLower.contains("ammo") || srcLower.contains("reload")) &&
            (dst.contains("مجلة") || dst.contains("المجلة"))
        ) {
            return "ترجمة غير مناسبة لسياق الأسلحة («مجلة» بدلاً من «مخزن ذخيرة»)."
        }
        if (srcLower.contains("inventory") && (dst.contains("قائمة الجرد") || dst.contains("الجرد"))) {
            return "مصطلح غير موحد: استعمل «المخزون» بدلاً من «الجرد»."
        }
        return null
    }

    fun detectLeftoverEnglish(
        source: String,
        translated: String,
        keepUntranslatedTerms: Set<String> = emptySet()
    ): List<String> {
        if (translated.isBlank()) return emptyList()
        var cleaned = translated.replace(
            Regex("""%(?:\d+\$)?[+#0\- ]*(?:\d+|\*)?(?:\.(?:\d+|\*))?[sdifouxXcFeEgGaA]|\\[nrt]|\\u[0-9a-fA-F]{4}|\\x[0-9a-fA-F]{2}|\{\d+\}|\{[A-Za-z_][\w.\-]*\}|</?[A-Za-z_][A-Za-z0-9_=:.,#\-]*>|https?://\S+"""),
            " "
        )
        for (term in keepUntranslatedTerms) {
            if (term.isNotBlank()) {
                cleaned = cleaned.replace(Regex(Regex.escape(term), RegexOption.IGNORE_CASE), " ")
            }
        }
        return PURE_LATIN_WORD_REGEX.findAll(cleaned)
            .map { it.value }
            .filter { word ->
                val low = word.lowercase()
                low !in ALLOWED_TECHNICAL_WORDS && !Regex("""^[A-Z0-9]{2,5}$""").matches(word)
            }
            .distinct()
            .toList()
    }

    fun detectGrammarOrGarbledIssue(translated: String, source: String = ""): Pair<QaIssueCode, String>? {
        val dst = translated.trim()
        if (dst.isEmpty()) return null
        if (CORRUPT_QMARK_REGEX.containsMatchIn(dst) && !CORRUPT_QMARK_REGEX.containsMatchIn(source)) {
            return QaIssueCode.INCOMPREHENSIBLE_GARBLED to "علامات استفهام متكررة (???) تدل على تلف الترميز أو فشل التحويل."
        }
        if (LEAKED_MARKER_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.INCOMPREHENSIBLE_GARBLED to "تسربت رموز محمية مكسورة داخل النص المترجم."
        }
        if (SPACED_LETTERS_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.INCOMPREHENSIBLE_GARBLED to "حروف عربية متباعدة ومفصولة بمسافات غير طبيعية."
        }
        if (INVISIBLE_CHAR_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.GRAMMAR_OR_SPELLING to "يحتوي النص محارف خفية (Zero-Width) قد تكسر العرض داخل اللعبة."
        }
        if (BROKEN_MIXED_SCRIPT_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.INCOMPREHENSIBLE_GARBLED to "تداخل حروف عربية وإنجليزية داخل الكلمة الواحدة."
        }
        if (DANGLING_PREP_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.GRAMMAR_OR_SPELLING to "تنتهي الجملة بحرف جر مقطوع قبل علامة الترقيم."
        }
        if (DOUBLE_PUNCT_REGEX.containsMatchIn(dst)) {
            return QaIssueCode.GRAMMAR_OR_SPELLING to "علامات ترقيم مكررة أو غير منسقة."
        }
        if (Regex("""[\u0629][\u0621-\u064A]""").containsMatchIn(dst)) {
            return QaIssueCode.GRAMMAR_OR_SPELLING to "خطأ إملائي: تاء مربوطة (ة) في وسط الكلمة."
        }
        return null
    }

    fun evaluateEntryQuality(
        item: QaInputItem,
        keepUntranslatedTerms: Set<String> = emptySet()
    ): EntryQaEvaluation {
        val issues = inspectSingleItem(item, keepUntranslatedTerms)
        val blocking = issues.firstOrNull {
            it.severity == QaSeverity.ERROR || it.severity == QaSeverity.WARNING
        }
        return EntryQaEvaluation(
            passed = blocking == null,
            primaryReason = blocking?.message,
            issues = issues
        )
    }

    private fun inspectSingleItem(
        item: QaInputItem,
        keepUntranslatedTerms: Set<String>
    ): List<QaIssue> {
        val list = mutableListOf<QaIssue>()
        val src = item.sourceText.trim()
        val dst = item.translatedText.trim()

        if (dst.isEmpty()) {
            if (item.status != TranslationStatus.SKIPPED) {
                list.add(
                    QaIssue(
                        entryId = item.id,
                        entryUid = item.entryUid,
                        filePath = item.filePath,
                        sourceText = item.sourceText,
                        translatedText = item.translatedText,
                        code = QaIssueCode.EMPTY,
                        severity = QaSeverity.ERROR,
                        message = "لا توجد ترجمة لهذا النص."
                    )
                )
            }
            return list
        }

        val isProtectedTerm = keepUntranslatedTerms.any { it.equals(src, ignoreCase = true) }

        if (dst == src && !isProtectedTerm) {
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.UNCHANGED,
                    severity = QaSeverity.WARNING,
                    message = "الترجمة مطابقة تماماً للنص الإنجليزي الأصلي."
                )
            )
        }

        if (!ARABIC_REGEX.containsMatchIn(dst) && !isProtectedTerm) {
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.NO_ARABIC,
                    severity = QaSeverity.WARNING,
                    message = "النص المترجم لا يحتوي على أي أحرف عربية."
                )
            )
        }

        val phCheck = PlaceholderProtector.verify(item.sourceText, item.translatedText)
        if (!phCheck.isValid) {
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.PLACEHOLDER_MISMATCH,
                    severity = QaSeverity.ERROR,
                    message = phCheck.message ?: "اختلاف في الرموز المحمية."
                )
            )
        }

        detectGrammarOrGarbledIssue(dst, src)?.let { (code, msg) ->
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = code,
                    severity = QaSeverity.WARNING,
                    message = msg
                )
            )
        }

        detectLiteralOrOrderIssue(src, dst, item.filePath)?.let { msg ->
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.LITERAL_OR_BAD_ORDER,
                    severity = QaSeverity.WARNING,
                    message = msg
                )
            )
        }

        val leftoverEn = if (!isProtectedTerm && ARABIC_REGEX.containsMatchIn(dst)) {
            detectLeftoverEnglish(src, dst, keepUntranslatedTerms)
        } else emptyList()
        if (leftoverEn.isNotEmpty()) {
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.LEFTOVER_ENGLISH,
                    severity = QaSeverity.WARNING,
                    message = "توجد كلمات إنجليزية غير مترجمة: ${leftoverEn.take(3).joinToString(", ")}"
                )
            )
        }

        hasPunctuationIssue(src, dst)?.let { punctErr ->
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.PUNCTUATION_MISMATCH,
                    severity = QaSeverity.WARNING,
                    message = punctErr
                )
            )
        }

        hasRepeatedConsecutiveWord(dst)?.let { dupWord ->
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.REPEATED_WORD,
                    severity = QaSeverity.WARNING,
                    message = "الكلمة '$dupWord' مكررة بشكل متتالٍ في الترجمة."
                )
            )
        }

        if (src.length >= 12 && dst.length > maxOf(80, src.length * 4)) {
            list.add(
                QaIssue(
                    entryId = item.id,
                    entryUid = item.entryUid,
                    filePath = item.filePath,
                    sourceText = item.sourceText,
                    translatedText = item.translatedText,
                    code = QaIssueCode.LENGTH_OUTLIER,
                    severity = QaSeverity.WARNING,
                    message = "الترجمة أطول بكثير من النص الأصلي (${dst.length} مقابل ${src.length} حرفاً)."
                )
            )
        }

        return list
    }

    fun inspect(
        items: List<QaInputItem>,
        keepUntranslatedTerms: Set<String> = emptySet()
    ): QualityReport {
        val issues = mutableListOf<QaIssue>()
        val translated = items.filter { it.translatedText.isNotBlank() }

        for (item in items) {
            issues.addAll(inspectSingleItem(item, keepUntranslatedTerms))
        }

        // Terminology consistency: same normalized short English source translated differently across entries
        val byNormalizedSource = translated.groupBy { it.sourceText.trim().lowercase() }
        for ((srcKey, group) in byNormalizedSource) {
            if (srcKey.length >= 3 && group.size > 1) {
                val distinctTranslations = group.map { it.translatedText.trim() }.toSet()
                if (distinctTranslations.size > 1) {
                    for (item in group) {
                        issues.add(
                            QaIssue(
                                entryId = item.id,
                                entryUid = item.entryUid,
                                filePath = item.filePath,
                                sourceText = item.sourceText,
                                translatedText = item.translatedText,
                                code = QaIssueCode.TERMINOLOGY_INCONSISTENCY,
                                severity = QaSeverity.WARNING,
                                message = "المصطلح نفسه مترجم بصيغ مختلفة (${distinctTranslations.size} صيغ)؛ يُفضّل توحيده."
                            )
                        )
                    }
                }
            }
        }

        // Duplicate target detection across distinct sources
        val byTarget = translated.groupBy { it.translatedText.trim().lowercase() }
        for ((_, group) in byTarget) {
            val distinctSources = group.map { it.sourceText.trim() }.toSet()
            if (group.size > 1 && distinctSources.size > 1) {
                for (item in group) {
                    issues.add(
                        QaIssue(
                            entryId = item.id,
                            entryUid = item.entryUid,
                            filePath = item.filePath,
                            sourceText = item.sourceText,
                            translatedText = item.translatedText,
                            code = QaIssueCode.DUPLICATE_TARGET,
                            severity = QaSeverity.INFO,
                            message = "الترجمة نفسها مستخدمة لأكثر من نص أصلي مختلف."
                        )
                    )
                }
            }
        }

        val countsByCode = issues.groupingBy { it.code }.eachCount()
        val filesWithErrors = issues
            .filter { it.severity == QaSeverity.ERROR }
            .map { it.filePath }
            .distinct()
            .sorted()

        return QualityReport(
            totalEntries = items.size,
            translatedCount = translated.size,
            pendingCount = items.size - translated.size,
            approvedCount = items.count { it.status == TranslationStatus.APPROVED },
            needsReviewCount = items.count { it.status == TranslationStatus.NEEDS_REVIEW },
            failedCount = items.count { it.status == TranslationStatus.FAILED },
            errorCount = issues.count { it.severity == QaSeverity.ERROR },
            warningCount = issues.count { it.severity == QaSeverity.WARNING },
            infoCount = issues.count { it.severity == QaSeverity.INFO },
            countsByCode = countsByCode,
            issues = issues,
            filesWithErrors = filesWithErrors
        )
    }
}
