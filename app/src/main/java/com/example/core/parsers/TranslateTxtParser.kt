package com.example.core.parsers

data class TranslateEntry(
    val key: String,
    val value: String,
    val start: Int,
    val end: Int,
    val raw: String,
    val quoteChar: Char,
    val format: StringFormat
)

data class TranslateMergeResult(
    val content: String,
    val updated: Int,
    val added: Int,
    val retained: Int,
    val total: Int,
    val conflictKeys: List<String>
)

object TranslateTxtParser {

    private val TRANSLATE_PATH_REGEX = Regex("""(?:^|/)Translate(?:/|$)""", RegexOption.IGNORE_CASE)
    private val EN_TABLE_DECL = Regex("""^([ \t]*)([A-Za-z_][A-Za-z0-9_]*)_EN(?=[ \t]*=)""", RegexOption.MULTILINE)
    private val ANY_AR_TABLE_START = Regex("""\b[A-Za-z_][A-Za-z0-9_]*_(?:AR|ARB)\s*=\s*\{""")
    private val ENTRY_KEY_LINE = Regex("""(?:^\s*|[,{]\s*)([A-Za-z_][A-Za-z0-9_.\-]*)\s*=\s*$""")
    private val KEY_DEF_REGEX = Regex("""^\s*([A-Za-z_][\w.\-]*)\s*=""", RegexOption.MULTILINE)

    private fun arTableStartRegex(targetCode: String): Regex {
        val code = if (targetCode.equals("ARB", ignoreCase = true)) "ARB" else "AR"
        return Regex("""\b[A-Za-z_][A-Za-z0-9_]*_$code\s*=\s*\{""")
    }

    fun isTranslatePath(path: String): Boolean =
        TRANSLATE_PATH_REGEX.containsMatchIn(path.replace('\\', '/'))

    fun isLanguageMetadataFile(path: String): Boolean =
        isTranslatePath(path) && path.replace('\\', '/').substringAfterLast('/').equals("language.txt", ignoreCase = true)

    fun isEnglishTranslatePath(path: String): Boolean {
        val norm = path.replace('\\', '/')
        return Regex("""(?:^|/)Translate/EN/""", RegexOption.IGNORE_CASE).containsMatchIn(norm) &&
            !isLanguageMetadataFile(norm)
    }

    fun isArabicTranslatePath(path: String): Boolean {
        val norm = path.replace('\\', '/')
        return Regex("""(?:^|/)Translate/(?:AR|ARB)/""", RegexOption.IGNORE_CASE).containsMatchIn(norm) &&
            !isLanguageMetadataFile(norm)
    }

    fun getArabicTranslatePath(path: String, targetCode: String = "AR"): String {
        val code = if (targetCode.equals("ARB", ignoreCase = true)) "ARB" else "AR"
        val normalized = path.replace('\\', '/')
        val marker = Regex("""(^|/)Translate(/|$)""", RegexOption.IGNORE_CASE).find(normalized)
            ?: throw IllegalArgumentException("المسار ليس ملف Translate: $path")
        val prefixEnd = marker.range.last + 1
        val prefix = normalized.substring(0, prefixEnd)
        val rest = normalized.substring(prefixEnd)
        val segments = rest.split('/').toMutableList()
        require(segments.isNotEmpty() && segments[0].isNotEmpty()) { "مسار Translate غير مكتمل: $path" }
        if (segments[0].equals("AR", ignoreCase = true) || segments[0].equals("ARB", ignoreCase = true)) {
            throw IllegalArgumentException("الملف موجود أصلاً داخل مجلد ${segments[0]}؛ لن نستبدله تلقائياً.")
        }
        if (Regex("""^[A-Z]{2,3}$""", RegexOption.IGNORE_CASE).matches(segments[0]) &&
            !segments[0].equals("EN", ignoreCase = true)
        ) {
            throw IllegalArgumentException("هذا الملف ضمن لغة أخرى (${segments[0]}) وليس EN؛ لن نفترض تحويله.")
        }
        if (segments[0].equals("EN", ignoreCase = true)) {
            segments[0] = code
        } else {
            segments.add(0, code)
        }
        val joined = prefix + segments.joinToString("/")
        return joined.replace(Regex("""([_\-])EN(?=\.[^./]+$)""", RegexOption.IGNORE_CASE), "$1$code")
    }

    fun renameEnglishTableToArabic(source: String, targetCode: String = "AR"): String {
        val code = if (targetCode.equals("ARB", ignoreCase = true)) "ARB" else "AR"
        return EN_TABLE_DECL.replace(source) { m -> "${m.groupValues[1]}${m.groupValues[2]}_$code" }
    }

    fun parseKeysWithDuplicates(source: String): Pair<Set<String>, List<String>> {
        val clean = source.removePrefix("\uFEFF")
        val seen = linkedSetOf<String>()
        val duplicates = mutableListOf<String>()
        for (m in KEY_DEF_REGEX.findAll(clean)) {
            val lineStart = clean.lastIndexOf('\n', maxOf(0, m.range.first - 1)) + 1
            val prefix = clean.substring(lineStart, m.range.first)
            if (prefix.trimStart().startsWith("--")) continue
            val afterEqIdx = m.range.last + 1
            val restOfLine = clean.substring(afterEqIdx, clean.indexOf('\n', afterEqIdx).let { if (it < 0) clean.length else it }).trimStart()
            if (restOfLine.startsWith("{")) continue
            val key = m.groupValues[1]
            if (!seen.add(key)) {
                duplicates.add(key)
            }
        }
        return seen to duplicates.distinct()
    }

    fun readEntries(source: String): LinkedHashMap<String, TranslateEntry> {
        val tokens = LuaParser.tokenizeStrings(source)
        val entries = LinkedHashMap<String, TranslateEntry>()
        for (t in tokens) {
            val lineStart = source.lastIndexOf('\n', maxOf(0, t.start - 1)) + 1
            val prefix = source.substring(lineStart, t.start)
            val m = ENTRY_KEY_LINE.find(prefix) ?: continue
            val key = m.groupValues[1]
            entries[key] = TranslateEntry(
                key = key,
                value = t.value,
                start = t.start,
                end = t.end,
                raw = t.raw,
                quoteChar = t.quoteChar,
                format = t.format
            )
        }
        return entries
    }

    fun findTableClose(source: String, targetCode: String? = null): Int {
        val m = if (targetCode != null) {
            arTableStartRegex(targetCode).find(source)
        } else {
            ANY_AR_TABLE_START.find(source)
        } ?: throw IllegalArgumentException("لم أجد بداية جدول _${targetCode ?: "AR"} في الملف.")
        val openBrace = m.value.lastIndexOf('{') + m.range.first
        val tokens = LuaParser.tokenizeStrings(source)
        val tokenRanges = tokens.associate { it.start to it.end }
        var depth = 1
        var i = openBrace + 1
        while (i < source.length) {
            val tokenEnd = tokenRanges[i]
            if (tokenEnd != null) {
                i = tokenEnd
                continue
            }
            if (source.startsWith("--", i)) {
                val longMatch = Regex("""^\[(=*)\[""").find(source.substring(i + 2))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = source.indexOf(close, i + 2 + longMatch.value.length)
                    require(endIdx >= 0) { "تعليق Lua طويل غير مغلق داخل جدول AR." }
                    i = endIdx + close.length
                } else {
                    val nl = source.indexOf('\n', i + 2)
                    i = if (nl < 0) source.length else nl + 1
                }
                continue
            }
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        throw IllegalArgumentException("جدول AR غير مكتمل؛ لم أجد القوس الختامي '}'.")
    }

    /**
     * Safe AR/ARB merge:
     * - Preserves existing Arabic translations unless overwriteExisting = true.
     * - Detects conflicts when existing AR value differs from incoming translated value.
     * - Adds missing new keys cleanly before closing '}'.
     * - Never deletes existing AR keys automatically.
     */
    fun mergeArabicTranslate(
        existingArabic: String,
        incomingTranslated: String,
        overwriteExisting: Boolean = false,
        targetCode: String = "AR"
    ): TranslateMergeResult {
        val code = if (targetCode.equals("ARB", ignoreCase = true)) "ARB" else "AR"
        val tableRegex = arTableStartRegex(code)
        var target = existingArabic
        require(target.isNotBlank()) { "ملف Translate/$code الموجود فارغ أو غير صالح." }
        require(tableRegex.containsMatchIn(target)) {
            "لم أتعرف على جدول Lua باسم ينتهي بـ _$code؛ أوقفت الدمج للحفاظ على الملف."
        }
        require(tableRegex.containsMatchIn(incomingTranslated)) {
            "الملف الجديد لا يحتوي جدول _$code صالحاً."
        }

        val srcEntries = readEntries(incomingTranslated)
        val dstEntries = readEntries(target)
        require(srcEntries.isNotEmpty()) { "لم أعثر على مفاتيح ترجمة قابلة للدمج في الملف الجديد." }

        val edits = mutableListOf<SpanEdit>()
        val added = mutableListOf<TranslateEntry>()
        val conflicts = mutableListOf<String>()

        for ((key, entry) in srcEntries) {
            val old = dstEntries[key]
            if (old != null) {
                if (old.value.isBlank()) {
                    edits.add(
                        SpanEdit(
                            start = old.start,
                            end = old.end,
                            original = old.raw,
                            replacement = TranslatabilityRules.encodeTranslation(old.format, entry.value, old.quoteChar)
                        )
                    )
                } else if (old.value != entry.value) {
                    if (overwriteExisting) {
                        edits.add(
                            SpanEdit(
                                start = old.start,
                                end = old.end,
                                original = old.raw,
                                replacement = TranslatabilityRules.encodeTranslation(old.format, entry.value, old.quoteChar)
                            )
                        )
                    } else {
                        conflicts.add(key)
                    }
                }
            } else {
                added.add(entry)
            }
        }

        if (edits.isNotEmpty()) {
            target = TranslatabilityRules.applySpanEdits(target, edits)
        }

        if (added.isNotEmpty()) {
            val closeIdx = findTableClose(target, code)
            val indentMatch = Regex("""\n([ \t]+)[A-Za-z_][\w.\-]*\s*=""").find(target)
            val indent = indentMatch?.groupValues?.getOrNull(1) ?: "    "
            val newline = if (target.contains("\r\n")) "\r\n" else "\n"
            val before = target.substring(0, closeIdx)
            val needsComma = Regex("""[^,\s{]\s*$""").containsMatchIn(before)
            val rows = added.joinToString(newline) { e ->
                "$indent${e.key} = ${TranslatabilityRules.encodeTranslation(e.format, e.value, e.quoteChar)},"
            }
            target = before + (if (needsComma) "," else "") + newline + rows + newline + target.substring(closeIdx)
        }

        return TranslateMergeResult(
            content = target,
            updated = edits.size,
            added = added.size,
            retained = maxOf(0, dstEntries.size - edits.size),
            total = dstEntries.size + added.size,
            conflictKeys = conflicts
        )
    }

    /**
     * Creates or safely appends/updates keys inside a named PZ Translate table (e.g., UI_AR or UI_EN).
     */
    fun appendKeysToTranslateTable(
        existingContent: String?,
        tableName: String,
        entries: Map<String, String>,
        overwriteExisting: Boolean = true
    ): String {
        if (entries.isEmpty()) return existingContent.orEmpty()
        val sanitizedTable = tableName.trim()
        val encodedRows = entries.entries.joinToString("\n") { (k, v) ->
            "    $k = ${TranslatabilityRules.encodeTranslation(StringFormat.LUA_SHORT, v, '"')},"
        }
        val cleanExisting = existingContent?.removePrefix("\uFEFF")
        if (cleanExisting.isNullOrBlank()) {
            return "$sanitizedTable = {\n$encodedRows\n}\n"
        }

        val tableRegex = Regex("""\b${Regex.escape(sanitizedTable)}\s*=\s*\{""")
        val tableMatch = tableRegex.find(cleanExisting)
            ?: return cleanExisting.trimEnd() + "\n\n$sanitizedTable = {\n$encodedRows\n}\n"

        val incomingText = "$sanitizedTable = {\n$encodedRows\n}\n"
        val srcEntries = readEntries(incomingText)
        val dstEntries = readEntries(cleanExisting)

        val edits = mutableListOf<SpanEdit>()
        val added = mutableListOf<TranslateEntry>()
        for ((key, entry) in srcEntries) {
            val old = dstEntries[key]
            if (old != null) {
                if ((overwriteExisting && old.value != entry.value) || old.value.isBlank()) {
                    edits.add(
                        SpanEdit(
                            start = old.start,
                            end = old.end,
                            original = old.raw,
                            replacement = TranslatabilityRules.encodeTranslation(old.format, entry.value, old.quoteChar)
                        )
                    )
                }
            } else {
                added.add(entry)
            }
        }

        var result = if (edits.isNotEmpty()) TranslatabilityRules.applySpanEdits(cleanExisting, edits) else cleanExisting
        if (added.isNotEmpty()) {
            val updatedMatch = tableRegex.find(result)!!
            val openBrace = updatedMatch.value.lastIndexOf('{') + updatedMatch.range.first
            val tokens = LuaParser.tokenizeStrings(result)
            val tokenRanges = tokens.associate { it.start to it.end }
            var depth = 1
            var i = openBrace + 1
            var closeIdx = -1
            while (i < result.length) {
                val tEnd = tokenRanges[i]
                if (tEnd != null) {
                    i = tEnd
                    continue
                }
                if (result[i] == '{') depth++
                else if (result[i] == '}') {
                    depth--
                    if (depth == 0) {
                        closeIdx = i
                        break
                    }
                }
                i++
            }
            if (closeIdx >= 0) {
                val newline = if (result.contains("\r\n")) "\r\n" else "\n"
                val before = result.substring(0, closeIdx)
                val needsComma = Regex("""[^,\s{]\s*$""").containsMatchIn(before)
                val rows = added.joinToString(newline) { e ->
                    "    ${e.key} = ${TranslatabilityRules.encodeTranslation(e.format, e.value, e.quoteChar)},"
                }
                result = before + (if (needsComma) "," else "") + newline + rows + newline + result.substring(closeIdx)
            }
        }
        return result
    }

    fun arabicEngineAdvisory(): String = buildString {
        appendLine("تنبيه التوافق داخل لعبة Project Zomboid:")
        appendLine("1. حفظ ملفات Translate/AR بترميز UTF-8 يضمن سلامة النص العربي تقنياً، لكنه لا يضمن تلقائياً عرض الحروف العربية متصلة ومن اليمين لليسار داخل محرك اللعبة.")
        appendLine("2. تدعم Project Zomboid (Build 41 / Build 42) اللغة رسمياً فقط إذا توفرت ملفات الخطوط العربية (Bitmap Fonts / .fnt / أو دعم النظام) وتفعيل حزمة تعريب/خط مناسبة.")
        appendLine("3. لا يغيّر هذا التطبيق ملفات الخطوط الأساسية للعبة تلقائياً؛ لذلك يجب اختبار ملف ZIP الناتج داخل اللعبة والتحقق من تفعيل اللغة أو مود الخط العربي.")
    }
}
