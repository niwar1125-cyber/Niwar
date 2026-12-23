package com.example.core.parsers

enum class FileKind(val labelAr: String) {
    LUA("كود Lua"),
    TRANSLATE("ملف ترجمة Translate"),
    PZ_SCRIPT("سكربت PZ / خريطة / نص"),
    JSON("بيانات JSON"),
    XML("واجهة XML"),
    INI("إعدادات INI"),
    CFG("إعدادات CFG"),
    INFO("تعريف المود mod.info"),
    PROPERTIES("خصائص Properties"),
    YAML("بيانات YAML"),
    PO("ترجمة Gettext PO"),
    CSV("جدول CSV"),
    UNSUPPORTED_TEXT("نص غير مدعوم"),
    BINARY("ملف ثنائي / موارد")
}

enum class StringFormat {
    LUA_SHORT,
    LUA_LONG,
    JSON,
    XML_TEXT,
    XML_ATTR,
    YAML_QUOTED,
    PO_QUOTED,
    PROPERTIES_ESCAPED,
    CSV_QUOTED,
    PLAIN
}

enum class TranslationStatus(val labelAr: String) {
    PENDING("بانتظار الترجمة"),
    AUTO_TRANSLATED("مترجم آلياً"),
    APPROVED("معتمد"),
    NEEDS_REVIEW("يحتاج مراجعة"),
    REJECTED("مرفوض"),
    SKIPPED("متخطى"),
    FAILED("فشل")
}

data class SpanEdit(
    val start: Int,
    val end: Int,
    val original: String,
    val replacement: String
)

data class ExtractedString(
    val id: String,
    val memoryKey: String,
    val filePath: String,
    val kind: FileKind,
    val format: StringFormat,
    val startOffset: Int,
    val endOffset: Int,
    val rawToken: String,
    val sourceText: String,
    val keyName: String? = null,
    val quoteChar: Char = '"',
    val longBracketEqCount: Int = 0,
    val occIndex: Int = 0
)

data class AnalyzedFileReport(
    val path: String,
    val kind: FileKind,
    val sizeBytes: Long,
    val crc32: Long,
    val extractedCount: Int,
    val statusLabel: String,
    val skipOrErrorReason: String? = null,
    val duplicateKeys: List<String> = emptyList()
)

data class GetTextReference(
    val key: String,
    val filePath: String,
    val line: Int,
    val offset: Int
)

data class LocalizationAuditResult(
    val translationKeyCount: Int,
    val referenceCount: Int,
    val foundCount: Int,
    val missingReferences: List<GetTextReference>,
    val unusedKeys: List<String>,
    val duplicateKeysByFile: Map<String, List<String>>,
    val allKeys: List<String>
)

object TranslatabilityRules {
    private val SKIP_VALUE_REGEX = Regex(
        """^(?:true|false|null|undefined|none|nil|\d+(?:\.\d+)?|0x[\da-f]+)$""",
        RegexOption.IGNORE_CASE
    )
    private val TECH_KEY_REGEX = Regex(
        """(?:^|[_\-.])(?:id|guid|uuid|path|file|module|texture|sprite|sound|model|require|class|type|version|script|event|key|code|icon|font|anim|animation|tile|recipe|itemid|internal)(?:$|[_\-.])""",
        RegexOption.IGNORE_CASE
    )
    private val TECH_VALUE_REGEX = Regex(
        """^(?:https?://|www\.|[\w.\-]+\.(?:png|jpe?g|dds|ogg|wav|lua|txt|xml|json)|[A-Za-z0-9_./\\\-]+\.(?:png|dds|ogg|wav|lua|txt)|[A-Za-z0-9_./\\\-]{2,}/)""",
        RegexOption.IGNORE_CASE
    )
    private val CONST_ID_REGEX = Regex("""^\$?[A-Z][A-Z0-9_.\-]{2,}$""")
    private val PZ_KEY_PREFIX_REGEX = Regex(
        """^(?:UI|IGUI|Tooltip|ContextMenu|Sandbox|ItemName|Recipe|Recipes|Moodles|Challenge|SurvivalGuide|Farming|Stash|Recorded_Media|MakeUp|Fluid|Print|Entity|IS[A-Z]\w*)_[A-Za-z0-9_.\-]+$"""
    )
    private val PZ_MODULE_ITEM_REGEX = Regex("""^[A-Z][A-Za-z0-9_]*\.[A-Za-z0-9_]+$""")
    private val IDENT_OR_PATH_REGEX = Regex("""^[-_./\\A-Za-z0-9]+$""")
    private val TEMPLATE_ONLY_REGEX = Regex("""^\{\{?[\w. -]+\}\}?$""")
    private val LATIN_CHAR_REGEX = Regex("""[A-Za-z]""")
    private val ARABIC_CHAR_REGEX = Regex("""[\u0600-\u06FF]""")
    private val LETTER_REGEX = Regex("""[A-Za-z\u0600-\u06FF]""")

    fun looksTranslatable(value: String, key: String? = null): Boolean {
        val s = value.trim()
        if (s.isEmpty() || s.length > 12000) return false
        if (SKIP_VALUE_REGEX.matches(s)) return false
        if (!LATIN_CHAR_REGEX.containsMatchIn(s) && ARABIC_CHAR_REGEX.containsMatchIn(s)) return false
        if (!key.isNullOrBlank() && TECH_KEY_REGEX.containsMatchIn(key)) return false
        if (TECH_VALUE_REGEX.containsMatchIn(s)) return false
        if (CONST_ID_REGEX.matches(s) && !s.any { it.isWhitespace() }) return false
        if (!s.any { it.isWhitespace() } && (PZ_KEY_PREFIX_REGEX.matches(s) || PZ_MODULE_ITEM_REGEX.matches(s))) {
            return false
        }
        if (IDENT_OR_PATH_REGEX.matches(s) && !s.any { it.isWhitespace() } &&
            (s.contains('_') || s.contains('.') || s.contains('/') || s.contains('\\') || s.length > 28)
        ) {
            return false
        }
        if (TEMPLATE_ONLY_REGEX.matches(s)) return false
        return LETTER_REGEX.containsMatchIn(s)
    }

    fun applySpanEdits(source: String, edits: List<SpanEdit>): String {
        val ordered = edits.sortedByDescending { it.start }
        var lastStart = source.length + 1
        val sb = StringBuilder(source)
        for (edit in ordered) {
            require(edit.start in 0..edit.end && edit.end <= source.length) {
                "مواضع تعديل غير صالحة (${edit.start}..${edit.end})"
            }
            require(edit.end <= lastStart) {
                "تعديلات متداخلة؛ أُوقف التصدير لحماية الملف."
            }
            require(source.substring(edit.start, edit.end) == edit.original) {
                "تغير النص الأصلي أو أصبحت مواضع التعديل قديمة عند ${edit.start}"
            }
            sb.replace(edit.start, edit.end, edit.replacement)
            lastStart = edit.start
        }
        return sb.toString()
    }

    fun encodeTranslation(
        format: StringFormat,
        value: String,
        quoteChar: Char = '"'
    ): String = when (format) {
        StringFormat.LUA_SHORT -> {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                .replace(quoteChar.toString(), "\\$quoteChar")
            "$quoteChar$escaped$quoteChar"
        }
        StringFormat.LUA_LONG -> {
            var level = 0
            while (value.contains("]" + "=".repeat(level) + "]")) {
                level++
            }
            val eq = "=".repeat(level)
            val prefix = if (value.startsWith("\n")) "\n" else ""
            "[$eq[$prefix$value]$eq]"
        }
        StringFormat.JSON -> {
            buildJsonString(value)
        }
        StringFormat.XML_ATTR -> encodeXml(value, quoteChar)
        StringFormat.XML_TEXT -> encodeXml(value, null)
        StringFormat.YAML_QUOTED -> {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                .replace("\"", "\\\"")
            "\"$escaped\""
        }
        StringFormat.PO_QUOTED -> {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                .replace("\"", "\\\"")
            "\"$escaped\""
        }
        StringFormat.PROPERTIES_ESCAPED -> PropertiesModParser.encodePropertiesValue(value)
        StringFormat.CSV_QUOTED -> "\"${value.replace("\"", "\"\"")}\""
        StringFormat.PLAIN -> value
    }

    fun buildJsonString(value: String): String {
        val sb = StringBuilder(value.length + 4)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun decodeXml(s: String): String {
        var out = Regex("""&#x([\da-fA-F]+);""").replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace m.value
            runCatching { String(Character.toChars(cp)) }.getOrDefault(m.value)
        }
        out = Regex("""&#(\d+);""").replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            runCatching { String(Character.toChars(cp)) }.getOrDefault(m.value)
        }
        return out
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    fun encodeXml(s: String, quoteChar: Char?): String {
        var out = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        if (quoteChar == '"') out = out.replace("\"", "&quot;")
        else if (quoteChar == '\'') out = out.replace("'", "&apos;")
        return out
    }
}
