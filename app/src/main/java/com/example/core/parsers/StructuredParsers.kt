package com.example.core.parsers

import com.squareup.moshi.JsonReader
import okio.Buffer
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

object JsonModParser {

    fun extract(path: String, src: String): List<ExtractedString> {
        // Validate JSON syntax first using real Moshi JSON parser
        validateSyntax(src).getOrThrow()

        val tokens = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        val containerStack = ArrayDeque<Pair<Char, String?>>()
        var lastKey: String? = null
        var i = 0
        val len = src.length
        while (i < len) {
            val ch = src[i]
            if (ch != '"') {
                when (ch) {
                    '{' -> {
                        containerStack.addLast('{' to lastKey)
                        lastKey = null
                    }
                    '[' -> {
                        containerStack.addLast('[' to lastKey)
                        lastKey = null
                    }
                    '}', ']' -> {
                        containerStack.removeLastOrNull()
                        lastKey = null
                    }
                    ',' -> {
                        if (containerStack.lastOrNull()?.first == '{') {
                            lastKey = null
                        }
                    }
                }
                i++
                continue
            }
            val start = i++
            var esc = false
            while (i < len) {
                val c = src[i++]
                if (esc) {
                    esc = false
                    continue
                }
                if (c == '\\') {
                    esc = true
                    continue
                }
                if (c == '"') break
            }
            if (src[i - 1] != '"') throw IllegalArgumentException("نص JSON غير مغلق عند الموضع $start")
            val raw = src.substring(start, i)
            val value = decodeJsonString(raw) ?: continue

            // Check if this string itself is an object property key ("key": ...)
            var nextNonWs = i
            while (nextNonWs < len && src[nextNonWs].isWhitespace()) nextNonWs++
            if (nextNonWs < len && src[nextNonWs] == ':') {
                lastKey = value
                continue
            }

            // Determine whether this string is a property value or an array element under a key
            var prevNonWs = start - 1
            while (prevNonWs >= 0 && src[prevNonWs].isWhitespace()) prevNonWs--
            val effectiveKey: String? = when {
                prevNonWs >= 0 && src[prevNonWs] == ':' -> lastKey
                containerStack.lastOrNull()?.first == '[' -> containerStack.last().second
                else -> null
            }
            if (effectiveKey == null) continue

            if (TranslatabilityRules.looksTranslatable(value, effectiveKey)) {
                val baseKey = "${path}\u0000${FileKind.JSON.name}\u0000$value"
                val occ = occCounter.getOrDefault(baseKey, 0)
                occCounter[baseKey] = occ + 1
                tokens.add(
                    ExtractedString(
                        id = "$path#$start",
                        memoryKey = "$path|${FileKind.JSON.name}|$value|$occ",
                        filePath = path,
                        kind = FileKind.JSON,
                        format = StringFormat.JSON,
                        startOffset = start,
                        endOffset = i,
                        rawToken = raw,
                        sourceText = value,
                        keyName = effectiveKey.ifBlank { null },
                        occIndex = occ
                    )
                )
            }
        }
        return tokens
    }

    private fun decodeJsonString(rawQuoted: String): String? = runCatching {
        val reader = JsonReader.of(Buffer().writeUtf8(rawQuoted))
        if (reader.peek() == JsonReader.Token.STRING) reader.nextString() else null
    }.getOrNull()

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        val trimmed = src.trim()
        require(trimmed.isNotEmpty()) { "ملف JSON فارغ." }
        val reader = JsonReader.of(Buffer().writeUtf8(trimmed))
        val first = reader.peek()
        require(first == JsonReader.Token.BEGIN_OBJECT || first == JsonReader.Token.BEGIN_ARRAY) {
            "يجب أن يبدأ ملف JSON بكائن {} أو مصفوفة []."
        }
        reader.skipValue()
        require(reader.peek() == JsonReader.Token.END_DOCUMENT) {
            "يوجد محتوى إضافي غير صالح بعد نهاية JSON."
        }
    }
}

object XmlModParser {

    private val TAG_OR_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<[^>]*>""")
    private val TAG_NAME_REGEX = Regex("""^<\s*([\w:.\-]+)""")
    private val ATTR_REGEX = Regex("""([\w:.\-]+)\s*=\s*(["'])(.*?)\2""", RegexOption.DOT_MATCHES_ALL)
    private val TECH_ATTR = Regex("""^(?:id|type|class|src|href|path|file|texture|sprite|key|version|xmlns(?::[\w-]+)?)$""", RegexOption.IGNORE_CASE)
    private val SEMANTIC_NAME_TAGS = setOf(
        "dialogue", "dialog", "character", "npc", "survivor", "location", "place",
        "area", "region", "zone", "house", "room", "street", "building", "option",
        "setting", "item", "tooltip", "title", "line", "entry", "category", "broadcast"
    )

    fun extract(path: String, src: String): List<ExtractedString> {
        validateSyntax(src).getOrThrow()

        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        var last = 0
        for (m in TAG_OR_COMMENT_REGEX.findAll(src)) {
            if (m.range.first > last) {
                val rawText = src.substring(last, m.range.first)
                val decoded = TranslatabilityRules.decodeXml(rawText)
                if (TranslatabilityRules.looksTranslatable(decoded, null)) {
                    val occ = occCounter.getOrDefault(decoded, 0)
                    occCounter[decoded] = occ + 1
                    result.add(
                        ExtractedString(
                            id = "$path#$last",
                            memoryKey = "$path|${FileKind.XML.name}|$decoded|$occ",
                            filePath = path,
                            kind = FileKind.XML,
                            format = StringFormat.XML_TEXT,
                            startOffset = last,
                            endOffset = m.range.first,
                            rawToken = rawText,
                            sourceText = decoded,
                            occIndex = occ
                        )
                    )
                }
            }
            val tag = m.value
            if (!tag.startsWith("<!--") && !tag.startsWith("<![CDATA[") && !tag.startsWith("<?") && !tag.startsWith("</")) {
                val base = m.range.first
                val tagName = TAG_NAME_REGEX.find(tag)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
                for (a in ATTR_REGEX.findAll(tag)) {
                    val key = a.groupValues[1]
                    if (TECH_ATTR.matches(key)) continue
                    val quote = a.groupValues[2][0]
                    val rawVal = a.groupValues[3]
                    val value = TranslatabilityRules.decodeXml(rawVal)
                    if (key.equals("name", ignoreCase = true) &&
                        !value.any { it.isWhitespace() } &&
                        tagName !in SEMANTIC_NAME_TAGS
                    ) {
                        continue
                    }
                    if (TranslatabilityRules.looksTranslatable(value, key)) {
                        val valStart = base + a.groups[3]!!.range.first
                        val valEnd = valStart + rawVal.length
                        val occ = occCounter.getOrDefault(value, 0)
                        occCounter[value] = occ + 1
                        result.add(
                            ExtractedString(
                                id = "$path#$valStart",
                                memoryKey = "$path|${FileKind.XML.name}|$value|$occ",
                                filePath = path,
                                kind = FileKind.XML,
                                format = StringFormat.XML_ATTR,
                                startOffset = valStart,
                                endOffset = valEnd,
                                rawToken = rawVal,
                                sourceText = value,
                                keyName = key,
                                quoteChar = quote,
                                occIndex = occ
                            )
                        )
                    }
                }
            }
            last = m.range.last + 1
        }
        if (last < src.length) {
            val rawText = src.substring(last)
            val decoded = TranslatabilityRules.decodeXml(rawText)
            if (TranslatabilityRules.looksTranslatable(decoded, null)) {
                val occ = occCounter.getOrDefault(decoded, 0)
                occCounter[decoded] = occ + 1
                result.add(
                    ExtractedString(
                        id = "$path#$last",
                        memoryKey = "$path|${FileKind.XML.name}|$decoded|$occ",
                        filePath = path,
                        kind = FileKind.XML,
                        format = StringFormat.XML_TEXT,
                        startOffset = last,
                        endOffset = src.length,
                        rawToken = rawText,
                        sourceText = decoded,
                        occIndex = occ
                    )
                )
            }
        }
        return result
    }

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setExpandEntityReferences(false)
        }
        val builder = factory.newDocumentBuilder()
        builder.setErrorHandler(null)
        builder.parse(InputSource(StringReader(src)))
    }
}

object IniConfigParser {

    private val LINE_WITH_NEWLINE = Regex("""[^\n]*\n|[^\n]+""")
    private val KEY_VAL_REGEX = Regex("""^(\s*)([^#;\s][^=:]*?)(\s*[=:]\s*)(.*?)(\r?\n)?$""")

    fun extract(path: String, src: String, kind: FileKind): List<ExtractedString> {
        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        val isInfo = path.endsWith(".info", ignoreCase = true)
        var offset = 0
        for (lineMatch in LINE_WITH_NEWLINE.findAll(src)) {
            val line = lineMatch.value
            val m = KEY_VAL_REGEX.find(line)
            if (m != null) {
                val key = m.groupValues[2].trim()
                val value = m.groupValues[4]
                val skipModInfoId = isInfo && key.equals("id", ignoreCase = true)
                val skipSingleWordName = isInfo && key.equals("name", ignoreCase = true) && !value.any { it.isWhitespace() }
                if (!skipModInfoId && !skipSingleWordName && TranslatabilityRules.looksTranslatable(value, key)) {
                    val valStart = offset + m.groupValues[1].length + m.groupValues[2].length + m.groupValues[3].length
                    val valEnd = valStart + value.length
                    val occ = occCounter.getOrDefault(value, 0)
                    occCounter[value] = occ + 1
                    result.add(
                        ExtractedString(
                            id = "$path#$valStart",
                            memoryKey = "$path|${kind.name}|$value|$occ",
                            filePath = path,
                            kind = kind,
                            format = StringFormat.PLAIN,
                            startOffset = valStart,
                            endOffset = valEnd,
                            rawToken = value,
                            sourceText = value,
                            keyName = key,
                            occIndex = occ
                        )
                    )
                }
            }
            offset += line.length
        }
        return result
    }
}

object CsvModParser {

    private val TECH_HEADER = Regex("""^(?:id|key|code|path|file|type|module|guid|uuid)$""", RegexOption.IGNORE_CASE)

    fun extract(path: String, src: String): List<ExtractedString> {
        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        val headers = mutableListOf<String>()
        var i = 0
        var row = 0
        var col = 0
        val len = src.length
        while (i < len) {
            val start = i
            if (src[i] == '"') {
                i++
                val sb = StringBuilder()
                var closed = false
                while (i < len) {
                    if (src[i] == '"' && i + 1 < len && src[i + 1] == '"') {
                        sb.append('"')
                        i += 2
                        continue
                    }
                    if (src[i] == '"') {
                        i++
                        closed = true
                        break
                    }
                    sb.append(src[i++])
                }
                require(closed) { "حقل CSV مقتبس غير مغلق عند الموضع $start" }
                val end = i
                val value = sb.toString()
                if (row == 0) {
                    headers.add(value.trim())
                } else {
                    val colHeader = headers.getOrNull(col)
                    val techCol = col == 0 || (colHeader != null && TECH_HEADER.matches(colHeader))
                    if (!techCol && TranslatabilityRules.looksTranslatable(value, colHeader)) {
                        val occ = occCounter.getOrDefault(value, 0)
                        occCounter[value] = occ + 1
                        result.add(
                            ExtractedString(
                                id = "$path#$start",
                                memoryKey = "$path|${FileKind.CSV.name}|$value|$occ",
                                filePath = path,
                                kind = FileKind.CSV,
                                format = StringFormat.CSV_QUOTED,
                                startOffset = start,
                                endOffset = end,
                                rawToken = src.substring(start, end),
                                sourceText = value,
                                keyName = colHeader,
                                occIndex = occ
                            )
                        )
                    }
                }
                if (i < len && src[i] == ',') {
                    i++
                    col++
                } else if (i < len && (src[i] == '\r' || src[i] == '\n')) {
                    if (src[i] == '\r' && i + 1 < len && src[i + 1] == '\n') i += 2 else i++
                    row++
                    col = 0
                }
            } else {
                while (i < len && src[i] != ',' && src[i] != '\n' && src[i] != '\r') i++
                val end = i
                val rawField = src.substring(start, end)
                val trimmed = rawField.trim()
                if (row == 0) {
                    headers.add(trimmed)
                } else {
                    val colHeader = headers.getOrNull(col)
                    val techCol = col == 0 || (colHeader != null && TECH_HEADER.matches(colHeader))
                    if (!techCol && TranslatabilityRules.looksTranslatable(trimmed, colHeader)) {
                        val lead = rawField.length - rawField.trimStart().length
                        val trimmedEnd = rawField.trimEnd().length
                        val sOffset = start + lead
                        val eOffset = start + trimmedEnd
                        val occ = occCounter.getOrDefault(trimmed, 0)
                        occCounter[trimmed] = occ + 1
                        result.add(
                            ExtractedString(
                                id = "$path#$sOffset",
                                memoryKey = "$path|${FileKind.CSV.name}|$trimmed|$occ",
                                filePath = path,
                                kind = FileKind.CSV,
                                format = StringFormat.PLAIN,
                                startOffset = sOffset,
                                endOffset = eOffset,
                                rawToken = src.substring(sOffset, eOffset),
                                sourceText = trimmed,
                                keyName = colHeader,
                                occIndex = occ
                            )
                        )
                    }
                }
                if (i < len && src[i] == ',') {
                    i++
                    col++
                } else if (i < len && (src[i] == '\r' || src[i] == '\n')) {
                    if (src[i] == '\r' && i + 1 < len && src[i + 1] == '\n') i += 2 else i++
                    row++
                    col = 0
                }
            }
        }
        return result
    }
}

object PzScriptAndMapParser {

    private val LINE_WITH_NEWLINE = Regex("""[^\n]*\n|[^\n]+""")
    private val SCRIPT_KV_LINE = Regex("""^(\s*)([A-Za-z_][A-Za-z0-9_.\-]*)(\s*[=:]\s*)(.+?)(\r?\n)?$""")
    private val DISPLAY_KEYS = setOf(
        "displayname", "tooltip", "displaycategory", "description", "desc",
        "title", "subtitle", "text", "message", "dialogue", "dialog",
        "speech", "line", "caption", "label", "hint", "categoryname",
        "optiontext", "mapname", "locationname", "regionname", "zonename",
        "charactername", "npcname", "survivorname", "housename", "streetname",
        "buildingname", "roomname", "notes", "note"
    )
    private val TECH_MAP_KV_KEYS = setOf(
        "version", "lots", "fixed2x", "tiledef", "spawnpoints", "objects",
        "zoom", "size", "worldx", "worldy", "type", "module", "imports"
    )

    fun isPzScriptOrNarrativeTxt(path: String): Boolean {
        val norm = path.replace('\\', '/').lowercase()
        if (!norm.endsWith(".txt")) return false
        if (TranslateTxtParser.isTranslatePath(norm)) return false
        val fileName = norm.substringAfterLast('/')
        if (fileName.startsWith("readme") ||
            fileName.startsWith("changelog") ||
            fileName.startsWith("license") ||
            fileName.startsWith("credits") ||
            fileName.endsWith(".log.txt")
        ) return false
        return norm.contains("/media/scripts/") ||
            norm.startsWith("media/scripts/") ||
            norm.contains("/media/maps/") ||
            norm.startsWith("media/maps/") ||
            norm.contains("/media/radio/") ||
            norm.startsWith("media/radio/") ||
            norm.contains("/media/recorded_media/") ||
            norm.startsWith("media/recorded_media/") ||
            fileName == "sandbox-options.txt" ||
            fileName == "description.txt" ||
            Regex("""(?:dialogue|dialog|npc|survivor|character|story|town|region|location|house|street)""").containsMatchIn(norm)
    }

    fun extract(path: String, src: String): List<ExtractedString> {
        val norm = path.replace('\\', '/').lowercase()
        val isScriptBlock = norm.contains("/media/scripts/") || norm.startsWith("media/scripts/")
        if (isScriptBlock) {
            validateSyntax(src).getOrThrow()
        }
        val result = mutableListOf<ExtractedString>()
        val occCounter = mutableMapOf<String, Int>()
        var inBlockComment = false
        var offset = 0

        for (lineMatch in LINE_WITH_NEWLINE.findAll(src)) {
            val line = lineMatch.value
            val lineNoNewline = line.trimEnd('\r', '\n')
            val trimmed = lineNoNewline.trim()

            if (inBlockComment) {
                val closeIdx = lineNoNewline.indexOf("*/")
                if (closeIdx >= 0) {
                    inBlockComment = false
                }
                offset += line.length
                continue
            }
            if (trimmed.startsWith("/*")) {
                if (!trimmed.contains("*/")) {
                    inBlockComment = true
                }
                offset += line.length
                continue
            }
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("--") || trimmed == "{" || trimmed == "}") {
                offset += line.length
                continue
            }

            val kv = SCRIPT_KV_LINE.find(line)
            if (kv != null) {
                val key = kv.groupValues[2].trim()
                val keyLow = key.lowercase()
                val rawRight = kv.groupValues[4]
                val valueAreaStart = offset + kv.groupValues[1].length + kv.groupValues[2].length + kv.groupValues[3].length

                // Strip inline // or /* comment and trailing comma cleanly from span end
                var cleanEndRel = rawRight.length
                val inlineSlash = rawRight.indexOf("//")
                if (inlineSlash >= 0) cleanEndRel = minOf(cleanEndRel, inlineSlash)
                val inlineBlock = rawRight.indexOf("/*")
                if (inlineBlock >= 0) cleanEndRel = minOf(cleanEndRel, inlineBlock)
                var candidate = rawRight.substring(0, cleanEndRel).trimEnd()
                if (candidate.endsWith(",")) {
                    candidate = candidate.dropLast(1).trimEnd()
                }
                val leadTrim = candidate.length - candidate.trimStart().length
                val valueTrimmed = candidate.trim()

                val allowKey = if (isScriptBlock) {
                    keyLow in DISPLAY_KEYS
                } else {
                    keyLow !in TECH_MAP_KV_KEYS && (keyLow in DISPLAY_KEYS || !key.equals(key.uppercase()))
                }
                if (allowKey && valueTrimmed.isNotEmpty() && !valueTrimmed.startsWith("{")) {
                    val isQuoted = (valueTrimmed.startsWith("\"") && valueTrimmed.endsWith("\"") && valueTrimmed.length >= 2)
                    val unquoted = if (isQuoted) valueTrimmed.substring(1, valueTrimmed.length - 1) else valueTrimmed
                    if (TranslatabilityRules.looksTranslatable(unquoted, key)) {
                        val valStart = valueAreaStart + leadTrim
                        val valEnd = valStart + valueTrimmed.length
                        val occ = occCounter.getOrDefault(unquoted, 0)
                        occCounter[unquoted] = occ + 1
                        result.add(
                            ExtractedString(
                                id = "$path#$valStart",
                                memoryKey = "$path|${FileKind.PZ_SCRIPT.name}|$unquoted|$occ",
                                filePath = path,
                                kind = FileKind.PZ_SCRIPT,
                                format = if (isQuoted) StringFormat.LUA_SHORT else StringFormat.PLAIN,
                                startOffset = valStart,
                                endOffset = valEnd,
                                rawToken = src.substring(valStart, valEnd),
                                sourceText = unquoted,
                                keyName = key,
                                quoteChar = '"',
                                occIndex = occ
                            )
                        )
                    }
                }
            } else if (!isScriptBlock && !trimmed.contains('{') && !trimmed.contains('}')) {
                // Narrative map/dialogue/radio prose line
                val lead = lineNoNewline.length - lineNoNewline.trimStart().length
                val trimmedEnd = lineNoNewline.trimEnd().length
                if (trimmedEnd > lead) {
                    val valStart = offset + lead
                    val valEnd = offset + trimmedEnd
                    val textVal = src.substring(valStart, valEnd)
                    if (TranslatabilityRules.looksTranslatable(textVal, null)) {
                        val occ = occCounter.getOrDefault(textVal, 0)
                        occCounter[textVal] = occ + 1
                        result.add(
                            ExtractedString(
                                id = "$path#$valStart",
                                memoryKey = "$path|${FileKind.PZ_SCRIPT.name}|$textVal|$occ",
                                filePath = path,
                                kind = FileKind.PZ_SCRIPT,
                                format = StringFormat.PLAIN,
                                startOffset = valStart,
                                endOffset = valEnd,
                                rawToken = textVal,
                                sourceText = textVal,
                                occIndex = occ
                            )
                        )
                    }
                }
            }

            offset += line.length
        }
        return result
    }

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        var depth = 0
        var inBlockComment = false
        var i = 0
        val len = src.length
        while (i < len) {
            if (inBlockComment) {
                if (i + 1 < len && src[i] == '*' && src[i + 1] == '/') {
                    inBlockComment = false
                    i += 2
                } else {
                    i++
                }
                continue
            }
            if (i + 1 < len && src[i] == '/' && src[i + 1] == '*') {
                inBlockComment = true
                i += 2
                continue
            }
            if (i + 1 < len && src[i] == '/' && src[i + 1] == '/') {
                val nl = src.indexOf('\n', i)
                i = if (nl < 0) len else nl + 1
                continue
            }
            when (src[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    require(depth >= 0) { "قوس إغلاق '}' زائد في ملف سكربت PZ عند الموضع $i" }
                }
            }
            i++
        }
        require(depth == 0) { "قوس '{' غير مغلق في ملف سكربت PZ." }
    }
}

