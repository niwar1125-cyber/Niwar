package com.example.core.arabic

import com.example.core.qa.PlaceholderProtector
import com.example.data.security.ArabicStyleMode
import java.util.Locale

/**
 * Post-MT Arabic linguistic normalizer & grammar/word-order corrector for Project Zomboid mods.
 * Operates purely on machine-translated output (no word/phrase lookup dictionary) to repair:
 * - Separated Arabic letters (e.g., "ا ل ب ا ب" -> "الباب")
 * - Invisible BiDi/zero-width artifacts and exotic Unicode whitespace
 * - Common EN->AR machine translation word-order calques ("أنت جداً متعب" -> "أنت متعب جداً")
 * - Literal infinitive/verb calques ("متعب إلى تشغيل" -> "متعب جداً ولا تستطيع الركض")
 * - Context disambiguation (e.g., "Open" button vs popup, "Press" key vs journalism)
 * - Punctuation spacing and style enforcement (Fusha clear / concise UI / optional relaxed)
 */
object PzContextualTranslator {

    private val INVISIBLE_ARTIFACT_REGEX = Regex("""[\u061C\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD\uFFFD]""")
    private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2000-\u200A\u202F\u205F]""")
    private val SPACED_ARABIC_LETTERS_REGEX = Regex("""(^|\s)([\u0621-\u064A](?:\s+[\u0621-\u064A]){2,})(?=$|\s|[.،!؟:])""")
    private val INVERTED_ADVERB_WITH_PRONOUN = Regex("""(^|\s)(أنت|أنا|هو|هي|نحن|هم)\s+جداً\s+([^\s،.!؟]+)""")
    private val INVERTED_ADVERB_HEAD = Regex("""^(جداً)\s+([^\s،.!؟]+)""")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([،.!؟:])""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")
    private val REPEATED_PUNCT_REGEX = Regex("""([،.؟!])\1{2,}""")
    private val MID_WORD_TEH_MARBUTA_REGEX = Regex("""([\u0621-\u064A]+)\u0629([\u0621-\u064A]+)""")

    fun naturalizeArabicOutput(
        sourceText: String,
        rawArabic: String,
        filePath: String = "",
        styleMode: ArabicStyleMode = ArabicStyleMode.FUSHA_CLEAR,
        uiRoleHint: String = ""
    ): String {
        if (rawArabic.isBlank()) return rawArabic

        val (masked, markers) = PlaceholderProtector.protectWithMarkers(rawArabic)
        var text = masked
            .replace(UNICODE_SPACE_REGEX, " ")
            .replace(INVISIBLE_ARTIFACT_REGEX, "")
        val srcLower = sourceText.lowercase(Locale.ROOT)
        val pathLower = filePath.lowercase(Locale.ROOT)
        val roleUpper = uiRoleHint.uppercase(Locale.ROOT)

        // 1. Repair separated Arabic letters caused by broken tokenization ("ا ل ب ا ب" -> "الباب")
        text = SPACED_ARABIC_LETTERS_REGEX.replace(text) { m ->
            m.groupValues[1] + m.groupValues[2].replace(Regex("""\s+"""), "")
        }

        // 2. Normalize broken mid-word teh-marbuta spelling ("مدرسةنا" -> "مدرستنا")
        text = MID_WORD_TEH_MARBUTA_REGEX.replace(text) { m ->
            "${m.groupValues[1]}ت${m.groupValues[2]}"
        }

        // 3. Fix inverted degree adverb calque ("أنت جداً متعب" -> "أنت متعب جداً")
        text = INVERTED_ADVERB_WITH_PRONOUN.replace(text) { m ->
            "${m.groupValues[1]}${m.groupValues[2]} ${m.groupValues[3]} جداً"
        }
        text = INVERTED_ADVERB_HEAD.replace(text) { m ->
            "${m.groupValues[2]} جداً"
        }

        // 4. Fix "too <adj> to run" literal calque ("... إلى تشغيل" -> "... ولا تستطيع الركض")
        if ((srcLower.contains(" run") || srcLower.contains("to run")) &&
            !srcLower.contains("script") &&
            !srcLower.contains("command")
        ) {
            text = text
                .replace("إلى تشغيل", "ولا تستطيع الركض")
                .replace("للتشغيل", "ولا تستطيع الركض")
                .replace("إلى ركض", "ولا تستطيع الركض")
        }

        // 5. Fix contextually misfired "Press <key>" -> "صحافة"
        if (srcLower.contains("press ")) {
            text = text
                .replace(Regex("""^(?:ال)?صحافة\s+"""), "اضغط ")
                .replace(" اضغط على ", " اضغط ")
        }

        // 6. Disambiguate firearm "magazine" post-MT ("مجلة" -> "مخزن ذخيرة")
        if (srcLower.contains("magazine") &&
            (pathLower.contains("weapon") || pathLower.contains("gun") || pathLower.contains("ammo") ||
                srcLower.contains("ammo") || srcLower.contains("bullet") || srcLower.contains("reload") || srcLower.contains("gun"))
        ) {
            text = text.replace("المجلة", "مخزن الذخيرة").replace("مجلة", "مخزن ذخيرة")
        }

        // 7. Unify robotic calques for core survival UI terms post-MT
        if (srcLower.contains("inventory")) {
            text = text
                .replace("قائمة الجرد", "المخزون")
                .replace("الجرد", "المخزون")
        }
        if (srcLower.contains("take ") && srcLower.contains(" from ")) {
            text = text
                .replace("خذ العناصر من", "أخرج الأغراض من")
                .replace("أخذ العناصر من", "أخرج الأغراض من")
                .replace("خذ الأشياء من", "أخرج الأغراض من")
        }

        // 8. Context & UI role disambiguation for concise UI / Fusha style
        val isShortUi = roleUpper in setOf("BUTTON", "MENU", "TITLE") || srcLower.split(' ').size <= 3
        if ((styleMode == ArabicStyleMode.FUSHA_CONCISE_UI || styleMode == ArabicStyleMode.FUSHA_CLEAR) && isShortUi) {
            text = text
                .replace(Regex("""^مفتوح$"""), if (roleUpper == "BUTTON" || srcLower == "open") "فتح" else "مفتوح")
                .replace("انقر هنا للقيام بـ ", "")
                .replace("اضغط على زر ", "اضغط ")
                .replace("قم بفتح ", "افتح ")
                .replace("القيام بـ ", "")
        }

        // 9. Enforce Fusha defaults (normalize stray casual particles unless optional colloquial requested)
        if (styleMode != ArabicStyleMode.COLLOQUIAL_OPTIONAL) {
            text = text
                .replace(Regex("""\bعشان\b"""), "من أجل")
                .replace(Regex("""\bمش\s+"""), "غير ")
                .replace(Regex("""\bلازم\b"""), "يجب")
        }

        // 10. Punctuation & whitespace cleanup
        text = text
            .replace(REPEATED_PUNCT_REGEX) { it.groupValues[1] }
            .replace(SPACE_BEFORE_PUNCT_REGEX, "$1")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        val restored = PlaceholderProtector.restoreMarkers(text, markers)
        return if (PlaceholderProtector.verify(sourceText, restored).isValid) {
            restored
        } else {
            rawArabic
        }
    }
}
