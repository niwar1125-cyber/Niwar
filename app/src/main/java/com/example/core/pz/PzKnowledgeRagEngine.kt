package com.example.core.pz

import java.util.Locale

data class RagRetrievedChunk(
    val entry: PzKnowledgeEntry,
    val relevanceScore: Double,
    val versionCompatible: Boolean,
    val matchedTerms: List<String>
)

data class RagQueryResult(
    val query: String,
    val targetVersion: PzVersionScope,
    val fileRoleAr: String,
    val chunks: List<RagRetrievedChunk>,
    val matchingApiDiffs: List<PzApiDiffRecord>,
    val confidenceScore: Double, // 0.0 .. 1.0
    val requiresUserSourceVerification: Boolean,
    val antiHallucinationNoticeAr: String,
    val promptContextBlock: String
)

/**
 * Lightweight on-demand RAG engine for Project Zomboid (B41 & B42).
 * Never loads full external reference dumps into RAM; queries a compact keyword index
 * strictly filtered by B41/B42 version scope with an Anti-Hallucination verification gate.
 */
object PzKnowledgeRagEngine {

    private val TOKEN_SPLIT = Regex("""[^A-Za-z0-9_.\u0600-\u06FF]+""")

    fun detectFileRole(relativePath: String, contentSample: String = ""): String {
        val p = relativePath.replace('\\', '/').lowercase(Locale.ROOT)
        return when {
            p.endsWith("mod.info") -> "ملف تعريف المود (mod.info)"
            p.contains("/translate/") -> "ملف ترجمة Project Zomboid"
            p.contains("/lua/client/") -> "سكربت Lua للعميل (واجهات/قوائم)"
            p.contains("/lua/server/") -> "سكربت Lua للخادم (عالم/قواعد)"
            p.contains("/lua/shared/") -> "سكربت Lua مشترك (تعريفات/أحداث)"
            p.endsWith(".lua") -> "ملف برمجي Lua / Kahlua"
            p.contains("sandbox-options") -> "تعريف إعدادات Sandbox"
            p.contains("/scripts/") -> "ملف عناصر/وصفات Project Zomboid Scripts"
            p.endsWith(".json") -> "ملف بيانات JSON"
            p.endsWith(".xml") -> "ملف بيانات/راديو XML"
            else -> if (contentSample.contains("Events.", ignoreCase = true)) "كود أحداث Project Zomboid" else "ملف بيانات مود"
        }
    }

    fun inferVersionFromPathsAndContent(
        relativePaths: List<String>,
        modInfoContent: String = ""
    ): PzVersionScope {
        val hasB42Path = relativePaths.any { p ->
            val n = p.replace('\\', '/').lowercase(Locale.ROOT)
            n.startsWith("42/") || n.contains("/42/media/") || n.startsWith("42.0/") || n.contains("/common/media/") ||
                n.contains("craftrecipe_") || n.contains("entity_") || n.contains("fluid_") || n.contains("print_media_")
        }
        val hasB41Root = relativePaths.any { p ->
            val n = p.replace('\\', '/').lowercase(Locale.ROOT)
            n.startsWith("media/")
        }
        val mentions42 = modInfoContent.contains("versionMin=42", ignoreCase = true) ||
            modInfoContent.contains("versionMin = 42", ignoreCase = true)
        return when {
            (hasB42Path || mentions42) && hasB41Root -> PzVersionScope.BOTH
            hasB42Path || mentions42 -> PzVersionScope.B42
            else -> PzVersionScope.B41
        }
    }

    /**
     * Lazy indexed retrieval: scores entries strictly against token overlap & B41/B42 compatibility.
     */
    fun retrieve(
        filePath: String,
        snippetOrQuery: String,
        targetVersion: PzVersionScope,
        topK: Int = 4
    ): RagQueryResult {
        val role = detectFileRole(filePath, snippetOrQuery)
        val queryTokens = tokenize("$filePath $snippetOrQuery $role")
        val allEntries = PzKnowledgeBaseEngine.allEntries()

        val scored = allEntries.mapNotNull { entry ->
            val versionMatch = when (targetVersion) {
                PzVersionScope.BOTH -> true
                PzVersionScope.B41 -> entry.versionScope != PzVersionScope.B42
                PzVersionScope.B42 -> entry.versionScope != PzVersionScope.B41 || !entry.deprecatedInB42
            }
            // Do not allow B41-only rule to masquerade as B42 authoritative rule
            if (targetVersion == PzVersionScope.B42 && entry.versionScope == PzVersionScope.B41) {
                return@mapNotNull null
            }

            val entryKeywords = (entry.keywords + tokenize("${entry.titleEn} ${entry.category.labelAr}")).toSet()
            val matched = queryTokens.filter { qt ->
                entryKeywords.any { kw -> qt == kw || (qt.length >= 4 && kw.contains(qt)) || (kw.length >= 4 && qt.contains(kw)) }
            }.distinct()

            val catBonus = when {
                filePath.contains("translate", ignoreCase = true) && entry.category == PzKnowledgeCategory.TRANSLATION_SYSTEM -> 0.35
                filePath.endsWith(".lua", ignoreCase = true) && (entry.category == PzKnowledgeCategory.LUA_API_EVENTS || entry.category == PzKnowledgeCategory.KAHLUA_RUNTIME) -> 0.35
                filePath.contains("scripts", ignoreCase = true) && entry.category == PzKnowledgeCategory.SCRIPTS_RECIPES -> 0.35
                filePath.contains("sandbox", ignoreCase = true) && entry.category == PzKnowledgeCategory.SANDBOX_UI -> 0.35
                else -> 0.0
            }
            val rawScore = (matched.size * 0.22 + catBonus) * entry.authoritativeWeight
            if (rawScore <= 0.05) return@mapNotNull null

            RagRetrievedChunk(
                entry = entry,
                relevanceScore = rawScore.coerceIn(0.0, 1.0),
                versionCompatible = versionMatch,
                matchedTerms = matched
            )
        }.sortedByDescending { it.relevanceScore }.take(topK)

        val diffs = PzKnowledgeBaseEngine.diffKnownSymbols("$filePath\n$snippetOrQuery")

        val queryOnlyTokens = tokenize(snippetOrQuery)
        val hasQueryKeywordOverlap = queryOnlyTokens.isEmpty() || scored.any { ch ->
            val kwSet = (ch.entry.keywords + tokenize("${ch.entry.titleEn} ${ch.entry.category.labelAr}")).toSet()
            queryOnlyTokens.any { qt ->
                kwSet.any { kw -> qt == kw || (qt.length >= 4 && kw.contains(qt)) || (kw.length >= 4 && qt.contains(kw)) }
            }
        }
        val unknownPzSymbols = detectUnverifiedCustomApiSymbols(snippetOrQuery)
        val hasAnyKeywordOverlap = scored.any { it.matchedTerms.isNotEmpty() } && hasQueryKeywordOverlap
        val topScore = scored.firstOrNull()?.relevanceScore ?: 0.0
        val confidence = when {
            scored.isEmpty() || !hasAnyKeywordOverlap -> 0.18
            unknownPzSymbols.isNotEmpty() && topScore < 0.6 -> (topScore * 0.65).coerceIn(0.15, 0.55)
            else -> topScore.coerceIn(0.25, 0.98)
        }
        val needsCheck = confidence < 0.42 || unknownPzSymbols.isNotEmpty() || !hasAnyKeywordOverlap
        val notice = when {
            scored.isEmpty() || !hasAnyKeywordOverlap ->
                "لا يوجد تطابق موثّق في قاعدة معرفة PZ لهذا النمط؛ يُمنع التخمين ويلزم مراجعة ملفات اللعبة الأصلية."
            unknownPzSymbols.isNotEmpty() ->
                "تنبيه منع التخمين: تم رصد دوال/رموز غير موثقة (${unknownPzSymbols.take(3).joinToString()}) — يُنصح بالتحقق من المصدر قبل التعديل."
            else ->
                "تم الاسترجاع الموثّق (${targetVersion.labelAr}) من ${scored.size} مراجع بدرجة ثقة ${(confidence * 100).toInt()}%."
        }

        val promptBlock = buildString {
            appendLine("=== PROJECT ZOMBOID KNOWLEDGE RAG (${targetVersion.labelAr}) ===")
            appendLine("File: $filePath ($role)")
            scored.forEachIndexed { idx, c ->
                appendLine("[#${idx + 1} | ${c.entry.versionScope.labelAr} | ${c.entry.sourceName} | ${c.entry.lastUpdatedDate}] ${c.entry.titleEn}")
                appendLine("Rule: ${c.entry.summaryAr}")
                appendLine("Spec: ${c.entry.technicalDetail}")
            }
            if (diffs.isNotEmpty()) {
                appendLine("B41 vs B42 Compatibility Alerts:")
                diffs.forEach { d -> appendLine("- ${d.symbolOrPattern}: ${d.migrationNoteAr}") }
            }
            appendLine("RAG Confidence: ${(confidence * 100).toInt()}% | Anti-Hallucination Notice: $notice")
        }

        return RagQueryResult(
            query = snippetOrQuery.take(200),
            targetVersion = targetVersion,
            fileRoleAr = role,
            chunks = scored,
            matchingApiDiffs = diffs,
            confidenceScore = confidence,
            requiresUserSourceVerification = needsCheck,
            antiHallucinationNoticeAr = notice,
            promptContextBlock = promptBlock
        )
    }

    private fun detectUnverifiedCustomApiSymbols(code: String): List<String> {
        if (!code.contains("(") && !code.contains("Events.")) return emptyList()
        val knownPrefixes = setOf(
            "getText", "getTextOrNull", "getPlayer", "getSpecificPlayer", "getWorld", "getGameTime",
            "getCore", "getSandboxOptions", "print", "require", "pairs", "ipairs", "table", "string",
            "math", "tonumber", "tostring", "type", "instanceof", "luautils", "Events", "ISPanel",
            "ISCollapsableWindow", "ISToolTip", "ISTimedActionQueue", "SandboxVars", "TraitFactory",
            "ProfessionFactory", "RecordedMedia", "Translator", "JSONObject", "UI_EN", "Tooltip_EN"
        )
        val out = mutableListOf<String>()
        Regex("""\b([A-Za-z_][A-Za-z0-9_]{4,})\s*\(""").findAll(code).forEach { m ->
            val fn = m.groupValues[1]
            if (fn !in knownPrefixes && !fn.startsWith("local") && !fn.startsWith("function") &&
                !fn.startsWith("get") && !fn.startsWith("set") && !fn.startsWith("is")
            ) {
                if (code.contains("Events.") && fn.contains("Unknown", ignoreCase = true) ||
                    fn.contains("Fake", ignoreCase = true) ||
                    fn.contains("Experimental", ignoreCase = true)
                ) {
                    out.add(fn)
                }
            }
        }
        return out.distinct()
    }

    private fun tokenize(input: String): List<String> =
        input.lowercase(Locale.ROOT)
            .split(TOKEN_SPLIT)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
}
