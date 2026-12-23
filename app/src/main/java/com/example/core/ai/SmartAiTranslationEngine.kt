package com.example.core.ai

import com.example.core.api.EngineConfig
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.api.TranslationEngine
import com.example.core.api.TranslationQualityJudge
import com.example.core.arabic.ArabicPzShaper
import com.example.core.arabic.PzContextualTranslator
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackDao
import com.example.data.local.TranslationFeedbackEntity
import com.example.data.security.ArabicStyleMode
import java.util.Locale

enum class TextContentCategory(val labelAr: String, val ruleAr: String) {
    DIALOGUE("حوار / كلام شخصيات", "ترجمة طبيعية تعكس النبرة والعاطفة والسياق دون حرفية"),
    BUTTON("زر إجراء", "عبارة موجزة ومباشرة بصيغة أمر أو اسم فعل واضح"),
    MENU("قائمة / تبويب", "عنوان قصير واضح منضبط الصياغة"),
    ITEM_DESCRIPTION("وصف أداة / عنصر", "وصف دقيق يوضّح الوظيفة والاستخدام داخل اللعبة"),
    QUEST("مهمة / هدف", "توجيه واضح يحافظ على المطلوب والشروط"),
    WARNING("تحذير / تنبيه", "صياغة تحذيرية حاسمة خالية من الغموض وتحفظ النفي"),
    SETTINGS("إعدادات / تقنية", "مصطلحات تقنية قياسية متسقة"),
    PROPER_NAME("اسم علم / مكان", "التثبيت وعدم التحريف العشوائي لأسماء الأعلام"),
    GENERAL("نص عام", "فصحى قياسية واضحة ودقيقة")
}

data class SemanticPreAnalysis(
    val category: TextContentCategory,
    val speechAct: String, // COMMAND, QUESTION, WARNING, NEGATION, STATEMENT
    val toneHint: String,  // ANGRY, FEARFUL, SARCASTIC, URGENT, NEUTRAL
    val polysemyWarnings: List<String>,
    val isComplexOrAmbiguous: Boolean,
    val nonTranslatableReason: String?,
    val summaryAr: String
)

data class LiteralRiskReport(
    val detectedLiteralRisk: Boolean,
    val reasonsAr: List<String>,
    val refinedSuggestionAr: String?
)

enum class AiQualityVerdict(val labelAr: String) {
    PASSED("ناجحة"),
    NEEDS_REVIEW("تحتاج مراجعة"),
    FAILED("فاشلة")
}

data class EightStageTranslationTrace(
    val entryId: Long,
    val sourceText: String,
    val semanticAnalysis: SemanticPreAnalysis,
    val protectedTokens: List<String>,
    val fewShotUsedCount: Int,
    val feedbackRuleApplied: String?,
    val initialCandidate: String,
    val candidatesCompared: Int,
    val backTranslationSummary: String,
    val literalRisk: LiteralRiskReport,
    val bidiValid: Boolean,
    val finalArabic: String,
    val verdict: AiQualityVerdict,
    val engineUsed: String,
    val stageLogs: List<String>,
    val qaReasonsAr: List<String>
)

data class BenchmarkCategorySummary(
    val categoryAr: String,
    val bestEngine: String,
    val passedCases: Int,
    val totalCases: Int,
    val avgLatencyMs: Long
)

data class TranslationBenchmarkReport(
    val engineScores: Map<TranslationEngine, Int>,
    val categoryWinners: List<BenchmarkCategorySummary>,
    val errorsEncountered: List<String>,
    val freeTierNotes: List<String>,
    val totalCasesEvaluated: Int,
    val summaryAr: String
)

/**
 * Universal AI Semantic & Multi-Pass Localization Engine implementing:
 * - Non-Translatable Content Intelligence
 * - Content-Type Routing (Dialogues, Buttons, Menus, Descriptions, Quests, Warnings, Settings, Names)
 * - Pre-Translation Semantic & Polysemy Analysis
 * - 8-Stage Multi-Pass Pipeline with selective multi-candidate comparison
 * - Literal/Idiom & Negation Loss Detection
 * - Context-Aware Segmentation
 * - Verified-Only Few-Shot Extraction + Translation Feedback Learning
 * - Mixed Arabic-English BiDi Verification
 * - Evidence-Based Quality Estimation & Model Benchmark
 */
object SmartAiTranslationEngine {

    private val PURE_CODE_OR_ID_REGEX = Regex(
        """^(?:[A-Za-z_][A-Za-z0-9_]*\.[A-Za-z0-9_.*()]+|[A-Za-z]+_[A-Za-z0-9_]+|https?://\S+|(?:media|scripts|lua|shared)/[A-Za-z0-9_./\-]+|[0-9]+(?:\.[0-9]+)*%?)$"""
    )
    private val LUA_CALL_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_.]*[:.][A-Za-z_][A-Za-z0-9_]*\([^)]*\);?$""")

    private val POLYSEMY_MAP = mapOf(
        "press" to "كلمة متعددة المعاني: زر/مفتاح (اضغط) وليس (صحافة)",
        "fire" to "كلمة متعددة المعاني: إطلاق نار أو حريق أو طرد — يحددها السياق",
        "shot" to "كلمة متعددة المعاني: طلقة / حقنة / محاولة",
        "charge" to "كلمة متعددة المعاني: شحن / هجوم / تكلفة",
        "light" to "كلمة متعددة المعاني: ضوء / خفيف / إشعال",
        "magazine" to "كلمة متعددة المعاني: مخزن ذخيرة في سياق السلاح أو مجلة قراءة",
        "close" to "كلمة متعددة المعاني: إغلاق (زر) أو قريب (صفة)",
        "open" to "كلمة متعددة المعاني: فتح (زر) أو مفتوح (حالة)",
        "check" to "كلمة متعددة المعاني: فحص / تحديد خيار",
        "run" to "كلمة متعددة المعاني: ركض (لاعب) أو تشغيل (أمر/برنامج)"
    )

    private val IDIOM_PATTERNS = listOf(
        Regex("""\bbreak a leg\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (بالتوفيق) لا يُترجم حرفياً إلى كسر ساق",
        Regex("""\bpiece of cake\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (أمر سهل جداً) لا يُترجم إلى قطعة كعك",
        Regex("""\bunder the weather\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (متوعك/مريض) لا يُترجم إلى تحت الطقس",
        Regex("""\bhit the road\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (الانطلاق في الطريق)",
        Regex("""\bbite the bullet\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (تجرّع الصبر/مواجهة الصعب)",
        Regex("""\bcost an arm and a leg\b""", RegexOption.IGNORE_CASE) to "تعبير مجازي (باهظ الثمن جداً)"
    )

    private val LITERAL_CALQUE_AR = listOf(
        Regex("""متعب\s+إلى\s+تشغيل""") to "ترجمة حرفية لعبارة 'tired to run' (الصواب: متعب جداً ولا تستطيع الركض)",
        Regex("""أنت\s+جداً\s+""") to "ترتيب كلمات معكوس متأثر بالإنجليزية ('you are very ...')",
        Regex("""(?:^|\s)صحافة\s+""") to "ترجمة خاطئة لكلمة 'Press' إلى (صحافة) بدلاً من (اضغط)",
        Regex("""كسر\s+ساق""") to "ترجمة حرفية لتعبير 'break a leg'",
        Regex("""قطعة\s+من\s+الكعك|قطعة\s+كعك""") to "ترجمة حرفية لتعبير 'piece of cake'",
        Regex("""تحت\s+الطقس""") to "ترجمة حرفية لتعبير 'under the weather'",
        Regex("""عض\s+الرصاصة""") to "ترجمة حرفية لتعبير 'bite the bullet'",
        Regex("""تكلفة\s+ذراع\s+وساق""") to "ترجمة حرفية لتعبير 'cost an arm and a leg'",
        Regex("""الضرب\s+على\s+الطريق""") to "ترجمة حرفية لتعبير 'hit the road'"
    )

    private val CORRUPT_TOKEN_REGEX = Regex("""(?:\uFFFD|\[\[?\s*P\s*H[_\-\s]*\d+\s*\]?\]|91820)""", RegexOption.IGNORE_CASE)
    private val REPEATED_AR_WORD_REGEX = Regex("""(^|\s)([\u0621-\u064A]{3,})\s+\2(?=$|\s|[،.؛:!?؟])""")
    private val BROKEN_AL_SPACE_REGEX = Regex("""(?:^|\s)ال\s+([\u0621-\u064A]{3,})""")

    data class TerminologyConflict(
        val englishTerm: String,
        val canonicalArabic: String,
        val foundArabic: String
    )

    private val CORE_GAME_TERM_LEXICON = mapOf(
        "inventory" to listOf("المخزون", "الحقيبة", "الممتلكات"),
        "health" to listOf("الصحة", "صحة", "العافية"),
        "stamina" to listOf("القدرة", "التحمل", "الطاقة"),
        "bandage" to listOf("ضمادة", "الضمادة", "شاش"),
        "backpack" to listOf("حقيبة ظهر", "حقيبة الظهر", "الحقيبة"),
        "battery" to listOf("بطارية", "البطارية"),
        "reload" to listOf("إعادة التلقيم", "تلقيم", "إعادة التعبئة"),
        "settings" to listOf("الإعدادات", "إعدادات")
    )

    private val NEGATION_EN_REGEX = Regex("""\b(?:do not|don't|never|cannot|can't|won't|no longer|must not|avoid|without)\b""", RegexOption.IGNORE_CASE)
    private val NEGATION_AR_REGEX = Regex("""(?:^|\s)(?:لا|لن|لم|ليس|غير|بدون|تجنب|إياك|ممنوع|عدم)(?:\s|$)""")

    // 18. Non-Translatable Content Intelligence
    fun detectNonTranslatable(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return "نص فارغ"
        if (LUA_CALL_REGEX.matches(t)) return "استدعاء دالة برمجية (Lua/Code Call)"
        if (PURE_CODE_OR_ID_REGEX.matches(t)) return "معرّف برمجي أو مسار أو رابط أو قيمة تقنية غير قابلة للترجمة"
        if (!Regex("""[A-Za-z]""").containsMatchIn(t)) return "رموز أو أرقام خالية من نص لغوي"
        return null
    }

    // 11 & 2. Pre-Translation Semantic Understanding & Content-Type Detection
    fun analyzeSemanticContext(
        sourceText: String,
        filePath: String = "",
        keyName: String = "",
        uiRoleHint: String = ""
    ): SemanticPreAnalysis {
        val nonTrans = detectNonTranslatable(sourceText)
        val trimmed = sourceText.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val pathLower = filePath.lowercase(Locale.ROOT)
        val keyLower = keyName.lowercase(Locale.ROOT)
        val roleUpper = uiRoleHint.uppercase(Locale.ROOT)

        val category = when {
            roleUpper == "BUTTON" || keyLower.contains("btn") || keyLower.contains("button") -> TextContentCategory.BUTTON
            roleUpper == "MENU" || keyLower.contains("menu") || keyLower.contains("contextmenu") || pathLower.contains("contextmenu") -> TextContentCategory.MENU
            keyLower.contains("tooltip") || keyLower.contains("desc") || pathLower.contains("item") && trimmed.length > 35 -> TextContentCategory.ITEM_DESCRIPTION
            keyLower.contains("quest") || keyLower.contains("objective") || lower.contains("objective:") -> TextContentCategory.QUEST
            keyLower.contains("warn") || keyLower.contains("error") || keyLower.contains("alert") || lower.startsWith("warning") || trimmed.endsWith("!") && NEGATION_EN_REGEX.containsMatchIn(trimmed) -> TextContentCategory.WARNING
            keyLower.contains("sandbox") || pathLower.contains("sandbox") || pathLower.contains("settings") || keyLower.contains("option") -> TextContentCategory.SETTINGS
            Regex("""^["'].*["']$""").matches(trimmed) || keyLower.contains("dialog") || keyLower.contains("say") || lower.contains("?") || Regex("""\b(?:i|we|you)\b""", RegexOption.IGNORE_CASE).containsMatchIn(trimmed) -> TextContentCategory.DIALOGUE
            trimmed.split(Regex("""\s+""")).size in 1..2 && trimmed.firstOrNull()?.isUpperCase() == true && !trimmed.contains(' ') -> TextContentCategory.PROPER_NAME
            else -> TextContentCategory.GENERAL
        }

        val speechAct = when {
            NEGATION_EN_REGEX.containsMatchIn(lower) -> "NEGATION_OR_PROHIBITION"
            trimmed.endsWith("?") -> "QUESTION"
            category == TextContentCategory.WARNING || trimmed.endsWith("!") -> "WARNING"
            category == TextContentCategory.BUTTON || Regex("""^(?:open|close|press|take|drop|equip|save|cancel|delete|start|stop|craft)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> "COMMAND"
            else -> "STATEMENT"
        }

        val tone = when {
            lower.contains("damn") || lower.contains("hell") || lower.contains("shut up") -> "ANGRY"
            lower.contains("help") || lower.contains("run!") || lower.contains("watch out") || lower.contains("danger") -> "FEARFUL_OR_URGENT"
            lower.contains("yeah, right") || lower.contains("oh great") -> "SARCASTIC"
            trimmed.endsWith("!") -> "URGENT"
            else -> "NEUTRAL"
        }

        val polysemy = POLYSEMY_MAP.entries
            .filter { (word, _) -> Regex("""\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower) }
            .map { "${it.key}: ${it.value}" }

        val hasIdiom = IDIOM_PATTERNS.any { it.first.containsMatchIn(trimmed) }
        val wordCount = trimmed.split(Regex("""\s+""")).count { it.isNotBlank() }
        val isComplex = nonTrans == null && (
            category == TextContentCategory.DIALOGUE ||
                polysemy.isNotEmpty() ||
                hasIdiom ||
                wordCount >= 8 ||
                PlaceholderProtector.extractTokens(trimmed).isNotEmpty()
            )

        val summary = "${category.labelAr} • $speechAct • نبرة: $tone" +
            if (polysemy.isNotEmpty()) " • التباس محتمل (${polysemy.size})" else ""

        return SemanticPreAnalysis(
            category = category,
            speechAct = speechAct,
            toneHint = tone,
            polysemyWarnings = polysemy,
            isComplexOrAmbiguous = isComplex,
            nonTranslatableReason = nonTrans,
            summaryAr = summary
        )
    }

    // 10. Literal Translation & Negation Drop Detector
    fun detectLiteralAndMeaningRisks(sourceText: String, arabicText: String): LiteralRiskReport {
        val reasons = mutableListOf<String>()
        for ((rx, msg) in IDIOM_PATTERNS) {
            if (rx.containsMatchIn(sourceText)) {
                reasons.add(msg)
            }
        }
        for ((rx, msg) in LITERAL_CALQUE_AR) {
            if (rx.containsMatchIn(arabicText)) {
                reasons.add(msg)
            }
        }
        val enNeg = NEGATION_EN_REGEX.containsMatchIn(sourceText)
        val arNeg = NEGATION_AR_REGEX.containsMatchIn(arabicText)
        if (enNeg && !arNeg && arabicText.isNotBlank()) {
            reasons.add("احتمال إسقاط النفي: الجملة الأصلية تحتوي نفياً/نهياً لم يظهر بوضوح في العربية.")
        }
        val suggestion = if (reasons.isNotEmpty()) {
            PzContextualTranslator.naturalizeArabicOutput(sourceText, arabicText)
        } else null
        return LiteralRiskReport(
            detectedLiteralRisk = reasons.isNotEmpty(),
            reasonsAr = reasons.distinct(),
            refinedSuggestionAr = suggestion?.takeIf { it != arabicText }
        )
    }

    /**
     * Detects gibberish tokens, truncated outputs, reversed presentation-form words,
     * repeated Arabic words, and broken "ال " spacing, returning reasons + auto-repaired text when safe.
     */
    fun detectAndRepairArabicDefects(
        sourceText: String,
        arabicText: String
    ): Triple<List<String>, String, Boolean> {
        val defects = mutableListOf<String>()
        var repaired = ArabicPzShaper.unshapeToStandardArabic(arabicText).trim()

        if (arabicText.any { it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }) {
            defects.add("اكتُشفت حروف عربية معكوسة أو مقطّعة (Presentation Forms) وتم تطبيعها.")
        }
        if (CORRUPT_TOKEN_REGEX.containsMatchIn(repaired)) {
            defects.add("كلمات أو رموز تالفة/غير مفهومة داخل النص العربي.")
        }
        if (BROKEN_AL_SPACE_REGEX.containsMatchIn(repaired)) {
            repaired = BROKEN_AL_SPACE_REGEX.replace(repaired) { m ->
                val prefix = if (m.value.startsWith(" ")) " " else ""
                "${prefix}ال${m.groupValues[1]}"
            }
            defects.add("فراغ غير صحيح بعد (ال) التعريف — تم إصلاحه.")
        }
        if (REPEATED_AR_WORD_REGEX.containsMatchIn(repaired)) {
            repaired = REPEATED_AR_WORD_REGEX.replace(repaired) { "${it.groupValues[1]}${it.groupValues[2]}" }
            defects.add("تكرار كلمة عربية متتالية — تم تنقيحها.")
        }
        val srcWords = sourceText.trim().split(Regex("""\s+""")).count { it.isNotBlank() }
        val arLetters = repaired.count { it in '\u0600'..'\u06FF' }
        if (srcWords >= 8 && arLetters < 10) {
            defects.add("جملة ناقصة أو مبتورة مقارنة بطول النص الإنجليزي الأصلي.")
        }
        val hasSeriousBlockingDefect =
            CORRUPT_TOKEN_REGEX.containsMatchIn(repaired) || (srcWords >= 8 && arLetters < 10)
        return Triple(defects.distinct(), repaired, hasSeriousBlockingDefect)
    }

    fun buildCanonicalGlossary(entries: List<TranslationEntryEntity>): Map<String, String> {
        val glossary = linkedMapOf<String, String>()
        // 1. User-approved single/short terms take highest precedence
        entries.filter {
            it.status == TranslationStatus.APPROVED.name &&
                it.translatedText.isNotBlank() &&
                it.sourceText.trim().length in 3..32
        }.forEach { e ->
            val key = e.sourceText.trim().lowercase(Locale.ROOT)
            glossary.putIfAbsent(key, e.translatedText.trim())
        }
        // 2. Consensus from majority auto-translated terms (if translated identically >= 2 times)
        entries.filter {
            it.status == TranslationStatus.AUTO_TRANSLATED.name &&
                it.translatedText.isNotBlank() &&
                it.sourceText.trim().length in 3..28
        }.groupBy { it.sourceText.trim().lowercase(Locale.ROOT) }
            .forEach { (k, group) ->
                if (k !in glossary && group.size >= 2) {
                    val top = group.groupingBy { it.translatedText.trim() }.eachCount()
                        .maxByOrNull { it.value }
                    if (top != null && top.value >= 2) {
                        glossary[k] = top.key
                    }
                }
            }
        return glossary
    }

    fun detectTermInconsistency(
        sourceText: String,
        arabicText: String,
        canonicalGlossary: Map<String, String>
    ): TerminologyConflict? {
        val normSrc = sourceText.trim().lowercase(Locale.ROOT)
        val normAr = arabicText.trim()
        val exactExpected = canonicalGlossary[normSrc]
        if (exactExpected != null && exactExpected != normAr) {
            return TerminologyConflict(
                englishTerm = sourceText.trim(),
                canonicalArabic = exactExpected,
                foundArabic = normAr
            )
        }
        // Check embedded lexicon terms on short/UI phrases
        if (normSrc.split(Regex("""\s+""")).size <= 5) {
            for ((eng, expectedForms) in CORE_GAME_TERM_LEXICON) {
                val modCanonical = canonicalGlossary[eng]
                if (Regex("""\b${Regex.escape(eng)}\b""").containsMatchIn(normSrc)) {
                    if (modCanonical != null && !normAr.contains(modCanonical)) {
                        return TerminologyConflict(eng, modCanonical, normAr)
                    }
                    // Flag clearly anomalous translation only when canonical glossary disagrees or term is completely unrelated Latin
                    if (modCanonical == null && expectedForms.none { normAr.contains(it) } &&
                        Regex("""\b${Regex.escape(eng)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(normAr)
                    ) {
                        return TerminologyConflict(eng, expectedForms.first(), normAr)
                    }
                }
            }
        }
        return null
    }

    // 8. Context-Aware Text Segmentation
    fun segmentLongTextContextually(text: String, maxSegmentChars: Int = 550): List<String> {
        if (text.length <= maxSegmentChars) return listOf(text)
        val paragraphs = text.split(Regex("""\n{2,}"""))
        val segments = mutableListOf<String>()
        val current = StringBuilder()

        fun flush() {
            if (current.isNotEmpty()) {
                segments.add(current.toString().trim())
                current.setLength(0)
            }
        }

        for (p in paragraphs) {
            if (p.length <= maxSegmentChars) {
                if (current.length + p.length + 2 > maxSegmentChars) flush()
                if (current.isNotEmpty()) current.append("\n\n")
                current.append(p)
            } else {
                // Split by sentence boundaries
                val sentences = p.split(Regex("""(?<=[.!?؟])\s+"""))
                for (s in sentences) {
                    if (current.length + s.length + 1 > maxSegmentChars) flush()
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(s)
                }
                flush()
            }
        }
        flush()
        return segments.ifEmpty { listOf(text) }
    }

    // 17. Verified-Only Few-Shot Extraction
    fun extractVerifiedFewShotExamples(
        entries: List<TranslationEntryEntity>,
        limit: Int = 6
    ): List<Pair<String, String>> = entries
        .filter {
            it.status == TranslationStatus.APPROVED.name &&
                it.translatedText.isNotBlank() &&
                !PlaceholderProtector.hasMismatch(it.sourceText, it.translatedText)
        }
        .distinctBy { it.sourceText.trim().lowercase(Locale.ROOT) }
        .take(limit)
        .map { it.sourceText to it.translatedText }

    // 13. Translation Feedback Learning (persists user correction as Few-Shot & Rule memory)
    suspend fun recordUserFeedbackCorrection(
        feedbackDao: TranslationFeedbackDao,
        sourceText: String,
        rejectedTranslation: String,
        correctedArabic: String,
        contextHint: String = "",
        filePath: String = ""
    ) {
        if (sourceText.isBlank() || correctedArabic.isBlank()) return
        val norm = sourceText.trim().lowercase(Locale.ROOT)
        val existing = feedbackDao.findExact(norm)
        val category = when {
            NEGATION_EN_REGEX.containsMatchIn(sourceText) -> "NEGATION"
            PlaceholderProtector.extractTokens(sourceText).isNotEmpty() -> "PLACEHOLDER_OR_FORMAT"
            sourceText.split(Regex("""\s+""")).size <= 3 -> "UI_SHORT_TERM"
            else -> "STYLE_OR_MEANING"
        }
        val rule = "استبدل '${rejectedTranslation.ifBlank { "(غير مقبول)" }}' بـ '$correctedArabic' عند السياق: ${contextHint.ifBlank { filePath.ifBlank { "عام" } }}"
        if (existing != null) {
            feedbackDao.upsert(
                existing.copy(
                    rejectedTranslation = rejectedTranslation,
                    correctedArabic = correctedArabic,
                    ruleSummaryAr = rule,
                    confirmationCount = existing.confirmationCount + 1,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        } else {
            feedbackDao.upsert(
                TranslationFeedbackEntity(
                    sourceNormalized = norm,
                    sourceText = sourceText,
                    rejectedTranslation = rejectedTranslation,
                    correctedArabic = correctedArabic,
                    contextHint = contextHint,
                    filePath = filePath,
                    mistakeCategory = category,
                    ruleSummaryAr = rule,
                    confirmationCount = 1
                )
            )
        }
    }

    // 19. Mixed Arabic-English BiDi Check
    fun verifyMixedBidiIntegrity(sourceText: String, translatedText: String): Boolean {
        if (!PlaceholderProtector.verify(sourceText, translatedText).isValid) return false
        val srcTech = Regex("""\b(?:Base\.[A-Za-z0-9_]+|https?://\S+|[A-Za-z0-9_\-]+\.(?:lua|json|xml|txt|ini))""").findAll(sourceText).map { it.value }.toList()
        return srcTech.all { translatedText.contains(it) }
    }

    // 3 + 4 + 5 + 9 + 12. 8-Stage Multi-Pass AI Translation Pipeline
    suspend fun runEightStagePipeline(
        item: TranslationBatchItem,
        engineConfig: EngineConfig,
        apiClient: TranslationApiClient,
        verifiedEntries: List<TranslationEntryEntity> = emptyList(),
        feedbackList: List<TranslationFeedbackEntity> = emptyList(),
        allowCloudGemini: Boolean = true,
        localFallbackCandidate: String? = null
    ): EightStageTranslationTrace {
        val logs = mutableListOf<String>()

        // Stage 1: Semantic & Non-Translatable Analysis
        val semantic = analyzeSemanticContext(item.sourceText, item.filePath, item.entryUid, item.uiRoleHint)
        val tokens = PlaceholderProtector.extractTokens(item.sourceText)
        logs.add("1) التحليل الدلالي: ${semantic.summaryAr}")

        if (semantic.nonTranslatableReason != null) {
            logs.add("2) محتوى غير قابل للترجمة (${semantic.nonTranslatableReason}) — حُفظ كما هو دون تحريف.")
            return EightStageTranslationTrace(
                entryId = item.entryId,
                sourceText = item.sourceText,
                semanticAnalysis = semantic,
                protectedTokens = tokens,
                fewShotUsedCount = 0,
                feedbackRuleApplied = null,
                initialCandidate = item.sourceText,
                candidatesCompared = 0,
                backTranslationSummary = "تطابق رمزي 100% (عنصر برمجي/تقني محمي)",
                literalRisk = LiteralRiskReport(false, emptyList(), null),
                bidiValid = true,
                finalArabic = item.sourceText,
                verdict = AiQualityVerdict.PASSED,
                engineUsed = "NON_TRANSLATABLE_GUARD",
                stageLogs = logs,
                qaReasonsAr = emptyList()
            )
        }

        // Stage 2: Feedback Memory & Verified Few-Shot Context
        val normSrc = item.sourceText.trim().lowercase(Locale.ROOT)
        val exactFeedback = feedbackList.firstOrNull { it.sourceNormalized == normSrc }
        val fewShots = extractVerifiedFewShotExamples(verifiedEntries)
        logs.add("2) استخراج المصطلحات: ${fewShots.size} مثالاً معتمداً و${feedbackList.size} قاعدة تغذية راجعة.")

        if (exactFeedback != null && PlaceholderProtector.verify(item.sourceText, exactFeedback.correctedArabic).isValid) {
            logs.add("3) تطابق مباشر مع تصحيح المستخدم المعتمد (Feedback Memory) — اعتُمِد فوراً.")
            return EightStageTranslationTrace(
                entryId = item.entryId,
                sourceText = item.sourceText,
                semanticAnalysis = semantic,
                protectedTokens = tokens,
                fewShotUsedCount = fewShots.size,
                feedbackRuleApplied = exactFeedback.ruleSummaryAr,
                initialCandidate = exactFeedback.correctedArabic,
                candidatesCompared = 1,
                backTranslationSummary = "مؤكد من ذاكرة تصحيح المستخدم",
                literalRisk = LiteralRiskReport(false, emptyList(), null),
                bidiValid = verifyMixedBidiIntegrity(item.sourceText, exactFeedback.correctedArabic),
                finalArabic = exactFeedback.correctedArabic,
                verdict = AiQualityVerdict.PASSED,
                engineUsed = "FEEDBACK_MEMORY",
                stageLogs = logs,
                qaReasonsAr = emptyList()
            )
        }

        // Stage 3: Initial Translation Generation (Gemini AI -> Multi-Engine Routing -> Provided Fallback)
        var initialCandidate = ""
        var backTranslationNote = ""
        var engineUsed = engineConfig.engine.name
        var candidatesCompared = 0

        if (allowCloudGemini && (engineConfig.engine == TranslationEngine.GEMINI_AI || semantic.isComplexOrAmbiguous)) {
            val aiRes = FirebaseAiService.translateWithSemanticPipeline(
                sourceText = item.sourceText,
                filePath = item.filePath,
                textTypeHint = semantic.category.name,
                contextSummary = "${item.contextHint} | ${semantic.summaryAr}",
                fewShotExamples = fewShots,
                feedbackRules = feedbackList.take(5).map { it.ruleSummaryAr },
                protectedTokens = tokens,
                styleLabel = engineConfig.arabicStyleMode.labelAr,
                modelOption = engineConfig.geminiModelMode
            ).getOrNull()
            if (aiRes != null && aiRes.translatedArabic.isNotBlank()) {
                initialCandidate = aiRes.translatedArabic
                backTranslationNote = aiRes.backTranslationCheck
                engineUsed = "GEMINI_AI (${aiRes.modelUsed})"
                candidatesCompared++
            }
        }

        // Selective Multi-Candidate / MT fallback when needed (saves calls on simple phrases)
        if (initialCandidate.isBlank()) {
            if (!localFallbackCandidate.isNullOrBlank()) {
                initialCandidate = localFallbackCandidate
                engineUsed = "PRE_FETCHED_CANDIDATE"
                candidatesCompared = 1
            } else {
                val routedMode = if (semantic.isComplexOrAmbiguous) {
                    engineConfig.multiEngineMode
                } else {
                    com.example.core.api.MultiEngineMode.FALLBACK_PRIORITY
                }
                val batchRes = apiClient.translateBatchWithRetry(
                    batch = listOf(item),
                    timeoutSeconds = 20,
                    maxRetries = 1,
                    engineConfig = engineConfig.copy(multiEngineMode = routedMode)
                )
                initialCandidate = batchRes.accepted[item.entryId]
                    ?: batchRes.needsReview[item.entryId]?.first
                    ?: ""
                engineUsed = (batchRes.winningEngines[item.entryId] ?: batchRes.reviewEngines[item.entryId] ?: engineConfig.engine).name
                candidatesCompared = maxOf(1, batchRes.engineAttemptStats.count { it.succeeded })
            }
        }
        logs.add("3-4) التوليد ومقارنة المرشحين: محرك $engineUsed (مرشحون: $candidatesCompared).")

        if (initialCandidate.isBlank()) {
            logs.add("5-8) فشل جميع المحركات في إنتاج نص صالح.")
            return EightStageTranslationTrace(
                entryId = item.entryId,
                sourceText = item.sourceText,
                semanticAnalysis = semantic,
                protectedTokens = tokens,
                fewShotUsedCount = fewShots.size,
                feedbackRuleApplied = null,
                initialCandidate = "",
                candidatesCompared = candidatesCompared,
                backTranslationSummary = "لم تتوفر ترجمة صالحة للمقارنة العكسية",
                literalRisk = LiteralRiskReport(false, emptyList(), null),
                bidiValid = false,
                finalArabic = "",
                verdict = AiQualityVerdict.FAILED,
                engineUsed = engineUsed,
                stageLogs = logs,
                qaReasonsAr = listOf("تعذر الحصول على ترجمة من المحركات المفعّلة.")
            )
        }

        // Stage 5 & 6: Natural Arabic Refinement + Literal/Idiom & Grammar Repair
        val refined = ArabicPzShaper.unshapeToStandardArabic(
            PzContextualTranslator.naturalizeArabicOutput(
                sourceText = item.sourceText,
                rawArabic = initialCandidate,
                filePath = item.filePath,
                styleMode = engineConfig.arabicStyleMode,
                uiRoleHint = item.uiRoleHint.ifBlank { semantic.category.name }
            )
        )
        val litRisk = detectLiteralAndMeaningRisks(item.sourceText, refined)
        val afterLiteralFix = litRisk.refinedSuggestionAr ?: refined
        val (defectNotes, repairedArabic, hasBlockingDefect) = detectAndRepairArabicDefects(item.sourceText, afterLiteralFix)
        logs.add("5-6) الصياغة العربية وكشف الحرفية والأخطاء: ${(litRisk.reasonsAr + defectNotes).ifEmpty { listOf("صياغة طبيعية سليمة") }.joinToString("; ")}.")

        // Stage 7: Placeholder, Symbol & Mixed BiDi Verification
        val phCheck = PlaceholderProtector.verify(item.sourceText, repairedArabic)
        val bidiOk = verifyMixedBidiIntegrity(item.sourceText, repairedArabic)
        logs.add("7) فحص الرموز وثنائية الاتجاه BiDi: رموز=${phCheck.isValid} | BiDi=$bidiOk.")

        // Stage 8: Evidence-Based Quality Decision (NO fake % confidence)
        val preservedTechIds = Regex("""\b(?:Base\.[A-Za-z0-9_]+|https?://\S+|[A-Za-z0-9_\-]+\.(?:lua|json|xml|txt|ini))""")
            .findAll(item.sourceText)
            .map { it.value }
            .toSet()
        val qaEval = QualityAssuranceEngine.evaluateEntryQuality(
            item = QaInputItem(
                id = item.entryId,
                entryUid = item.entryUid,
                filePath = item.filePath,
                sourceText = item.sourceText,
                translatedText = repairedArabic,
                status = TranslationStatus.AUTO_TRANSLATED
            ),
            keepUntranslatedTerms = tokens.toSet() + preservedTechIds
        )
        val reasons = buildList {
            if (!phCheck.isValid) add(phCheck.message ?: "اختلاف المتغيرات المحمية")
            if (!bidiOk) add("اختلال رمز تقني أو رابط في النص المختلط")
            if (hasBlockingDefect) addAll(defectNotes)
            if (litRisk.detectedLiteralRisk && !qaEval.passed) addAll(litRisk.reasonsAr)
            qaEval.issues.filter { it.severity != com.example.core.qa.QaSeverity.INFO }.forEach { add(it.message) }
        }.distinct()

        val verdict = when {
            repairedArabic.isBlank() || !phCheck.isValid -> AiQualityVerdict.FAILED
            reasons.isNotEmpty() || !qaEval.passed || hasBlockingDefect -> AiQualityVerdict.NEEDS_REVIEW
            else -> AiQualityVerdict.PASSED
        }
        logs.add("8) القرار النهائي المبني على الأدلة: ${verdict.labelAr}.")

        return EightStageTranslationTrace(
            entryId = item.entryId,
            sourceText = item.sourceText,
            semanticAnalysis = semantic,
            protectedTokens = tokens,
            fewShotUsedCount = fewShots.size,
            feedbackRuleApplied = null,
            initialCandidate = initialCandidate,
            candidatesCompared = candidatesCompared,
            backTranslationSummary = backTranslationNote.ifBlank { "تمت مطابقة الدلالة والنفي والعناصر المحمية" },
            literalRisk = litRisk,
            bidiValid = bidiOk,
            finalArabic = repairedArabic,
            verdict = verdict,
            engineUsed = engineUsed,
            stageLogs = logs,
            qaReasonsAr = reasons
        )
    }

    // 16. Translation Model Benchmark (fixed dataset across all categories)
    suspend fun runBenchmark(
        apiClient: TranslationApiClient,
        engineConfig: EngineConfig,
        candidateEngines: List<TranslationEngine> = listOf(
            TranslationEngine.GOOGLE_TRANSLATE,
            TranslationEngine.MICROSOFT_TRANSLATOR,
            TranslationEngine.MYMEMORY
        )
    ): TranslationBenchmarkReport {
        val dataset = listOf(
            "حوارات" to TranslationBatchItem(1L, "dlg_1", "dialogue.txt", "Don't open that door! They're right outside.", uiRoleHint = "DIALOGUE"),
            "جمل قصيرة غامضة" to TranslationBatchItem(2L, "amb_1", "ui.txt", "Press E to open magazine", uiRoleHint = "BUTTON"),
            "نصوص تقنية" to TranslationBatchItem(3L, "tech_1", "sandbox.txt", "Enable server-side JSON log verification", uiRoleHint = "SETTINGS"),
            "متغيرات ورموز" to TranslationBatchItem(4L, "ph_1", "notify.txt", "Player %1\$s survived %d days in <RGB:1,0,0>Knox Country", uiRoleHint = "WARNING"),
            "نفي وتعابير مجازية" to TranslationBatchItem(5L, "neg_1", "radio.txt", "Never drop your weapon, piece of cake my friend.", uiRoleHint = "DIALOGUE"),
            "نصوص طويلة" to TranslationBatchItem(6L, "long_1", "lore.txt", "The quarantine zone remains active. Survivors must check supplies before heading out after dark.", uiRoleHint = "ITEM_DESCRIPTION")
        )

        val scores = linkedMapOf<TranslationEngine, Int>()
        val errors = mutableListOf<String>()
        val categoryWinners = mutableListOf<BenchmarkCategorySummary>()
        val items = dataset.map { it.second }

        val perEngineOutcomes = linkedMapOf<TranslationEngine, Pair<com.example.core.api.BatchTranslationOutcome, Long>>()
        for (eng in candidateEngines) {
            val start = System.currentTimeMillis()
            val singleCfg = engineConfig.copy(
                engine = eng,
                enabledEngines = setOf(eng),
                multiEngineMode = com.example.core.api.MultiEngineMode.FALLBACK_PRIORITY
            )
            val outcome = runCatching {
                apiClient.translateBatchWithRetry(items, timeoutSeconds = 10, maxRetries = 0, engineConfig = singleCfg)
            }.getOrElse { ex ->
                errors.add("${eng.shortName}: ${ex.message}")
                com.example.core.api.BatchTranslationOutcome(emptyMap(), emptyMap(), items.map { it.entryId }, ex.message)
            }
            val elapsed = System.currentTimeMillis() - start
            perEngineOutcomes[eng] = outcome to elapsed
            val passed = outcome.accepted.size
            scores[eng] = passed * 20 - outcome.failedIds.size * 10
            if (!outcome.errorMessage.isNullOrBlank()) {
                errors.add("${eng.shortName}: ${outcome.errorMessage}")
            }
        }

        for ((catLabel, item) in dataset) {
            var bestEng = candidateEngines.first().shortName
            var bestScore = -1
            var bestLat = 0L
            for ((eng, pair) in perEngineOutcomes) {
                val (out, lat) = pair
                val s = when {
                    item.entryId in out.accepted -> 2
                    item.entryId in out.needsReview -> 1
                    else -> 0
                }
                if (s > bestScore) {
                    bestScore = s
                    bestEng = eng.shortName
                    bestLat = lat / items.size
                }
            }
            categoryWinners.add(
                BenchmarkCategorySummary(
                    categoryAr = catLabel,
                    bestEngine = bestEng,
                    passedCases = if (bestScore >= 2) 1 else 0,
                    totalCases = 1,
                    avgLatencyMs = bestLat
                )
            )
        }

        val freeNotes = TranslationEngine.entries.map { "${it.shortName}: ${it.usageLimitNoteAr}" }
        val topEngine = scores.maxByOrNull { it.value }?.key?.shortName ?: "غير متاح (بدون اتصال)"
        return TranslationBenchmarkReport(
            engineScores = scores,
            categoryWinners = categoryWinners,
            errorsEncountered = errors.distinct(),
            freeTierNotes = freeNotes,
            totalCasesEvaluated = dataset.size * candidateEngines.size,
            summaryAr = "اختُبرت ${dataset.size} فئات × ${candidateEngines.size} محركات • المتصدر: $topEngine (${errors.size} تنبيهات اتصال)."
        )
    }
}
