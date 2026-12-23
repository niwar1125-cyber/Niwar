package com.example.core.arabic

import java.io.File
import java.nio.charset.StandardCharsets

data class ArabicFontCheckResult(
    val fontFilesScanned: Int,
    val fontsSupportingArabic: List<String>,
    val fontsMissingArabic: List<String>,
    val note: String
)

data class ArabicEntryDiagnostic(
    val entryId: Long,
    val filePath: String,
    val issueTitle: String,
    val detail: String,
    val sampleBefore: String,
    val sampleShaped: String
)

data class ArabicGameAuditReport(
    val totalArabicEntries: Int,
    val mixedBiDiCount: Int,
    val numericMixedCount: Int,
    val preShapedCount: Int,
    val unshapedRawCount: Int,
    val reversedHazardCount: Int,
    val fontCheck: ArabicFontCheckResult,
    val diagnostics: List<ArabicEntryDiagnostic>
)

/**
 * Project Zomboid Arabic support engine:
 * - Full Contextual Arabic Reshaper (Isolated / Initial / Medial / Final + Lam-Alef ligatures)
 * - Safe BiDi visual ordering for LTR bitmap font renderers while keeping numbers, English, and PZ tags intact
 * - Mod font coverage scanner (.fnt) and BiDi hazard detector
 */
object ArabicPzShaper {

    private data class LetterForms(
        val isolated: Char,
        val finalForm: Char,
        val initial: Char?,
        val medial: Char?
    )

    private val FORMS: Map<Char, LetterForms> = mapOf(
        '\u0621' to LetterForms('\uFE80', '\uFE80', null, null),          // ء
        '\u0622' to LetterForms('\uFE81', '\uFE82', null, null),          // آ
        '\u0623' to LetterForms('\uFE83', '\uFE84', null, null),          // أ
        '\u0624' to LetterForms('\uFE85', '\uFE86', null, null),          // ؤ
        '\u0625' to LetterForms('\uFE87', '\uFE88', null, null),          // إ
        '\u0626' to LetterForms('\uFE89', '\uFE8A', '\uFE8B', '\uFE8C'),  // ئ
        '\u0627' to LetterForms('\uFE8D', '\uFE8E', null, null),          // ا
        '\u0628' to LetterForms('\uFE8F', '\uFE90', '\uFE91', '\uFE92'),  // ب
        '\u0629' to LetterForms('\uFE93', '\uFE94', null, null),          // ة
        '\u062A' to LetterForms('\uFE95', '\uFE96', '\uFE97', '\uFE98'),  // ت
        '\u062B' to LetterForms('\uFE99', '\uFE9A', '\uFE9B', '\uFE9C'),  // ث
        '\u062C' to LetterForms('\uFE9D', '\uFE9E', '\uFE9F', '\uFEA0'),  // ج
        '\u062D' to LetterForms('\uFEA1', '\uFEA2', '\uFEA3', '\uFEA4'),  // ح
        '\u062E' to LetterForms('\uFEA5', '\uFEA6', '\uFEA7', '\uFEA8'),  // خ
        '\u062F' to LetterForms('\uFEA9', '\uFEAA', null, null),          // د
        '\u0630' to LetterForms('\uFEAB', '\uFEAC', null, null),          // ذ
        '\u0631' to LetterForms('\uFEAD', '\uFEAE', null, null),          // ر
        '\u0632' to LetterForms('\uFEAF', '\uFEB0', null, null),          // ز
        '\u0633' to LetterForms('\uFEB1', '\uFEB2', '\uFEB3', '\uFEB4'),  // س
        '\u0634' to LetterForms('\uFEB5', '\uFEB6', '\uFEB7', '\uFEB8'),  // ش
        '\u0635' to LetterForms('\uFEB9', '\uFEBA', '\uFEBB', '\uFEBC'),  // ص
        '\u0636' to LetterForms('\uFEBD', '\uFEBE', '\uFEBF', '\uFEC0'),  // ض
        '\u0637' to LetterForms('\uFEC1', '\uFEC2', '\uFEC3', '\uFEC4'),  // ط
        '\u0638' to LetterForms('\uFEC5', '\uFEC6', '\uFEC7', '\uFEC8'),  // ظ
        '\u0639' to LetterForms('\uFEC9', '\uFECA', '\uFECB', '\uFECC'),  // ع
        '\u063A' to LetterForms('\uFECD', '\uFECE', '\uFECF', '\uFED0'),  // غ
        '\u0640' to LetterForms('\u0640', '\u0640', '\u0640', '\u0640'),  // ـ Tatweel
        '\u0641' to LetterForms('\uFED1', '\uFED2', '\uFED3', '\uFED4'),  // ف
        '\u0642' to LetterForms('\uFED5', '\uFED6', '\uFED7', '\uFED8'),  // ق
        '\u0643' to LetterForms('\uFED9', '\uFEDA', '\uFEDB', '\uFEDC'),  // ك
        '\u0644' to LetterForms('\uFEDD', '\uFEDE', '\uFEDF', '\uFEE0'),  // ل
        '\u0645' to LetterForms('\uFEE1', '\uFEE2', '\uFEE3', '\uFEE4'),  // م
        '\u0646' to LetterForms('\uFEE5', '\uFEE6', '\uFEE7', '\uFEE8'),  // ن
        '\u0647' to LetterForms('\uFEE9', '\uFEEA', '\uFEEB', '\uFEEC'),  // ه
        '\u0648' to LetterForms('\uFEED', '\uFEEE', null, null),          // و
        '\u0649' to LetterForms('\uFEEF', '\uFEF0', null, null),          // ى
        '\u064A' to LetterForms('\uFEF1', '\uFEF2', '\uFEF3', '\uFEF4'),  // ي
        // Extended Persian/Urdu letters occasionally appearing in user mods
        '\u067E' to LetterForms('\uFB56', '\uFB57', '\uFB58', '\uFB59'),  // پ
        '\u0686' to LetterForms('\uFB7A', '\uFB7B', '\uFB7C', '\uFB7D'),  // چ
        '\u0698' to LetterForms('\uFB8A', '\uFB8B', null, null),          // ژ
        '\u06AF' to LetterForms('\uFB92', '\uFB93', '\uFB94', '\uFB95'),  // گ
        '\u06CC' to LetterForms('\uFBFC', '\uFBFD', '\uFBFE', '\uFBFF')   // ی
    )

    private val LAM_ALEF_ISOLATED = mapOf(
        '\u0622' to '\uFEF5', // لآ
        '\u0623' to '\uFEF7', // لأ
        '\u0625' to '\uFEF9', // لإ
        '\u0627' to '\uFEFB'  // لا
    )

    private val LAM_ALEF_FINAL = mapOf(
        '\u0622' to '\uFEF6',
        '\u0623' to '\uFEF8',
        '\u0625' to '\uFEFA',
        '\u0627' to '\uFEFC'
    )

    private val PROTECTED_TOKEN_REGEX = Regex(
        """%(?:\d+\$)?[+#0\- ]*(?:\d+|\*)?(?:\.(?:\d+|\*))?[sdifouxXcFeEgGaA]|\\[nrt]|\\u[0-9a-fA-F]{4}|\\x[0-9a-fA-F]{2}|\{\d+\}|\{[A-Za-z_][\w.\-]*\}|</?[A-Za-z_][A-Za-z0-9_=:.,#\-]*>"""
    )

    private val RAW_ARABIC_LETTER_REGEX = Regex("""[\u0621-\u064A\u067E\u0686\u0698\u06AF\u06CC]""")
    private val PRESENTATION_ARABIC_REGEX = Regex("""[\uFE70-\uFEFF\uFB50-\uFDFF]""")
    private val LATIN_REGEX = Regex("""[A-Za-z]""")
    private val DIGIT_REGEX = Regex("""[0-9\u0660-\u0669]""")
    private val BIDI_CONTROL_REGEX = Regex("""[\u061C\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD\uFFFD]""")
    private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2000-\u200A\u202F\u205F]""")

    private val PRESENTATION_TO_STANDARD: Map<Char, String> = buildMap {
        for ((std, forms) in FORMS) {
            val s = std.toString()
            put(forms.isolated, s)
            put(forms.finalForm, s)
            forms.initial?.let { put(it, s) }
            forms.medial?.let { put(it, s) }
        }
        for ((alef, lig) in LAM_ALEF_ISOLATED) put(lig, "\u0644$alef")
        for ((alef, lig) in LAM_ALEF_FINAL) put(lig, "\u0644$alef")
        // Common Arabic Presentation Forms-B diacritics and Forms-A ligatures
        put('\uFE70', "\u064B")
        put('\uFE71', "\u0640\u064B")
        put('\uFE72', "\u064C")
        put('\uFE74', "\u064D")
        put('\uFE76', "\u064E")
        put('\uFE77', "\u0640\u064E")
        put('\uFE78', "\u064F")
        put('\uFE79', "\u0640\u064F")
        put('\uFE7A', "\u0650")
        put('\uFE7B', "\u0640\u0650")
        put('\uFE7C', "\u0651")
        put('\uFE7D', "\u0640\u0651")
        put('\uFE7E', "\u0652")
        put('\uFE7F', "\u0640\u0652")
        put('\uFDF2', "الله")
    }

    /**
     * Converts any pre-shaped Arabic Presentation Forms-B (U+FE70..U+FEFC) back into
     * standard logical Unicode Arabic (U+0621..U+064A), strips hidden BiDi/zero-width control characters
     * (including U+061C ALM), and normalizes exotic Unicode spaces to standard ASCII spaces.
     * Essential for Zomdroid & PZ Build 41/42 Arabic font mods which render missing glyphs as '????'.
     */
    fun unshapeToStandardArabic(input: String): String {
        if (input.isEmpty()) return input
        if (!PRESENTATION_ARABIC_REGEX.containsMatchIn(input) &&
            !BIDI_CONTROL_REGEX.containsMatchIn(input) &&
            !UNICODE_SPACE_REGEX.containsMatchIn(input)
        ) {
            return input
        }
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch == '\u061C' ||
                ch in '\u200B'..'\u200F' ||
                ch in '\u202A'..'\u202E' ||
                ch in '\u2060'..'\u206F' ||
                ch == '\uFEFF' ||
                ch == '\u00AD' ||
                ch == '\uFFFD'
            ) {
                continue
            }
            if (ch == '\u00A0' || ch in '\u2000'..'\u200A' || ch == '\u202F' || ch == '\u205F') {
                sb.append(' ')
                continue
            }
            val mapped = PRESENTATION_TO_STANDARD[ch]
            if (mapped != null) sb.append(mapped) else sb.append(ch)
        }
        return sb.toString()
    }

    private fun isTashkeel(c: Char): Boolean =
        c in '\u064B'..'\u065F' || c == '\u0670' || c in '\u06D6'..'\u06ED'

    private fun isArabicLetter(c: Char): Boolean = FORMS.containsKey(c)

    private fun connectsLeft(c: Char): Boolean = FORMS[c]?.initial != null

    /**
     * Shapes Arabic letters into Unicode Presentation Forms-B with Lam-Alef ligatures
     * while preserving placeholders, tags, Latin text, digits, and line breaks untouched.
     */
    fun shapeArabicLetters(input: String): String {
        if (input.isEmpty() || !RAW_ARABIC_LETTER_REGEX.containsMatchIn(input)) return input
        val sb = StringBuilder(input.length)
        var cursor = 0
        for (m in PROTECTED_TOKEN_REGEX.findAll(input)) {
            if (m.range.first > cursor) {
                sb.append(shapeRawSegment(input.substring(cursor, m.range.first)))
            }
            sb.append(m.value)
            cursor = m.range.last + 1
        }
        if (cursor < input.length) {
            sb.append(shapeRawSegment(input.substring(cursor)))
        }
        return sb.toString()
    }

    private fun shapeRawSegment(segment: String): String {
        if (segment.isEmpty()) return segment
        val out = StringBuilder(segment.length)
        val n = segment.length
        var i = 0
        while (i < n) {
            val c = segment[i]
            if (!isArabicLetter(c)) {
                out.append(c)
                i++
                continue
            }

            // Find previous base Arabic letter (skipping diacritics)
            var prevIdx = i - 1
            while (prevIdx >= 0 && isTashkeel(segment[prevIdx])) prevIdx--
            val prevConnects = prevIdx >= 0 && isArabicLetter(segment[prevIdx]) && connectsLeft(segment[prevIdx])

            // Check Lam + optional diacritics + Alef ligature
            if (c == '\u0644') {
                var nextIdx = i + 1
                val intermediateDiacritics = StringBuilder()
                while (nextIdx < n && isTashkeel(segment[nextIdx])) {
                    intermediateDiacritics.append(segment[nextIdx])
                    nextIdx++
                }
                if (nextIdx < n && LAM_ALEF_ISOLATED.containsKey(segment[nextIdx])) {
                    val alef = segment[nextIdx]
                    val ligature = if (prevConnects) LAM_ALEF_FINAL[alef] else LAM_ALEF_ISOLATED[alef]
                    if (ligature != null) {
                        out.append(ligature)
                        out.append(intermediateDiacritics)
                        i = nextIdx + 1
                        continue
                    }
                }
            }

            // Find next base Arabic letter (skipping diacritics)
            var nextIdx = i + 1
            while (nextIdx < n && isTashkeel(segment[nextIdx])) nextIdx++
            val nextIsArabic = nextIdx < n && isArabicLetter(segment[nextIdx])

            val forms = FORMS[c]!!
            val shapedChar = when {
                prevConnects && nextIsArabic && forms.medial != null -> forms.medial
                prevConnects -> forms.finalForm
                nextIsArabic && forms.initial != null -> forms.initial
                else -> forms.isolated
            }
            out.append(shapedChar)
            i++
        }
        return out.toString()
    }

    /**
     * Prepares an Arabic string for Project Zomboid:
     * 1. Contextually reshapes Arabic letters (and Lam-Alef ligatures).
     * 2. Optionally applies visual RTL ordering per line for LTR-only bitmap renderers while keeping
     *    numbers, English words, placeholders (%1$s, {0}), and PZ tags (<RGB:...>) un-reversed.
     */
    fun prepareForProjectZomboid(text: String, visualRtlForLtrRenderer: Boolean = true): String {
        if (text.isBlank()) return text
        if (!RAW_ARABIC_LETTER_REGEX.containsMatchIn(text) && !PRESENTATION_ARABIC_REGEX.containsMatchIn(text)) {
            return text
        }
        val lines = text.split("\n")
        return lines.joinToString("\n") { line ->
            val hadCr = line.endsWith("\r")
            val cleanLine = if (hadCr) line.dropLast(1) else line
            val shaped = shapeArabicLetters(cleanLine)
            val reordered = if (visualRtlForLtrRenderer) reorderLineVisuallyForLtr(shaped) else shaped
            if (hadCr) "$reordered\r" else reordered
        }
    }

    private enum class RunKind { RTL, LTR, NEUTRAL }

    private fun reorderLineVisuallyForLtr(line: String): String {
        if (line.isEmpty()) return line
        val hasRtl = line.any { isRtlChar(it) }
        if (!hasRtl) return line

        // Tokenize line into atomic runs: protected tokens, LTR words/numbers, RTL runs, and neutrals
        val tokens = mutableListOf<Pair<RunKind, String>>()
        val protectedRanges = PROTECTED_TOKEN_REGEX.findAll(line).map { it.range }.toList()
        var i = 0
        while (i < line.length) {
            val prot = protectedRanges.firstOrNull { i in it }
            if (prot != null) {
                tokens.add(RunKind.LTR to line.substring(prot.first, prot.last + 1))
                i = prot.last + 1
                continue
            }
            val c = line[i]
            when {
                isRtlChar(c) -> {
                    val start = i
                    i++
                    while (i < line.length && protectedRanges.none { i in it } &&
                        (isRtlChar(line[i]) || isTashkeel(line[i]))
                    ) {
                        i++
                    }
                    // Visual LTR ordering of an RTL character cluster reverses base characters while attaching diacritics before/after safely
                    val rawRtl = line.substring(start, i)
                    tokens.add(RunKind.RTL to reverseRtlClusterSafe(rawRtl))
                }
                isLtrOrDigit(c) -> {
                    val start = i
                    i++
                    while (i < line.length && protectedRanges.none { i in it }) {
                        val next = line[i]
                        if (isLtrOrDigit(next)) {
                            i++
                        } else if ((next == '.' || next == ',' || next == ':' || next == '-') &&
                            i + 1 < line.length && isLtrOrDigit(line[i + 1])
                        ) {
                            i++
                        } else {
                            break
                        }
                    }
                    tokens.add(RunKind.LTR to line.substring(start, i))
                }
                else -> {
                    val start = i
                    i++
                    while (i < line.length && protectedRanges.none { i in it } &&
                        !isRtlChar(line[i]) && !isLtrOrDigit(line[i])
                    ) {
                        i++
                    }
                    val rawNeutral = line.substring(start, i)
                    tokens.add(RunKind.NEUTRAL to mirrorBracketsForRtl(rawNeutral.reversed()))
                }
            }
        }

        // Visual LTR output reverses overall RTL paragraph run order, preserving internal LTR runs left-to-right!
        val out = StringBuilder(line.length)
        for (idx in tokens.indices.reversed()) {
            out.append(tokens[idx].second)
        }
        return out.toString()
    }

    private fun reverseRtlClusterSafe(rtlText: String): String {
        val clusters = mutableListOf<String>()
        var i = 0
        while (i < rtlText.length) {
            val start = i++
            while (i < rtlText.length && isTashkeel(rtlText[i])) i++
            clusters.add(rtlText.substring(start, i))
        }
        return clusters.reversed().joinToString("")
    }

    private fun mirrorBracketsForRtl(s: String): String = buildString(s.length) {
        for (ch in s) {
            append(
                when (ch) {
                    '(' -> ')'
                    ')' -> '('
                    '[' -> ']'
                    ']' -> '['
                    '{' -> '}'
                    '}' -> '{'
                    '<' -> '>'
                    '>' -> '<'
                    else -> ch
                }
            )
        }
    }

    private fun isRtlChar(c: Char): Boolean =
        c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' ||
            c in '\u08A0'..'\u08FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF'

    private fun isLtrOrDigit(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /**
     * Scans mod font files (.fnt) and translated entries to diagnose Arabic display compatibility inside Project Zomboid.
     */
    fun inspectArabicGameSupport(
        workspaceDir: File,
        relativePaths: List<String>,
        entries: List<Triple<Long, String, String>> // (id, filePath, translatedText)
    ): ArabicGameAuditReport {
        val fontFiles = relativePaths.filter {
            val low = it.lowercase()
            low.endsWith(".fnt") || (low.contains("font") && (low.endsWith(".ttf") || low.endsWith(".otf")))
        }
        val supportedFonts = mutableListOf<String>()
        val missingFonts = mutableListOf<String>()
        val charIdRegex = Regex("""\bchar\s+id=(\d+)""")

        for (rel in fontFiles) {
            val f = File(workspaceDir, rel)
            if (!f.exists()) continue
            if (rel.endsWith(".fnt", ignoreCase = true)) {
                val text = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull().orEmpty()
                val hasArabicCodepoint = charIdRegex.findAll(text).any { m ->
                    val cp = m.groupValues[1].toIntOrNull() ?: 0
                    cp in 0x0600..0x06FF || cp in 0xFE70..0xFEFC
                }
                if (hasArabicCodepoint) supportedFonts.add(rel) else missingFonts.add(rel)
            } else {
                // Bundled TTF/OTF cannot be inspected without a font parser; flag gently if no Arabic .fnt found
                missingFonts.add("$rel (تحقق من دعم الحروف العربية)")
            }
        }

        val fontNote = when {
            fontFiles.isEmpty() ->
                "لم يضمّن المود ملفات خطوط خاصة (.fnt/.ttf)؛ سيعتمد على خط لعبة Project Zomboid النشط في الجهاز (تأكد من تفعيل مود خط عربي في اللعبة)."
            missingFonts.isEmpty() ->
                "جميع ملفات الخطوط المضمنة في المود (${supportedFonts.size}) تحتوي محارف عربية."
            else ->
                "تم رصد ${missingFonts.size} ملف خط ضمن المود قد لا يدعم المحارف العربية أو يحتاج التحقق داخل اللعبة."
        }

        var arabicCount = 0
        var mixedBiDi = 0
        var numericMixed = 0
        var preShaped = 0
        var unshapedRaw = 0
        var reversedHazard = 0
        val diagnostics = mutableListOf<ArabicEntryDiagnostic>()

        for ((id, path, dst) in entries) {
            if (dst.isBlank()) continue
            val hasRawArabic = RAW_ARABIC_LETTER_REGEX.containsMatchIn(dst)
            val hasPresArabic = PRESENTATION_ARABIC_REGEX.containsMatchIn(dst)
            if (!hasRawArabic && !hasPresArabic) continue

            arabicCount++
            if (hasPresArabic) preShaped++ else unshapedRaw++

            val hasLatin = LATIN_REGEX.containsMatchIn(dst.replace(PROTECTED_TOKEN_REGEX, ""))
            val hasDigits = DIGIT_REGEX.containsMatchIn(dst.replace(PROTECTED_TOKEN_REGEX, ""))
            if (hasLatin) mixedBiDi++
            if (hasDigits) numericMixed++

            val hasBidiCtrl = BIDI_CONTROL_REGEX.containsMatchIn(dst)
            val endsWithOpenParen = dst.trim().endsWith("(") || dst.trim().startsWith(")")
            val unshapedExample = prepareForProjectZomboid(dst, visualRtlForLtrRenderer = true)

            if (hasPresArabic && diagnostics.size < 25) {
                reversedHazard++
                diagnostics.add(
                    ArabicEntryDiagnostic(
                        entryId = id,
                        filePath = path,
                        issueTitle = "حروف مشكّلة (Presentation Forms) قد تظهر كـ ????",
                        detail = "خطوط Zomdroid و PZ الحديثة تتوقع حروف عربية قياسية UTF-8؛ أبقِ خيار تشكيل الحروف معطلاً عند التصدير.",
                        sampleBefore = dst,
                        sampleShaped = unshapeToStandardArabic(dst)
                    )
                )
            } else if (hasBidiCtrl || endsWithOpenParen) {
                reversedHazard++
                diagnostics.add(
                    ArabicEntryDiagnostic(
                        entryId = id,
                        filePath = path,
                        issueTitle = "احتمال انقلاب اتجاه أو علامات ترقيم",
                        detail = if (hasBidiCtrl) {
                            "يحتوي محارف تحكم BiDi خفية قد تسبب رموزاً غريبة في خط Project Zomboid."
                        } else {
                            "أقواس معكوسة عند طرف النص قد تظهر بالمقلوب داخل اللعبة."
                        },
                        sampleBefore = dst,
                        sampleShaped = unshapedExample
                    )
                )
            } else if ((hasLatin || hasDigits) && diagnostics.size < 25) {
                diagnostics.add(
                    ArabicEntryDiagnostic(
                        entryId = id,
                        filePath = path,
                        issueTitle = "نص ثنائي الاتجاه (عربي + إنجليزي/أرقام)",
                        detail = "يفضّل تحويل نصوص .lua إلى Translate/AR عبر getText() وتصدير UTF-8 قياسي بدون تشكيل يدوي.",
                        sampleBefore = dst,
                        sampleShaped = unshapedExample
                    )
                )
            }
        }

        return ArabicGameAuditReport(
            totalArabicEntries = arabicCount,
            mixedBiDiCount = mixedBiDi,
            numericMixedCount = numericMixed,
            preShapedCount = preShaped,
            unshapedRawCount = unshapedRaw,
            reversedHazardCount = reversedHazard,
            fontCheck = ArabicFontCheckResult(
                fontFilesScanned = fontFiles.size,
                fontsSupportingArabic = supportedFonts,
                fontsMissingArabic = missingFonts,
                note = fontNote
            ),
            diagnostics = diagnostics
        )
    }
}
