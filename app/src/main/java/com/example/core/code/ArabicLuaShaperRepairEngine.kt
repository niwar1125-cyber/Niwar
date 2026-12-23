package com.example.core.code

import com.example.core.parsers.LuaParser

data class ArabicLuaShaperInspection(
    val isArabicShaperScript: Boolean,
    val findings: List<String>,
    val firstBugLine: Int,
    val autoFixable: Boolean
)

data class ArabicLuaShaperRepairResult(
    val fixed: Boolean,
    val beforeContent: String,
    val afterContent: String,
    val summaryAr: String,
    val appliedFixes: List<String> = emptyList(),
    val errorAr: String? = null
)

/**
 * Surgical analyzer and repair engine for Project Zomboid Arabic Lua shaper scripts (e.g., ALifeArabic.lua).
 *
 * Enforces standard Arabic joining rules:
 * Non-left-connecting letters (ا, أ, إ, آ, د, ذ, ر, ز, و, ة, ى, ء, ؤ) must NEVER connect
 * to the following letter (initial/medial must be nil; connectsLeft/dualJoin must be false;
 * nonConnectingAfter/rightOnly sets must include all of them).
 *
 * Preserves all unrelated Lua functions, require() calls, comments, and number/symbol handling.
 */
object ArabicLuaShaperRepairEngine {

    private data class NonLeftCharSpec(
        val ch: Char,
        val hex4: String,
        val decimal: Int,
        val isolatedHex: Int,
        val finalHex: Int
    )

    private val NON_LEFT_CONNECTING_SPECS = listOf(
        NonLeftCharSpec('\u0621', "0621", 0x0621, 0xFE80, 0xFE80), // ء
        NonLeftCharSpec('\u0622', "0622", 0x0622, 0xFE81, 0xFE82), // آ
        NonLeftCharSpec('\u0623', "0623", 0x0623, 0xFE83, 0xFE84), // أ
        NonLeftCharSpec('\u0624', "0624", 0x0624, 0xFE85, 0xFE86), // ؤ
        NonLeftCharSpec('\u0625', "0625", 0x0625, 0xFE87, 0xFE88), // إ
        NonLeftCharSpec('\u0627', "0627", 0x0627, 0xFE8D, 0xFE8E), // ا
        NonLeftCharSpec('\u0629', "0629", 0x0629, 0xFE93, 0xFE94), // ة
        NonLeftCharSpec('\u062F', "062F", 0x062F, 0xFEA9, 0xFEAA), // د
        NonLeftCharSpec('\u0630', "0630", 0x0630, 0xFEAB, 0xFEAC), // ذ
        NonLeftCharSpec('\u0631', "0631", 0x0631, 0xFEAD, 0xFEAE), // ر
        NonLeftCharSpec('\u0632', "0632", 0x0632, 0xFEAF, 0xFEB0), // ز
        NonLeftCharSpec('\u0648', "0648", 0x0648, 0xFEED, 0xFEEE), // و
        NonLeftCharSpec('\u0649', "0649", 0x0649, 0xFEEF, 0xFEF0)  // ى
    )

    // Core 12 letters universally present in Arabic PZ text shaping sets (plus Hamza ء when already present or needed)
    private val CORE_NON_LEFT_CHARS = listOf(
        '\u0627', '\u0623', '\u0625', '\u0622',
        '\u062F', '\u0630', '\u0631', '\u0632',
        '\u0648', '\u0629', '\u0649', '\u0621', '\u0624'
    )

    private val NON_LEFT_BY_CHAR = NON_LEFT_CONNECTING_SPECS.associateBy { it.ch }
    private val NON_LEFT_BY_DEC = NON_LEFT_CONNECTING_SPECS.associateBy { it.decimal }
    private val NON_LEFT_BY_HEX = NON_LEFT_CONNECTING_SPECS.associateBy { it.hex4.lowercase() }

    private val SHAPER_KEYWORD_REGEX = Regex(
        """(?i)(?:arabic|shape|shaper|medial|initial|non_?connect|right_?only|connects?_?left|dual_?join|lam_?alef|presentation|fe8|fea|feb|fec|fed|fee|fef)"""
    )
    private val LUA_FUNCTION_DECL = Regex("""\bfunction\b""")
    private val LUA_REQUIRE_CALL = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")

    private val TABLE_DECL_START = Regex(
        """(?:local\s+)?([A-Za-z_][A-Za-z0-9_.]*)\s*=\s*\{"""
    )

    private val NON_CONNECT_SET_NAME = Regex(
        """(?i)(?:non_?connect|no_?connect|right_?only|breaks?_?(?:after|join)|isolated_?after|no_?left_?join|disconnect|stop_?join)"""
    )
    private val CONNECTS_LEFT_SET_NAME = Regex(
        """(?i)(?:connects?_?left|left_?(?:connect|join)|dual_?join|join_?(?:next|left)|can_?(?:connect|join)_?after)"""
    )

    private val GLYPH_ENTRY_KEY_REGEX = Regex(
        """\[\s*(?:"([^"\\]+)"|'([^'\\]+)'|(0x[0-9A-Fa-f]+)|(\d+))\s*\]\s*=\s*\{"""
    )

    private val NAMED_LEFT_FIELD_REGEX = Regex(
        """\b(init|initial|med|medial)\s*=\s*([^,\}\r\n]*?\S)([ \t]*)(?=[,\}\r\n]|$)"""
    )
    private val NAMED_JOIN_BOOL_REGEX = Regex(
        """\b(connects?Left|connects?_?left|leftJoin|left_?join|canConnectAfter|can_?connect_?after|dualJoin|dual_?join)\s*=\s*true\b""",
        RegexOption.IGNORE_CASE
    )
    private val NAMED_RIGHT_ONLY_FALSE_REGEX = Regex(
        """\b(rightOnly|right_?only|nonConnecting|non_?connecting)\s*=\s*false\b""",
        RegexOption.IGNORE_CASE
    )

    fun isArabicShaperFile(filePath: String, content: String): Boolean {
        val name = filePath.substringAfterLast('/')
        if (name.contains("arabic", ignoreCase = true) || name.equals("ALifeArabic.lua", ignoreCase = true)) {
            return content.contains('{')
        }
        val hasArabicCodeOrChars = content.any { it in '\u0621'..'\u064A' || it in '\uFE70'..'\uFEFC' } ||
            Regex("""(?i)0x062[1-9a-f]|0xfe[89a-f][0-9a-f]|1575|1583|1608""").containsMatchIn(content)
        return hasArabicCodeOrChars && SHAPER_KEYWORD_REGEX.containsMatchIn(content)
    }

    fun inspectLuaArabicShaper(filePath: String, content: String): ArabicLuaShaperInspection {
        if (!isArabicShaperFile(filePath, content)) {
            return ArabicLuaShaperInspection(
                isArabicShaperScript = false,
                findings = emptyList(),
                firstBugLine = 1,
                autoFixable = false
            )
        }
        val dryRun = repairLuaArabicShaper(filePath, content)
        if (!dryRun.fixed || dryRun.appliedFixes.isEmpty()) {
            return ArabicLuaShaperInspection(
                isArabicShaperScript = true,
                findings = emptyList(),
                firstBugLine = 1,
                autoFixable = false
            )
        }
        val firstLine = findFirstDiffLine(content, dryRun.afterContent)
        return ArabicLuaShaperInspection(
            isArabicShaperScript = true,
            findings = dryRun.appliedFixes,
            firstBugLine = firstLine,
            autoFixable = true
        )
    }

    fun repairLuaArabicShaper(filePath: String, rawContent: String): ArabicLuaShaperRepairResult {
        if (rawContent.isBlank()) {
            return ArabicLuaShaperRepairResult(
                fixed = false,
                beforeContent = rawContent,
                afterContent = rawContent,
                summaryAr = "الملف فارغ ولا يحتوي جداول تشكيل."
            )
        }
        if (LuaParser.validateSyntax(rawContent).isFailure) {
            return ArabicLuaShaperRepairResult(
                fixed = false,
                beforeContent = rawContent,
                afterContent = rawContent,
                summaryAr = "يتضمن $filePath خطأ صياغة Lua يمنع تعديل جداول التشكيل بأمان.",
                errorAr = "خطأ صياغة Lua في $filePath"
            )
        }

        val edits = mutableListOf<SurgicalEdit>()
        val appliedFixes = mutableListOf<String>()

        // 1. Inspect glyph/form table entries for non-left-connecting Arabic letters
        val glyphMatches = GLYPH_ENTRY_KEY_REGEX.findAll(rawContent).toList()
        for (m in glyphMatches) {
            val spec = resolveNonLeftSpec(
                dq = m.groupValues[1],
                sq = m.groupValues[2],
                hexRaw = m.groupValues[3],
                decRaw = m.groupValues[4]
            ) ?: continue

            val openBrace = m.value.lastIndexOf('{') + m.range.first
            val closeBrace = findMatchingBrace(rawContent, openBrace)
            if (closeBrace <= openBrace) continue

            val innerStart = openBrace + 1
            val innerEnd = closeBrace
            val body = rawContent.substring(innerStart, innerEnd)
            val patchedBody = patchGlyphEntryBody(spec, body, appliedFixes)
            if (patchedBody != null && patchedBody != body) {
                edits.add(SurgicalEdit(innerStart, innerEnd, patchedBody))
            }
        }

        // 2. Inspect boolean lookup tables (nonConnecting/rightOnly missing letters OR connectsLeft wrongly true)
        val tableMatches = TABLE_DECL_START.findAll(rawContent).toList()
        for (tm in tableMatches) {
            val tableName = tm.groupValues[1]
            val openBrace = tm.value.lastIndexOf('{') + tm.range.first
            val closeBrace = findMatchingBrace(rawContent, openBrace)
            if (closeBrace <= openBrace) continue

            val innerStart = openBrace + 1
            val innerEnd = closeBrace
            val body = rawContent.substring(innerStart, innerEnd)
            // Avoid double-patching if an edit already overlaps inside this span
            if (edits.any { it.start >= openBrace && it.end <= closeBrace }) continue

            when {
                NON_CONNECT_SET_NAME.containsMatchIn(tableName) -> {
                    val fixedSet = patchNonConnectingLookupSet(tableName, body, appliedFixes)
                    if (fixedSet != null && fixedSet != body) {
                        edits.add(SurgicalEdit(innerStart, innerEnd, fixedSet))
                    }
                }
                CONNECTS_LEFT_SET_NAME.containsMatchIn(tableName) -> {
                    val fixedConnect = patchConnectsLeftLookupSet(tableName, body, appliedFixes)
                    if (fixedConnect != null && fixedConnect != body) {
                        edits.add(SurgicalEdit(innerStart, innerEnd, fixedConnect))
                    }
                }
            }
        }

        if (edits.isEmpty()) {
            return ArabicLuaShaperRepairResult(
                fixed = false,
                beforeContent = rawContent,
                afterContent = rawContent,
                summaryAr = "لا توجد أخطاء وصل حروف غير متصلة يساراً في $filePath."
            )
        }

        // Apply non-overlapping edits from end to start so offsets stay exact
        val nonOverlapping = edits.sortedByDescending { it.start }
            .fold(mutableListOf<SurgicalEdit>()) { acc, e ->
                if (acc.none { existing -> !(e.end <= existing.start || e.start >= existing.end) }) {
                    acc.add(e)
                }
                acc
            }

        val sb = StringBuilder(rawContent)
        for (edit in nonOverlapping) {
            sb.replace(edit.start, edit.end, edit.replacement)
        }
        val candidate = sb.toString()

        // Strictly verify Lua syntax & function/require preservation
        val syntaxRes = LuaParser.validateSyntax(candidate)
        if (syntaxRes.isFailure) {
            return ArabicLuaShaperRepairResult(
                fixed = false,
                beforeContent = rawContent,
                afterContent = rawContent,
                summaryAr = "تراجع تلقائي عن تعديل $filePath لتجنب كسر صياغة Lua.",
                errorAr = syntaxRes.exceptionOrNull()?.message
            )
        }
        val origFuncs = LUA_FUNCTION_DECL.findAll(rawContent).count()
        val newFuncs = LUA_FUNCTION_DECL.findAll(candidate).count()
        val origReqs = LUA_REQUIRE_CALL.findAll(rawContent).map { it.groupValues[1] }.toList()
        val newReqs = LUA_REQUIRE_CALL.findAll(candidate).map { it.groupValues[1] }.toList()
        if (origFuncs != newFuncs || origReqs != newReqs) {
            return ArabicLuaShaperRepairResult(
                fixed = false,
                beforeContent = rawContent,
                afterContent = rawContent,
                summaryAr = "تراجع تلقائي عن تعديل $filePath لحماية الدوال أو استدعاءات require.",
                errorAr = "تغير عدد الدوال أو require"
            )
        }

        val summary = "تم إصلاح قواعد التشكيل في $filePath (${appliedFixes.size} تصحيحاً جراحياً لحروف مثل ا/أ/إ/آ/د/ذ/ر/ز/و/ة/ى/ء/ؤ) مع الحفاظ الكامل على الدوال والأرقام."
        return ArabicLuaShaperRepairResult(
            fixed = true,
            beforeContent = rawContent,
            afterContent = candidate,
            summaryAr = summary,
            appliedFixes = appliedFixes.distinct()
        )
    }

    private data class SurgicalEdit(val start: Int, val end: Int, val replacement: String)

    private fun resolveNonLeftSpec(
        dq: String,
        sq: String,
        hexRaw: String,
        decRaw: String
    ): NonLeftCharSpec? {
        val strKey = dq.ifEmpty { sq }
        if (strKey.isNotEmpty()) {
            if (strKey.length == 1) return NON_LEFT_BY_CHAR[strKey[0]]
            val uHex = Regex("""^\\u([0-9A-Fa-f]{4})$""").matchEntire(strKey)
            if (uHex != null) return NON_LEFT_BY_HEX[uHex.groupValues[1].lowercase()]
            val decStr = Regex("""^0x([0-9A-Fa-f]+)$""").matchEntire(strKey)
            if (decStr != null) {
                val cp = decStr.groupValues[1].toIntOrNull(16)
                if (cp != null) return NON_LEFT_BY_DEC[cp]
            }
            return null
        }
        if (hexRaw.isNotEmpty()) {
            val cp = hexRaw.removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: return null
            return NON_LEFT_BY_DEC[cp]
        }
        if (decRaw.isNotEmpty()) {
            val cp = decRaw.toIntOrNull() ?: return null
            return NON_LEFT_BY_DEC[cp]
        }
        return null
    }

    private fun patchGlyphEntryBody(
        spec: NonLeftCharSpec,
        body: String,
        fixesOut: MutableList<String>
    ): String? {
        var updated = body
        var changed = false

        // Case 1: Named keys (init/initial/med/medial) set to a non-nil glyph
        val namedMatches = NAMED_LEFT_FIELD_REGEX.findAll(updated).toList()
        if (namedMatches.isNotEmpty()) {
            val replaced = NAMED_LEFT_FIELD_REGEX.replace(updated) { m ->
                val key = m.groupValues[1]
                val rawVal = m.groupValues[2].trim()
                val trailingWs = m.groupValues[3]
                if (isLuaFalsyOrNil(rawVal)) {
                    m.value
                } else {
                    changed = true
                    "$key = nil$trailingWs"
                }
            }
            updated = replaced
        }

        // Case 2: Boolean flags like connectsLeft = true / rightOnly = false
        val joinBoolReplaced = NAMED_JOIN_BOOL_REGEX.replace(updated) { m ->
            changed = true
            "${m.groupValues[1]} = false"
        }
        if (joinBoolReplaced != updated) updated = joinBoolReplaced

        val rightOnlyReplaced = NAMED_RIGHT_ONLY_FALSE_REGEX.replace(updated) { m ->
            changed = true
            "${m.groupValues[1]} = true"
        }
        if (rightOnlyReplaced != updated) updated = rightOnlyReplaced

        // Case 3: Positional 4-element table { isolated, final, initial, medial }
        if (namedMatches.isEmpty() && !updated.contains('=')) {
            val elems = splitTopLevelLuaElements(updated)
            if (elems.size == 4) {
                val elem3 = elems[2].text.trim()
                val elem4 = elems[3].text.trim()
                val hasLeftJoinBug = !isLuaFalsyOrNil(elem3) || !isLuaFalsyOrNil(elem4)
                if (hasLeftJoinBug) {
                    val prefix3 = elems[2].text.takeWhile { it.isWhitespace() }
                    val suffix3 = elems[2].text.takeLastWhile { it.isWhitespace() }
                    val prefix4 = elems[3].text.takeWhile { it.isWhitespace() }
                    val suffix4 = elems[3].text.takeLastWhile { it.isWhitespace() }
                    updated = buildString {
                        append(elems[0].text)
                        append(',')
                        append(elems[1].text)
                        append(',')
                        append(prefix3).append("nil").append(suffix3)
                        append(',')
                        append(prefix4).append("nil").append(suffix4)
                    }
                    changed = true
                }
            }
        }

        if (changed) {
            fixesOut.add("تعطيل الوصل اليساري (initial/medial = nil) للحرف غير المتصل يساراً '${spec.ch}'")
            return updated
        }
        return null
    }

    private fun patchNonConnectingLookupSet(
        tableName: String,
        body: String,
        fixesOut: MutableList<String>
    ): String? {
        // Only patch if the table already looks like an Arabic character/codepoint set
        val presentChars = linkedSetOf<Char>()
        val charEntryRegex = Regex("""\[\s*(?:"([^"\\]+)"|'([^'\\]+)'|(0x[0-9A-Fa-f]+)|(\d+))\s*\]\s*=\s*(true|false)""")
        var styleHex = false
        var styleDec = false
        var styleSingleQuote = false

        var updated = charEntryRegex.replace(body) { m ->
            val spec = resolveNonLeftSpec(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            if (m.groupValues[3].isNotEmpty()) styleHex = true
            if (m.groupValues[4].isNotEmpty()) styleDec = true
            if (m.groupValues[2].isNotEmpty()) styleSingleQuote = true
            if (spec != null) {
                presentChars.add(spec.ch)
                if (m.groupValues[5] == "false") {
                    fixesOut.add("تفعيل '${spec.ch}' = true في جدول عدم الوصل $tableName")
                    return@replace m.value.replace("false", "true")
                }
            }
            m.value
        }

        // Also detect plain list-style entries like { "ا", "د", "ر" }
        val plainListRegex = Regex("""["']([\u0621-\u064A])["']""")
        for (pm in plainListRegex.findAll(body)) {
            val ch = pm.groupValues[1].firstOrNull() ?: continue
            if (ch in NON_LEFT_BY_CHAR) presentChars.add(ch)
        }

        // Only consider this an Arabic non-connecting set if at least 2 Arabic non-left letters were already present
        if (presentChars.size < 2) return if (updated != body) updated else null

        val missing = CORE_NON_LEFT_CHARS.filter { it !in presentChars && it != '\u0624' }
        if (missing.isEmpty()) return if (updated != body) updated else null

        val isKeyValueStyle = body.contains('=')
        val newline = if (body.contains("\r\n")) "\r\n" else "\n"
        val indent = Regex("""(\n[ \t]+)""").find(body)?.groupValues?.get(1)?.removePrefix("\n") ?: "    "
        val multiLine = body.contains('\n')

        val entriesToInsert = missing.mapNotNull { ch ->
            val spec = NON_LEFT_BY_CHAR[ch] ?: return@mapNotNull null
            if (!isKeyValueStyle) {
                if (styleSingleQuote) "'${spec.ch}'" else "\"${spec.ch}\""
            } else {
                when {
                    styleHex -> "[0x${spec.hex4}] = true"
                    styleDec -> "[${spec.decimal}] = true"
                    styleSingleQuote -> "['${spec.ch}'] = true"
                    else -> "[\"${spec.ch}\"] = true"
                }
            }
        }
        if (entriesToInsert.isEmpty()) return if (updated != body) updated else null

        val trimmed = updated.trimEnd()
        val needsComma = trimmed.isNotEmpty() && !trimmed.endsWith(",") && !trimmed.endsWith("{")
        val separator = if (multiLine) ",$newline$indent" else ", "
        val addition = entriesToInsert.joinToString(separator)
        val newBody = buildString {
            append(trimmed)
            if (needsComma) append(',')
            append(if (multiLine) "$newline$indent" else " ")
            append(addition)
            append(',')
            if (multiLine) append(newline)
        }
        fixesOut.add("استكمال قائمة الحروف غير المتصلة يساراً في $tableName بإضافة (${missing.joinToString("، ")})")
        return newBody
    }

    private fun patchConnectsLeftLookupSet(
        tableName: String,
        body: String,
        fixesOut: MutableList<String>
    ): String? {
        var changed = false
        val charEntryRegex = Regex("""(\[\s*(?:"([^"\\]+)"|'([^'\\]+)'|(0x[0-9A-Fa-f]+)|(\d+))\s*\]\s*=\s*)true\b""")
        val updated = charEntryRegex.replace(body) { m ->
            val spec = resolveNonLeftSpec(m.groupValues[2], m.groupValues[3], m.groupValues[4], m.groupValues[5])
            if (spec != null) {
                changed = true
                fixesOut.add("تصحيح '${spec.ch}' إلى false في جدول الوصل اليساري $tableName")
                "${m.groupValues[1]}false"
            } else {
                m.value
            }
        }
        return if (changed) updated else null
    }

    private fun isLuaFalsyOrNil(value: String): Boolean {
        val v = value.trim()
        return v == "nil" || v == "false" || v == "\"\"" || v == "''" || v == "0"
    }

    private data class LuaElementSlice(val text: String)

    private fun splitTopLevelLuaElements(body: String): List<LuaElementSlice> {
        val out = mutableListOf<LuaElementSlice>()
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var start = 0
        for (i in body.indices) {
            val c = body[i]
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    quote = null
                }
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '{', '(', '[' -> depth++
                '}', ')', ']' -> depth = maxOf(0, depth - 1)
                ',' -> if (depth == 0) {
                    out.add(LuaElementSlice(body.substring(start, i)))
                    start = i + 1
                }
            }
        }
        if (start <= body.length) {
            val tail = body.substring(start)
            if (tail.isNotBlank() || out.isNotEmpty()) {
                out.add(LuaElementSlice(tail))
            }
        }
        return out
    }

    private fun findMatchingBrace(text: String, openBraceIdx: Int): Int {
        if (openBraceIdx !in text.indices || text[openBraceIdx] != '{') return -1
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var i = openBraceIdx
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            if (c == '-' && i + 1 < text.length && text[i + 1] == '-') {
                while (i < text.length && text[i] != '\n') i++
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun findFirstDiffLine(before: String, after: String): Int {
        val minLen = minOf(before.length, after.length)
        var diffIdx = minLen
        for (i in 0 until minLen) {
            if (before[i] != after[i]) {
                diffIdx = i
                break
            }
        }
        return before.substring(0, diffIdx).count { it == '\n' } + 1
    }
}
