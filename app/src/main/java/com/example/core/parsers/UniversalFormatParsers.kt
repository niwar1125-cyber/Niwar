package com.example.core.parsers

/**
 * Real parsers and syntax validators for YAML (.yml/.yaml), Gettext (.po/.pot),
 * and Java ResourceBundle (.properties with \uXXXX escape handling).
 */
object YamlModParser {

    private val LINE_WITH_NL = Regex("""[^\n]*\n|[^\n]+""")
    private val MAPPING_LINE = Regex("""^(\s*)([A-Za-z0-9_.\-"']+)\s*:\s*(.*)$""")
    private val LIST_ITEM_LINE = Regex("""^(\s*-\s+)(.*)$""")

    fun extract(path: String, src: String): List<ExtractedString> {
        validateSyntax(src).getOrThrow()

        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        var offset = 0

        for (match in LINE_WITH_NL.findAll(src)) {
            val rawLine = match.value
            val lineNoNl = rawLine.trimEnd('\r', '\n')
            val trimmed = lineNoNl.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed == "---" || trimmed == "...") {
                offset += rawLine.length
                continue
            }

            val mapMatch = MAPPING_LINE.matchEntire(lineNoNl)
            if (mapMatch != null) {
                val indent = mapMatch.groupValues[1]
                val rawKey = mapMatch.groupValues[2].trim('"', '\'')
                val valuePart = mapMatch.groupValues[3]
                val cleanValueNoComment = stripInlineYamlComment(valuePart)
                val cleanTrimmed = cleanValueNoComment.trim()
                if (cleanTrimmed.isNotEmpty() && !cleanTrimmed.startsWith("|") &&
                    !cleanTrimmed.startsWith(">") && !cleanTrimmed.startsWith("[") &&
                    !cleanTrimmed.startsWith("{") && !cleanTrimmed.startsWith("&") &&
                    !cleanTrimmed.startsWith("*")
                ) {
                    val colonPos = lineNoNl.indexOf(':', indent.length + mapMatch.groupValues[2].length)
                    val valueSearchStart = colonPos + 1
                    val extracted = parseYamlScalar(
                        path = path,
                        lineNoNl = lineNoNl,
                        lineStartOffset = offset,
                        valueSearchStart = valueSearchStart,
                        cleanTrimmed = cleanTrimmed,
                        keyName = rawKey,
                        occCounter = occCounter
                    )
                    if (extracted != null) result.add(extracted)
                }
                offset += rawLine.length
                continue
            }

            val listMatch = LIST_ITEM_LINE.matchEntire(lineNoNl)
            if (listMatch != null) {
                val prefixLen = listMatch.groupValues[1].length
                val valuePart = listMatch.groupValues[2]
                val cleanTrimmed = stripInlineYamlComment(valuePart).trim()
                if (cleanTrimmed.isNotEmpty() && !cleanTrimmed.contains(": ")) {
                    val extracted = parseYamlScalar(
                        path = path,
                        lineNoNl = lineNoNl,
                        lineStartOffset = offset,
                        valueSearchStart = prefixLen,
                        cleanTrimmed = cleanTrimmed,
                        keyName = null,
                        occCounter = occCounter
                    )
                    if (extracted != null) result.add(extracted)
                }
            }

            offset += rawLine.length
        }
        return result
    }

    private fun parseYamlScalar(
        path: String,
        lineNoNl: String,
        lineStartOffset: Int,
        valueSearchStart: Int,
        cleanTrimmed: String,
        keyName: String?,
        occCounter: MutableMap<String, Int>
    ): ExtractedString? {
        val (decoded, format, quoteChar, tokenInLineStart, tokenInLineEnd) = if (
            (cleanTrimmed.startsWith("\"") && cleanTrimmed.endsWith("\"") && cleanTrimmed.length >= 2) ||
            (cleanTrimmed.startsWith("'") && cleanTrimmed.endsWith("'") && cleanTrimmed.length >= 2)
        ) {
            val q = cleanTrimmed.first()
            val idx = lineNoNl.indexOf(cleanTrimmed, valueSearchStart)
            if (idx < 0) return null
            val inner = cleanTrimmed.substring(1, cleanTrimmed.length - 1)
            val unescaped = if (q == '"') unescapeYamlDouble(inner) else inner.replace("''", "'")
            Tuple5(unescaped, StringFormat.YAML_QUOTED, q, idx, idx + cleanTrimmed.length)
        } else {
            val idx = lineNoNl.indexOf(cleanTrimmed, valueSearchStart)
            if (idx < 0) return null
            Tuple5(cleanTrimmed, StringFormat.YAML_QUOTED, '"', idx, idx + cleanTrimmed.length)
        }

        if (!TranslatabilityRules.looksTranslatable(decoded, keyName)) return null
        val startOffset = lineStartOffset + tokenInLineStart
        val endOffset = lineStartOffset + tokenInLineEnd
        val occ = occCounter.getOrDefault(decoded, 0)
        occCounter[decoded] = occ + 1
        return ExtractedString(
            id = "$path#$startOffset",
            memoryKey = "$path|${FileKind.YAML.name}|$decoded|$occ",
            filePath = path,
            kind = FileKind.YAML,
            format = format,
            startOffset = startOffset,
            endOffset = endOffset,
            rawToken = lineNoNl.substring(tokenInLineStart, tokenInLineEnd),
            sourceText = decoded,
            keyName = keyName,
            quoteChar = quoteChar,
            occIndex = occ
        )
    }

    private fun stripInlineYamlComment(raw: String): String {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && inDouble) {
                i += 2
                continue
            }
            if (c == '\'' && !inDouble) {
                if (inSingle && i + 1 < raw.length && raw[i + 1] == '\'') {
                    i += 2
                    continue
                }
                inSingle = !inSingle
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble
            } else if (c == '#' && !inSingle && !inDouble && (i == 0 || raw[i - 1].isWhitespace())) {
                return raw.substring(0, i)
            }
            i++
        }
        return raw
    }

    private fun unescapeYamlDouble(s: String): String = s
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        val lines = src.lines()
        for ((idx, line) in lines.withIndex()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val leadingTabs = line.takeWhile { it == ' ' || it == '\t' }
            require(!leadingTabs.contains('\t')) {
                "YAML غير صالح في السطر ${idx + 1}: يحتوي على مسافة Tab في الإزاحة."
            }
            val cleaned = stripInlineYamlComment(line.trimStart()).trim()
            if (cleaned.startsWith("\"") && (!cleaned.endsWith("\"") || cleaned.length == 1)) {
                throw IllegalArgumentException("نص YAML مقتبس بـ \" غير مغلق في السطر ${idx + 1}.")
            }
            if (cleaned.startsWith("'") && (!cleaned.endsWith("'") || cleaned.length == 1)) {
                throw IllegalArgumentException("نص YAML مقتبس بـ ' غير مغلق في السطر ${idx + 1}.")
            }
        }
    }

    private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}

object PoModParser {

    private val LINE_WITH_NL = Regex("""[^\n]*\n|[^\n]+""")

    private data class PoBlock(
        val idBuilder: StringBuilder = StringBuilder(),
        var strSpanStart: Int = -1,
        var strSpanEnd: Int = -1,
        var strRawToken: String = "",
        val strBuilder: StringBuilder = StringBuilder(),
        var contextKey: String? = null
    )

    fun extract(path: String, src: String): List<ExtractedString> {
        validateSyntax(src).getOrThrow()

        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        var current = PoBlock()
        var mode = 0 // 0=none, 1=msgid, 2=msgstr
        var offset = 0

        fun flushBlock() {
            val idText = current.idBuilder.toString()
            if (idText.isNotBlank() &&
                current.strSpanStart >= 0 &&
                current.strSpanEnd > current.strSpanStart &&
                TranslatabilityRules.looksTranslatable(idText, current.contextKey)
            ) {
                val occ = occCounter.getOrDefault(idText, 0)
                occCounter[idText] = occ + 1
                result.add(
                    ExtractedString(
                        id = "$path#${current.strSpanStart}",
                        memoryKey = "$path|${FileKind.PO.name}|$idText|$occ",
                        filePath = path,
                        kind = FileKind.PO,
                        format = StringFormat.PO_QUOTED,
                        startOffset = current.strSpanStart,
                        endOffset = current.strSpanEnd,
                        rawToken = current.strRawToken,
                        sourceText = idText,
                        keyName = current.contextKey,
                        quoteChar = '"',
                        occIndex = occ
                    )
                )
            }
            current = PoBlock()
            mode = 0
        }

        for (match in LINE_WITH_NL.findAll(src)) {
            val rawLine = match.value
            val trimmed = rawLine.trimEnd('\r', '\n').trim()
            if (trimmed.isEmpty()) {
                flushBlock()
                offset += rawLine.length
                continue
            }
            if (trimmed.startsWith("#")) {
                offset += rawLine.length
                continue
            }
            when {
                trimmed.startsWith("msgctxt ") -> {
                    val qStart = rawLine.indexOf('"')
                    val qEnd = rawLine.lastIndexOf('"')
                    if (qStart >= 0 && qEnd > qStart) {
                        current.contextKey = unescapePo(rawLine.substring(qStart + 1, qEnd))
                    }
                    mode = 0
                }
                trimmed.startsWith("msgid ") -> {
                    if (current.strSpanStart >= 0) flushBlock()
                    val qStart = rawLine.indexOf('"')
                    val qEnd = rawLine.lastIndexOf('"')
                    if (qStart >= 0 && qEnd > qStart) {
                        current.idBuilder.append(unescapePo(rawLine.substring(qStart + 1, qEnd)))
                    }
                    mode = 1
                }
                trimmed.startsWith("msgstr ") -> {
                    val qStart = rawLine.indexOf('"')
                    val qEnd = rawLine.lastIndexOf('"')
                    if (qStart >= 0 && qEnd > qStart) {
                        current.strSpanStart = offset + qStart
                        current.strSpanEnd = offset + qEnd + 1
                        current.strRawToken = src.substring(current.strSpanStart, current.strSpanEnd)
                        current.strBuilder.append(unescapePo(rawLine.substring(qStart + 1, qEnd)))
                    }
                    mode = 2
                }
                trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2 -> {
                    val qStart = rawLine.indexOf('"')
                    val qEnd = rawLine.lastIndexOf('"')
                    if (qStart >= 0 && qEnd > qStart) {
                        val part = unescapePo(rawLine.substring(qStart + 1, qEnd))
                        if (mode == 1) {
                            current.idBuilder.append(part)
                        } else if (mode == 2 && current.strSpanStart >= 0) {
                            current.strSpanEnd = offset + qEnd + 1
                            current.strRawToken = src.substring(current.strSpanStart, current.strSpanEnd)
                            current.strBuilder.append(part)
                        }
                    }
                }
            }
            offset += rawLine.length
        }
        flushBlock()
        return result
    }

    private fun unescapePo(s: String): String = s
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        val lines = src.lines()
        var hasEntry = false
        for ((idx, line) in lines.withIndex()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            if (t.startsWith("msgid ") || t.startsWith("msgstr ") || t.startsWith("msgctxt ") || t.startsWith("msgid_plural ")) {
                hasEntry = true
                val firstQuote = t.indexOf('"')
                val lastQuote = t.lastIndexOf('"')
                require(firstQuote >= 0 && lastQuote > firstQuote) {
                    "صيغة Gettext PO غير صالحة في السطر ${idx + 1}: علامات اقتباس مفقودة."
                }
            } else if (t.startsWith("\"")) {
                require(t.length >= 2 && t.endsWith("\"")) {
                    "سطر تابع Gettext PO غير مغلق في السطر ${idx + 1}."
                }
            }
        }
        require(hasEntry || src.isBlank()) { "الملف لا يحتوي على حقول msgid/msgstr صالحة." }
    }
}

object PropertiesModParser {

    private val LINE_WITH_NL = Regex("""[^\n]*\n|[^\n]+""")
    private val KEY_VAL = Regex("""^(\s*)([^#!:\s=][^=:\r\n]*?)(\s*[=:]\s*)(.*?)(\r?\n)?$""")
    private val UNICODE_ESC = Regex("""\\u([0-9a-fA-F]{4})""")

    fun extract(path: String, src: String): List<ExtractedString> {
        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        var offset = 0
        for (match in LINE_WITH_NL.findAll(src)) {
            val rawLine = match.value
            val trimmed = rawLine.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                offset += rawLine.length
                continue
            }
            val m = KEY_VAL.matchEntire(rawLine)
            if (m != null) {
                val key = m.groupValues[2].trim()
                val rawVal = m.groupValues[4]
                val decoded = decodePropertiesValue(rawVal)
                if (TranslatabilityRules.looksTranslatable(decoded, key)) {
                    val valStart = offset + m.groupValues[1].length + m.groupValues[2].length + m.groupValues[3].length
                    val valEnd = valStart + rawVal.length
                    val occ = occCounter.getOrDefault(decoded, 0)
                    occCounter[decoded] = occ + 1
                    result.add(
                        ExtractedString(
                            id = "$path#$valStart",
                            memoryKey = "$path|${FileKind.PROPERTIES.name}|$decoded|$occ",
                            filePath = path,
                            kind = FileKind.PROPERTIES,
                            format = StringFormat.PROPERTIES_ESCAPED,
                            startOffset = valStart,
                            endOffset = valEnd,
                            rawToken = rawVal,
                            sourceText = decoded,
                            keyName = key,
                            occIndex = occ
                        )
                    )
                }
            }
            offset += rawLine.length
        }
        return result
    }

    fun decodePropertiesValue(raw: String): String {
        val withUnicode = UNICODE_ESC.replace(raw) { m ->
            val code = m.groupValues[1].toInt(16)
            code.toChar().toString()
        }
        return withUnicode
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
            .replace("\\=", "=")
            .replace("\\:", ":")
            .replace("\\\\", "\\")
    }

    fun encodePropertiesValue(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
