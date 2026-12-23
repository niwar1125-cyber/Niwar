package com.example.core.parsers

data class LuaStringToken(
    val start: Int,
    val end: Int,
    val value: String,
    val raw: String,
    val format: StringFormat,
    val quoteChar: Char = '"',
    val longBracketEqCount: Int = 0
)

object LuaParser {

    private val LONG_COMMENT_OPEN = Regex("""^--\[(=*)\[""")
    private val LONG_STRING_OPEN = Regex("""^\[(=*)\[""")
    private val TRANSLATE_KEY_LINE = Regex("""(?:^\s*|[,{]\s*)([A-Za-z_][A-Za-z0-9_.\-]*)\s*=\s*$""")

    private val LUA_KEYWORDS = setOf(
        "and", "break", "do", "else", "elseif", "end", "false", "for", "function",
        "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return",
        "then", "true", "until", "while"
    )

    private val USER_FACING_ASSIGN_KEYS = setOf(
        "description", "desc", "displayname", "tooltip", "title", "subtitle", "message",
        "text", "label", "caption", "header", "heading", "hint", "prompt",
        "oktext", "canceltext", "confirmtext", "name", "categoryname", "category",
        "tabname", "buttontext", "pagename", "menuname", "optiontext",
        "warningtext", "errortext",
        // Dialogues, radio, speeches & notes
        "dialogue", "dialog", "dialogues", "dialogs", "speech", "speeches",
        "line", "lines", "reply", "replies", "question", "answer",
        "greeting", "farewell", "broadcast", "transcript", "note", "notes", "motd",
        // Characters, NPCs & traits
        "charactername", "npcname", "survivorname", "firstname", "lastname",
        "surname", "nickname", "fullname", "biography", "bio", "trait", "profession",
        // Places, regions, buildings, houses & streets
        "mapname", "region", "regionname", "town", "city", "zone", "zonename",
        "area", "areaname", "location", "locationname", "locations", "places",
        "building", "buildingname", "house", "housename", "room", "roomname",
        "street", "streetname", "neighborhood", "landmark", "spawnname",
        "worldname", "safehouse",
        // Settings, items, recipes & notifications
        "option", "setting", "settingname", "itemname", "recipename",
        "notification", "notify", "alert", "banner", "toast", "popup", "messages"
    )

    private val USER_FACING_UI_CLASSES = setOf(
        "isbutton", "islabel", "iscollapsablewindow", "istextentrybox",
        "isrichtextpanel", "ismodaldialog", "ismodalrichtext", "istickbox",
        "iscombobox", "isscrollinglistbox", "ispanel", "ispaneljoypad", "isradialmenu"
    )

    private val USER_FACING_ANY_ARG_METHODS = setOf(
        "say", "speak", "whisper", "shout", "talk", "setdialogue", "adddialogue",
        "addline", "addspeech", "settext", "settooltip", "settooltipmap",
        "setname", "settitle", "addlineinchat", "showmessage", "addwarning",
        "notify", "alert", "addhalotext"
    )

    private val USER_FACING_FIRST_ARG_METHODS = setOf(
        "addoption", "addoptionontop", "addsubmenu", "addview", "addpage", "addtab",
        "additem", "addcolumn", "addcategory", "adddebugtab",
        "drawtext", "drawtextcentre", "drawtextright", "drawtextzoomed",
        "addbutton", "createbutton", "addcharacter", "addsurvivor", "addnpc",
        "setlocation", "addlocation", "setzonename"
    )

    private val EXCLUDED_CALL_TAILS = setOf(
        "require", "import", "include", "gettext", "gettextornull", "gettextmanager",
        "gettexture", "getsound", "getsprite", "instanceitem", "createitem",
        "getitem", "getscriptmanager", "sendclientcommand", "sendservercommand",
        "moddata", "loadstring", "print", "warn", "error", "assert",
        "debuglog", "tostring", "tonumber", "getcore", "isclient", "isserver",
        "triggerevent", "addevent"
    )

    private val EXCLUDED_CALL_FULL_NAMES = setOf(
        "string.find", "string.match", "string.gmatch", "string.gsub", "string.format"
    )

    private data class CallFrame(val name: String, var argIndex: Int)

    private sealed interface BraceEntry {
        data class Paren(val callFrame: CallFrame?) : BraceEntry
        data class Curly(val assignKey: String?) : BraceEntry
        data object Square : BraceEntry
    }

    private data class LuaTokenContext(
        val immediateAssignKey: String? = null,
        val enclosingTableAssignKey: String? = null,
        val enclosingCalls: List<Pair<String, Int>> = emptyList()
    )

    fun tokenizeStrings(src: String): List<LuaStringToken> {
        val out = mutableListOf<LuaStringToken>()
        var i = 0
        val len = src.length
        while (i < len) {
            if (src.startsWith("--", i)) {
                val longMatch = LONG_COMMENT_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val eq = longMatch.groupValues[1]
                    val close = "]$eq]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    require(endIdx >= 0) { "تعليق Lua طويل غير مغلق عند الموضع $i" }
                    i = endIdx + close.length
                } else {
                    val nl = src.indexOf('\n', i)
                    i = if (nl < 0) len else nl + 1
                }
                continue
            }

            val ch = src[i]
            if (ch == '"' || ch == '\'') {
                val start = i++
                val sb = StringBuilder()
                var closed = false
                while (i < len) {
                    val c = src[i++]
                    if (c == ch) {
                        closed = true
                        break
                    }
                    if (c == '\\') {
                        if (i >= len) break
                        val n = src[i++]
                        when (n) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'a' -> sb.append('\u0007')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'v' -> sb.append('\u000B')
                            '\\' -> sb.append('\\')
                            '"' -> sb.append('"')
                            '\'' -> sb.append('\'')
                            '\n' -> sb.append('\n')
                            '\r' -> {
                                if (i < len && src[i] == '\n') i++
                                sb.append('\n')
                            }
                            'z' -> {
                                while (i < len && src[i].isWhitespace()) i++
                            }
                            'x' -> {
                                val hex = src.substring(i, minOf(i + 2, len))
                                if (hex.length == 2 && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                                    sb.append(hex.toInt(16).toChar())
                                    i += 2
                                } else {
                                    sb.append('x')
                                }
                            }
                            'u' -> {
                                if (i < len && src[i] == '{') {
                                    val endBrace = src.indexOf('}', i + 1)
                                    require(endBrace >= 0) { "تسلسل Unicode غير صالح في Lua عند $start" }
                                    val cp = src.substring(i + 1, endBrace).toIntOrNull(16)
                                        ?: throw IllegalArgumentException("تسلسل Unicode غير صالح في Lua عند $start")
                                    sb.append(String(Character.toChars(cp)))
                                    i = endBrace + 1
                                } else {
                                    sb.append('u')
                                }
                            }
                            in '0'..'9' -> {
                                var digits = n.toString()
                                while (digits.length < 3 && i < len && src[i].isDigit()) {
                                    digits += src[i++]
                                }
                                sb.append(digits.toInt().toChar())
                            }
                            else -> sb.append(n)
                        }
                    } else {
                        sb.append(c)
                    }
                }
                require(closed) { "سلسلة Lua غير مغلقة عند الموضع $start" }
                out.add(
                    LuaStringToken(
                        start = start,
                        end = i,
                        value = sb.toString(),
                        raw = src.substring(start, i),
                        format = StringFormat.LUA_SHORT,
                        quoteChar = ch
                    )
                )
                continue
            }

            if (ch == '[') {
                val longMatch = LONG_STRING_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val start = i
                    val eq = longMatch.groupValues[1]
                    val close = "]$eq]"
                    val bodyStart = i + longMatch.value.length
                    val endIdx = src.indexOf(close, bodyStart)
                    require(endIdx >= 0) { "سلسلة Lua طويلة غير مغلقة عند الموضع $start" }
                    var value = src.substring(bodyStart, endIdx)
                    if (value.startsWith("\n")) value = value.substring(1)
                    else if (value.startsWith("\r\n")) value = value.substring(2)
                    val end = endIdx + close.length
                    out.add(
                        LuaStringToken(
                            start = start,
                            end = end,
                            value = value,
                            raw = src.substring(start, end),
                            format = StringFormat.LUA_LONG,
                            longBracketEqCount = eq.length
                        )
                    )
                    i = end
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun isExcludedLuaCall(callName: String): Boolean {
        val low = callName.lowercase()
        if (low in EXCLUDED_CALL_FULL_NAMES) return true
        if (low.startsWith("events.") || low.startsWith("event.") || low.startsWith("debuglog.")) return true
        val tail = low.substringAfterLast(':').substringAfterLast('.')
        return tail in EXCLUDED_CALL_TAILS
    }

    private fun isUserFacingLuaCall(callName: String, argIndex: Int): Boolean {
        val low = callName.lowercase()
        val tail = low.substringAfterLast(':').substringAfterLast('.')
        if (tail == "new") {
            val baseObj = low.substringBeforeLast(':').substringBeforeLast('.').substringAfterLast('.')
            return baseObj in USER_FACING_UI_CLASSES ||
                baseObj.endsWith("button") ||
                baseObj.endsWith("window") ||
                baseObj.endsWith("dialog") ||
                baseObj.endsWith("label")
        }
        if (low == "halotexthelper.addtext" || low == "halotexthelper.addtextwitharrow") {
            return true
        }
        if (tail in USER_FACING_ANY_ARG_METHODS) {
            return true
        }
        if (tail in USER_FACING_FIRST_ARG_METHODS) {
            return argIndex == 0
        }
        return false
    }

    private fun scanContextsByTokenStart(src: String): Map<Int, LuaTokenContext> {
        val contexts = HashMap<Int, LuaTokenContext>()
        val braceStack = ArrayDeque<BraceEntry>()
        val callStack = ArrayDeque<CallFrame>()
        var pendingCallee: String? = null
        var lastIdent: String? = null
        var pendingAssignKey: String? = null

        var i = 0
        val len = src.length
        while (i < len) {
            if (src.startsWith("--", i)) {
                val longMatch = LONG_COMMENT_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    i = if (endIdx < 0) len else endIdx + close.length
                } else {
                    val nl = src.indexOf('\n', i + 2)
                    i = if (nl < 0) len else nl + 1
                }
                continue
            }

            val ch = src[i]
            if (ch.isWhitespace()) {
                i++
                continue
            }

            if (ch == '"' || ch == '\'') {
                val start = i
                val enclosing = buildList {
                    pendingCallee?.let { add(it to 0) }
                    for (idx in callStack.indices.reversed()) {
                        val f = callStack[idx]
                        add(f.name to f.argIndex)
                    }
                }
                val enclosingCurlyKey = (braceStack.lastOrNull() as? BraceEntry.Curly)?.assignKey
                contexts[start] = LuaTokenContext(pendingAssignKey, enclosingCurlyKey, enclosing)
                i = skipQuoted(src, start).first
                pendingCallee = null
                lastIdent = null
                pendingAssignKey = null
                continue
            }

            if (ch == '[') {
                val longMatch = LONG_STRING_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val start = i
                    val close = "]${longMatch.groupValues[1]}]"
                    val bodyStart = i + longMatch.value.length
                    val endIdx = src.indexOf(close, bodyStart)
                    val end = if (endIdx < 0) len else endIdx + close.length
                    val enclosing = buildList {
                        pendingCallee?.let { add(it to 0) }
                        for (idx in callStack.indices.reversed()) {
                            val f = callStack[idx]
                            add(f.name to f.argIndex)
                        }
                    }
                    val enclosingCurlyKey = (braceStack.lastOrNull() as? BraceEntry.Curly)?.assignKey
                    contexts[start] = LuaTokenContext(pendingAssignKey, enclosingCurlyKey, enclosing)
                    i = end
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    continue
                }
                braceStack.addLast(BraceEntry.Square)
                pendingCallee = null
                lastIdent = null
                pendingAssignKey = null
                i++
                continue
            }

            if (ch.isLetter() || ch == '_') {
                val segStart = i++
                while (i < len && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                val firstSeg = src.substring(segStart, i)
                if (firstSeg in LUA_KEYWORDS) {
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    continue
                }
                val chain = StringBuilder(firstSeg)
                var tailSeg = firstSeg
                while (true) {
                    var p = i
                    while (p < len && src[p].isWhitespace()) p++
                    if (p < len && (src[p] == '.' || src[p] == ':')) {
                        val sep = src[p]
                        var nextStart = p + 1
                        while (nextStart < len && src[nextStart].isWhitespace()) nextStart++
                        if (nextStart < len && (src[nextStart].isLetter() || src[nextStart] == '_')) {
                            var nextEnd = nextStart + 1
                            while (nextEnd < len && (src[nextEnd].isLetterOrDigit() || src[nextEnd] == '_')) nextEnd++
                            val seg = src.substring(nextStart, nextEnd)
                            if (seg !in LUA_KEYWORDS) {
                                chain.append(sep).append(seg)
                                tailSeg = seg
                                i = nextEnd
                                continue
                            }
                        }
                    }
                    break
                }
                pendingCallee = chain.toString()
                lastIdent = tailSeg
                pendingAssignKey = null
                continue
            }

            when (ch) {
                '=' -> {
                    val prevNonAssign = i == 0 || src[i - 1] !in charArrayOf('<', '>', '~', '=')
                    val nextNotEq = i + 1 >= len || src[i + 1] != '='
                    if (prevNonAssign && nextNotEq) {
                        pendingAssignKey = lastIdent
                        pendingCallee = null
                        lastIdent = null
                        i++
                    } else {
                        pendingAssignKey = null
                        pendingCallee = null
                        lastIdent = null
                        i += if (i + 1 < len && src[i + 1] == '=') 2 else 1
                    }
                }
                '<' , '>', '~' -> {
                    pendingAssignKey = null
                    pendingCallee = null
                    lastIdent = null
                    i += if (i + 1 < len && src[i + 1] == '=') 2 else 1
                }
                '(' -> {
                    val frame = pendingCallee?.let { CallFrame(it, 0) }
                    braceStack.addLast(BraceEntry.Paren(frame))
                    if (frame != null) callStack.addLast(frame)
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
                ')' -> {
                    val popped = braceStack.removeLastOrNull()
                    if (popped is BraceEntry.Paren && popped.callFrame != null && callStack.isNotEmpty()) {
                        callStack.removeLast()
                    }
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
                '{' -> {
                    braceStack.addLast(BraceEntry.Curly(pendingAssignKey))
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
                '}', ']' -> {
                    braceStack.removeLastOrNull()
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
                ',' -> {
                    val topBrace = braceStack.lastOrNull()
                    if (topBrace is BraceEntry.Paren && topBrace.callFrame != null) {
                        topBrace.callFrame.argIndex++
                    }
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
                else -> {
                    pendingCallee = null
                    lastIdent = null
                    pendingAssignKey = null
                    i++
                }
            }
        }
        return contexts
    }

    fun isTokenEligible(src: String, token: LuaStringToken, path: String): Pair<Boolean, String?> {
        val ctx = scanContextsByTokenStart(src)[token.start] ?: LuaTokenContext()
        return isTokenEligibleWithContext(src, token, path, ctx)
    }

    private fun isTokenEligibleWithContext(
        src: String,
        token: LuaStringToken,
        path: String,
        ctx: LuaTokenContext
    ): Pair<Boolean, String?> {
        val normalizedPath = path.replace('\\', '/')
        val isTranslate = Regex("""(?:^|/)Translate(?:/|$)""", RegexOption.IGNORE_CASE).containsMatchIn(normalizedPath)
        if (isTranslate) {
            val lineStart = src.lastIndexOf('\n', maxOf(0, token.start - 1)) + 1
            val beforeOnLine = src.substring(lineStart, token.start)
            val keyMatch = TRANSLATE_KEY_LINE.find(beforeOnLine)
            val key = keyMatch?.groupValues?.getOrNull(1)
            val ok = keyMatch != null && TranslatabilityRules.looksTranslatable(token.value, key)
            return ok to key
        }

        // Skip Lua table literal key expressions like ["My Key"] = ...
        if (!isSafeLuaExpressionPosition(src, token.start, token.end)) {
            return false to null
        }

        val innermostCall = ctx.enclosingCalls.firstOrNull()
        if (innermostCall != null && isExcludedLuaCall(innermostCall.first)) {
            return false to null
        }

        val assignKey = ctx.immediateAssignKey ?: ctx.enclosingTableAssignKey
        val assignMatch = assignKey?.lowercase()?.let { it in USER_FACING_ASSIGN_KEYS } == true
        val callMatch = innermostCall != null && isUserFacingLuaCall(innermostCall.first, innermostCall.second)
        val ok = (assignMatch || callMatch) && TranslatabilityRules.looksTranslatable(token.value, assignKey)
        return ok to null
    }

    /**
     * Checks that replacing a Lua string token at [startOffset, endOffset) with `getText("...")`
     * is syntactically safe (never inside a table key `["k"] = v` or string concatenation/index key).
     */
    fun isSafeLuaExpressionPosition(src: String, startOffset: Int, endOffset: Int): Boolean {
        var b = startOffset - 1
        while (b >= 0 && src[b].isWhitespace()) b--
        var a = endOffset
        while (a < src.length && src[a].isWhitespace()) a++
        if (b >= 0 && src[b] == '[' && a < src.length && src[a] == ']') {
            return false
        }
        return true
    }

    /**
     * Builds `getText("key")` or `(getText("key"))` when Lua call sugar `foo"bar"` omits parentheses.
     */
    fun buildLuaGetTextReplacement(src: String, startOffset: Int, key: String): String {
        var b = startOffset - 1
        while (b >= 0 && src[b].isWhitespace()) b--
        val callExpr = """getText("$key")"""
        if (b >= 0) {
            val prev = src[b]
            val needsParens = prev == ')' || prev == ']' || (prev.isLetterOrDigit() || prev == '_') && run {
                var wStart = b
                while (wStart > 0 && (src[wStart - 1].isLetterOrDigit() || src[wStart - 1] == '_')) wStart--
                val word = src.substring(wStart, b + 1)
                word !in setOf("return", "and", "or", "not", "in", "local", "then", "else", "do")
            }
            if (needsParens) return "($callExpr)"
        }
        return callExpr
    }

    fun extract(path: String, src: String, kind: FileKind): List<ExtractedString> {
        val tokens = tokenizeStrings(src)
        val contexts = scanContextsByTokenStart(src)
        val occCounter = mutableMapOf<String, Int>()
        val result = mutableListOf<ExtractedString>()
        for (token in tokens) {
            val ctx = contexts[token.start] ?: LuaTokenContext()
            val (eligible, keyName) = isTokenEligibleWithContext(src, token, path, ctx)
            if (!eligible) continue
            val baseKey = "${path}\u0000${kind.name}\u0000${token.value}"
            val occ = occCounter.getOrDefault(baseKey, 0)
            occCounter[baseKey] = occ + 1
            val memoryKey = "${path}|${kind.name}|${token.value}|$occ"
            result.add(
                ExtractedString(
                    id = "$path#${token.start}",
                    memoryKey = memoryKey,
                    filePath = path,
                    kind = kind,
                    format = token.format,
                    startOffset = token.start,
                    endOffset = token.end,
                    rawToken = token.raw,
                    sourceText = token.value,
                    keyName = keyName,
                    quoteChar = token.quoteChar,
                    longBracketEqCount = token.longBracketEqCount,
                    occIndex = occ
                )
            )
        }
        return result
    }

    fun scanGetTextCalls(src: String, path: String): List<GetTextReference> {
        val out = mutableListOf<GetTextReference>()
        var i = 0
        val len = src.length
        while (i < len) {
            if (src.startsWith("--", i)) {
                val longMatch = LONG_COMMENT_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    i = if (endIdx < 0) len else endIdx + close.length
                } else {
                    val nl = src.indexOf('\n', i + 2)
                    i = if (nl < 0) len else nl + 1
                }
                continue
            }
            if (src[i] == '"' || src[i] == '\'') {
                i = skipQuoted(src, i).first
                continue
            }
            if (src[i] == '[') {
                val longMatch = LONG_STRING_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    i = if (endIdx < 0) len else endIdx + close.length
                    continue
                }
            }
            if (src[i].isLetter() || src[i] == '_') {
                val start = i++
                while (i < len && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                val word = src.substring(start, i)
                if (word != "getText" && word != "getTextOrNull") continue
                var p = i
                while (p < len && src[p].isWhitespace()) p++
                if (p >= len || src[p] != '(') continue
                p++
                while (p < len && src[p].isWhitespace()) p++
                if (p < len && (src[p] == '"' || src[p] == '\'')) {
                    val (argEnd, keyValue, closed) = skipQuoted(src, p)
                    if (closed) {
                        var after = argEnd
                        while (after < len && src[after].isWhitespace()) after++
                        if (after < len && src[after] == ')') {
                            val line = src.substring(0, start).count { it == '\n' } + 1
                            out.add(GetTextReference(key = keyValue, filePath = path, line = line, offset = start))
                        }
                    }
                    i = maxOf(i, argEnd)
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun skipQuoted(src: String, start: Int): Triple<Int, String, Boolean> {
        val q = src[start]
        var j = start + 1
        val sb = StringBuilder()
        while (j < src.length) {
            val c = src[j++]
            if (c == q) return Triple(j, sb.toString(), true)
            if (c == '\\' && j < src.length) {
                val n = src[j++]
                when (n) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    '\'' -> sb.append('\'')
                    else -> sb.append(n)
                }
            } else {
                sb.append(c)
            }
        }
        return Triple(src.length, sb.toString(), false)
    }

    fun validateSyntax(src: String): Result<Unit> = runCatching {
        val stack = ArrayDeque<Pair<Char, Int>>()
        var i = 0
        val len = src.length
        while (i < len) {
            if (src.startsWith("--", i)) {
                val longMatch = LONG_COMMENT_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    require(endIdx >= 0) { "تعليق Lua طويل غير مغلق" }
                    i = endIdx + close.length
                } else {
                    val nl = src.indexOf('\n', i)
                    i = if (nl < 0) len else nl + 1
                }
                continue
            }
            val c = src[i]
            if (c == '"' || c == '\'') {
                val start = i++
                var closed = false
                while (i < len) {
                    val ch = src[i++]
                    if (ch == '\\') {
                        if (i < len) i++
                        continue
                    }
                    if (ch == c) {
                        closed = true
                        break
                    }
                }
                require(closed) { "سلسلة Lua غير مغلقة عند الموضع $start" }
                continue
            }
            if (c == '[') {
                val longMatch = LONG_STRING_OPEN.find(src.substring(i))
                if (longMatch != null) {
                    val close = "]${longMatch.groupValues[1]}]"
                    val endIdx = src.indexOf(close, i + longMatch.value.length)
                    require(endIdx >= 0) { "سلسلة Lua طويلة غير مغلقة" }
                    i = endIdx + close.length
                    continue
                }
            }
            when (c) {
                '(', '[', '{' -> stack.addLast(c to i)
                ')', ']', '}' -> {
                    val expected = when (c) {
                        ')' -> '('
                        ']' -> '['
                        else -> '{'
                    }
                    val top = stack.removeLastOrNull()
                    require(top != null && top.first == expected) {
                        "أقواس Lua غير متطابقة عند الموضع $i"
                    }
                }
            }
            i++
        }
        require(stack.isEmpty()) {
            val last = stack.last()
            "قوس Lua غير مغلق '${last.first}' عند الموضع ${last.second}"
        }
    }
}
