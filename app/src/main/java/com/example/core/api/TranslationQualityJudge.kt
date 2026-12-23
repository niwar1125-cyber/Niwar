package com.example.core.api

import com.example.core.arabic.ArabicPzShaper
import com.example.core.arabic.PzContextualTranslator
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.EntryQaEvaluation
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QaIssueCode
import com.example.core.qa.QaSeverity
import com.example.core.qa.QualityAssuranceEngine

data class EvaluatedCandidate(
    val engine: TranslationEngine,
    val rawText: String,
    val finalText: String,
    val score: Int,
    val passedQa: Boolean,
    val placeholderValid: Boolean,
    val reviewReason: String?,
    val isCorruptOrEcho: Boolean
)

data class JudgeDecision(
    val winner: EvaluatedCandidate?,
    val accepted: Boolean,
    val needsReviewReason: String?,
    val candidateEvaluations: List<EvaluatedCandidate>
)

/**
 * Smart linguistic judge that cleans, validates, and scores candidate translations
 * across multiple machine translation engines, picking the highest-quality,
 * context-accurate Arabic output without any hardcoded translation dictionary.
 */
object TranslationQualityJudge {

    private val ARABIC_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]""")
    private val LATIN_WORD_REGEX = Regex("""[A-Za-z]{3,}""")
    private val CORRUPT_QMARK_REGEX = Regex("""\?{2,}""")
    private val DIALOGUE_HINT_REGEX = Regex("""["'?!؟]|^(?:you|we|i|he|she|they|don't|can't|what|why|how|please|hey|wait)\b""", RegexOption.IGNORE_CASE)

    fun cleanCandidate(
        sourceText: String,
        rawCandidateCore: String,
        leadingWs: String,
        trailingWs: String,
        markers: List<String>,
        filePath: String,
        isTargetArabic: Boolean,
        styleMode: com.example.data.security.ArabicStyleMode = com.example.data.security.ArabicStyleMode.FUSHA_CLEAR,
        uiRoleHint: String = ""
    ): String {
        val sanitized = TranslationApiClient.sanitizeEngineText(rawCandidateCore).trim()
        if (sanitized.isEmpty()) return ""

        val restored = TranslationApiClient.sanitizeEngineText(
            leadingWs + PlaceholderProtector.restoreMarkers(sanitized, markers) + trailingWs
        )

        return if (isTargetArabic) {
            TranslationApiClient.sanitizeEngineText(
                ArabicPzShaper.unshapeToStandardArabic(
                    PzContextualTranslator.naturalizeArabicOutput(
                        sourceText = sourceText,
                        rawArabic = restored,
                        filePath = filePath,
                        styleMode = styleMode,
                        uiRoleHint = uiRoleHint
                    )
                )
            )
        } else {
            restored
        }
    }

    fun evaluateCandidate(
        engine: TranslationEngine,
        item: TranslationBatchItem,
        cleanedText: String,
        rawText: String,
        hasTranslatableLatinWords: Boolean,
        isTargetArabic: Boolean,
        protectedTerms: Set<String> = emptySet()
    ): EvaluatedCandidate {
        val sourceHasQMarks = CORRUPT_QMARK_REGEX.containsMatchIn(item.sourceText)
        val trimmed = cleanedText.trim()
        if (trimmed.isEmpty()) {
            return EvaluatedCandidate(
                engine = engine,
                rawText = rawText,
                finalText = "",
                score = -1000,
                passedQa = false,
                placeholderValid = false,
                reviewReason = "أعاد المحرك نصاً فارغاً.",
                isCorruptOrEcho = true
            )
        }

        if (!sourceHasQMarks && CORRUPT_QMARK_REGEX.containsMatchIn(trimmed)) {
            return EvaluatedCandidate(
                engine = engine,
                rawText = rawText,
                finalText = trimmed,
                score = -500,
                passedQa = false,
                placeholderValid = false,
                reviewReason = "علامات استفهام تالفة (???) في مخرج المحرك.",
                isCorruptOrEcho = true
            )
        }

        val phCheck = PlaceholderProtector.verify(item.sourceText, cleanedText)
        val isEcho = isTargetArabic &&
            hasTranslatableLatinWords &&
            !ARABIC_REGEX.containsMatchIn(cleanedText) &&
            trimmed.equals(item.sourceText.trim(), ignoreCase = true)

        if (!isTargetArabic) {
            val score = if (phCheck.isValid) 80 + engine.priorityWeight else -50
            return EvaluatedCandidate(
                engine = engine,
                rawText = rawText,
                finalText = cleanedText,
                score = score,
                passedQa = phCheck.isValid,
                placeholderValid = phCheck.isValid,
                reviewReason = phCheck.message,
                isCorruptOrEcho = false
            )
        }

        val qaEval: EntryQaEvaluation = QualityAssuranceEngine.evaluateEntryQuality(
            item = QaInputItem(
                id = item.entryId,
                entryUid = item.entryUid,
                filePath = item.filePath,
                sourceText = item.sourceText,
                translatedText = cleanedText,
                status = TranslationStatus.AUTO_TRANSLATED
            ),
            keepUntranslatedTerms = protectedTerms
        )

        var score = 0
        score += if (phCheck.isValid) 45 else -90
        if (isEcho) score -= 80
        if (qaEval.passed) score += 35

        for (issue in qaEval.issues) {
            score -= when (issue.code) {
                QaIssueCode.EMPTY -> 100
                QaIssueCode.PLACEHOLDER_MISMATCH -> 80
                QaIssueCode.NO_ARABIC -> 65
                QaIssueCode.UNCHANGED -> 60
                QaIssueCode.INCOMPREHENSIBLE_GARBLED -> 45
                QaIssueCode.LITERAL_OR_BAD_ORDER -> 30
                QaIssueCode.LEFTOVER_ENGLISH -> 25
                QaIssueCode.REPEATED_WORD -> 22
                QaIssueCode.GRAMMAR_OR_SPELLING -> 20
                QaIssueCode.LENGTH_OUTLIER -> 18
                QaIssueCode.PUNCTUATION_MISMATCH -> 12
                else -> 5
            }
        }

        // Arabic fluency & character balance bonuses
        val arabicChars = ARABIC_REGEX.findAll(trimmed).count()
        val latinWords = LATIN_WORD_REGEX.findAll(
            trimmed.replace(Regex("""%(?:\d+\$)?[sdif]|</?[^>]+>|\{\d+\}|Project Zomboid""", RegexOption.IGNORE_CASE), " ")
        ).count()
        if (arabicChars > 0 && latinWords == 0) {
            score += 15
        }
        val srcLen = maxOf(1, item.sourceText.trim().length)
        val ratio = trimmed.length.toDouble() / srcLen.toDouble()
        if (ratio in 0.35..3.2) {
            score += 6
        }
        // Dialogue / sentence naturalness check
        if (DIALOGUE_HINT_REGEX.containsMatchIn(item.sourceText.trim())) {
            if (item.sourceText.trim().endsWith("?") && (trimmed.endsWith("؟") || trimmed.endsWith("?"))) {
                score += 5
            }
            if (arabicChars >= 4 && !trimmed.contains("إلى تشغيل")) {
                score += 4
            }
        }

        val litRisk = com.example.core.ai.SmartAiTranslationEngine.detectLiteralAndMeaningRisks(item.sourceText, cleanedText)
        val bidiIntact = com.example.core.ai.SmartAiTranslationEngine.verifyMixedBidiIntegrity(item.sourceText, cleanedText)
        if (litRisk.detectedLiteralRisk) {
            score -= 22 * litRisk.reasonsAr.size
        }
        if (!bidiIntact) {
            score -= 35
        }

        score += engine.priorityWeight

        val reviewReason = when {
            !phCheck.isValid -> phCheck.message ?: "اختلاف الرموز المحمية بعد الترجمة"
            !bidiIntact -> "اختلال العناصر التقنية أو المسارات في النص المختلط (BiDi)"
            isEcho -> "أعاد المحرك النص الأصلي دون ترجمة — يحتاج مراجعة"
            litRisk.detectedLiteralRisk -> litRisk.reasonsAr.firstOrNull() ?: "اشتباه ترجمة حرفية أو فقدان نفي"
            !qaEval.passed -> qaEval.primaryReason ?: "تحتاج مراجعة جودة لغوية"
            else -> null
        }

        val passedAll = phCheck.isValid && bidiIntact && !isEcho && !litRisk.detectedLiteralRisk && qaEval.passed
        return EvaluatedCandidate(
            engine = engine,
            rawText = rawText,
            finalText = cleanedText,
            score = score,
            passedQa = passedAll,
            placeholderValid = phCheck.isValid,
            reviewReason = reviewReason,
            isCorruptOrEcho = isEcho
        )
    }

    fun selectBestCandidate(candidates: List<EvaluatedCandidate>): JudgeDecision {
        if (candidates.isEmpty()) {
            return JudgeDecision(
                winner = null,
                accepted = false,
                needsReviewReason = "لم تُنتج أي من المحركات المفعّلة ترجمة صالحة.",
                candidateEvaluations = emptyList()
            )
        }

        val ranked = candidates.sortedWith(
            compareByDescending<EvaluatedCandidate> { it.passedQa }
                .thenByDescending { it.placeholderValid }
                .thenByDescending { !it.isCorruptOrEcho }
                .thenByDescending { it.score }
        )
        val best = ranked.first()
        return JudgeDecision(
            winner = best,
            accepted = best.passedQa,
            needsReviewReason = if (best.passedQa) null else (best.reviewReason ?: "تحتاج مراجعة جودة لغوية"),
            candidateEvaluations = ranked
        )
    }
}
