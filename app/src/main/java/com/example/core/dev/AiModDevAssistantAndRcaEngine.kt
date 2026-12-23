package com.example.core.dev

import com.example.core.ai.FirebaseAiService
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.XmlModParser
import com.example.data.local.ModFileEntity
import com.example.data.local.OperationRecordEntity
import kotlinx.coroutines.CancellationException
import java.io.File
import java.nio.charset.StandardCharsets

data class SymbolSearchHit(
    val filePath: String,
    val lineNumber: Int,
    val symbolName: String,
    val snippet: String,
    val kind: String // FUNCTION, VARIABLE, KEY_OR_ID, REFERENCE
)

data class ProposedCodeEdit(
    val targetFilePath: String,
    val userGoalAr: String,
    val explanationAr: String,
    val fileRoleAr: String,
    val impactedComponents: List<String>,
    val originalContent: String,
    val proposedContent: String,
    val diffPreview: String,
    val breakingChangeReport: BreakingChangeReport,
    val protectedContentAudit: ProtectedContentAudit,
    val developerConstraintWarnings: List<String>,
    val usedCloudAi: Boolean,
    val aiModelOrEngine: String,
    val aiNoticeAr: String? = null
)

data class AppliedCodeEditOutcome(
    val targetFilePath: String,
    val backupFilePath: String,
    val applied: Boolean,
    val blockedByBreakingRule: Boolean,
    val newBugsDetected: List<String>,
    val confidenceReport: RepairConfidenceReport
)

enum class RootCauseCertainty(val labelAr: String) {
    CONFIRMED_CAUSE("سبب مؤكد"),
    PROBABLE_CAUSE("سبب محتمل")
}

data class RootCauseReport(
    val rootErrorLine: String,
    val cascadingErrors: List<String>,
    val responsibleFile: String?,
    val responsibleFunction: String?,
    val triggeringOperation: String?,
    val certainty: RootCauseCertainty,
    val explanationAr: String,
    val suggestedFixAr: String,
    val secondaryRegressionRiskAr: String
)

/**
 * AI Mod Development Assistant (static + Firebase AI Logic Gemini) & Root Cause Analysis Engine.
 * Never auto-applies destructive/breaking changes without explicit user confirmation,
 * always creates backups before writing, and checks post-edit syntax + regressions.
 */
object AiModDevAssistantAndRcaEngine {

    fun searchSymbolsAcrossProject(
        workspaceDir: File,
        files: List<ModFileEntity>,
        query: String
    ): List<SymbolSearchHit> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val hits = mutableListOf<SymbolSearchHit>()

        for (mf in files) {
            val f = File(originalRoot, mf.relativePath)
            if (!f.exists() || !f.isFile || f.length() > 1024 * 1024L) continue
            val lines = runCatching { f.readLines(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            lines.forEachIndexed { idx, line ->
                if (line.contains(q, ignoreCase = true)) {
                    val trimmed = line.trim()
                    val kind = when {
                        Regex("""\b(?:function|fun|def)\b""").containsMatchIn(trimmed) -> "FUNCTION"
                        Regex("""^\s*(?:local|val|var|const)\b""").containsMatchIn(trimmed) -> "VARIABLE"
                        trimmed.contains("=") || trimmed.contains(":") -> "KEY_OR_ID"
                        else -> "REFERENCE"
                    }
                    hits.add(
                        SymbolSearchHit(
                            filePath = mf.relativePath,
                            lineNumber = idx + 1,
                            symbolName = q,
                            snippet = trimmed.take(140),
                            kind = kind
                        )
                    )
                    if (hits.size >= 150) return hits
                }
            }
        }
        return hits
    }

    fun explainFileStatically(
        filePath: String,
        content: String,
        intentReport: DeveloperIntentReport? = null
    ): Pair<String, String> {
        val funcs = ChangeSafetyAndProtectionEngine.extractFunctions(content)
        val vars = ChangeSafetyAndProtectionEngine.extractVariables(content)
        val keys = ChangeSafetyAndProtectionEngine.extractKeysAndIds(content)
        val ext = File(filePath).extension.lowercase()
        val lower = filePath.lowercase()

        val role = when {
            lower.endsWith("mod.info") -> "ملف تعريف المود وبيانات التعريف والاعتماديات"
            lower.contains("/translate/") || lower.endsWith(".po") -> "ملف ترجمة ولغة لنصوص الواجهة أو الحوارات"
            lower.contains("/client/") -> "كود واجهة المستخدم وأحداث العميل (Client Side)"
            lower.contains("/server/") -> "منطق الخادم والأحداث المشتركة (Server Side)"
            lower.contains("/shared/") -> "منطق مشترك أو تعريفات عناصر بين العميل والخادم"
            ext == "lua" -> "سكربت Lua لمنطق المود أو الأحداث"
            ext == "json" -> "ملف بيانات وإعدادات JSON"
            ext == "xml" -> "ملف تعريفات أو واجهة XML"
            ext == "kt" || ext == "java" -> "ملف شيفرة برمجية Kotlin/Java"
            else -> "ملف مشروع (${ext.uppercase()})"
        }

        val protectedOverlap = intentReport?.protectedFunctionsOrSymbols?.filter { sym ->
            sym in funcs || content.contains(sym)
        }.orEmpty()

        val explanation = buildString {
            appendLine("الدور المعماري: $role")
            appendLine("عدد الأسطر: ${content.lines().size} | دوال مكتشفة: ${funcs.size} | متغيرات: ${vars.size} | مفاتيح/معرّفات: ${keys.size}")
            if (funcs.isNotEmpty()) appendLine("أبرز الدوال: ${funcs.take(8).joinToString(", ")}")
            if (keys.isNotEmpty()) appendLine("أبرز المفاتيح: ${keys.take(8).joinToString(", ")}")
            if (protectedOverlap.isNotEmpty()) {
                appendLine("تنبيه تعليمات المطور: يحتوي رموزاً محمية (${protectedOverlap.joinToString(", ")}).")
            }
        }.trim()
        return role to explanation
    }

    suspend fun proposeAssistedCodeEdit(
        workspaceDir: File,
        files: List<ModFileEntity>,
        targetFilePath: String,
        userRequest: String,
        explicitProposedContent: String? = null,
        useCloudGemini: Boolean = true
    ): ProposedCodeEdit {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val targetFile = File(originalRoot, targetFilePath)
        require(targetFile.exists() && targetFile.isFile) { "الملف المطلوب غير موجود: $targetFilePath" }
        val originalContent = targetFile.readText(StandardCharsets.UTF_8)

        val intentReport = DeveloperIntentAndDocEngine.analyzeIntent(workspaceDir, files)
        val workspaceTextMap = buildMap<String, String> {
            files.take(120).forEach { mf ->
                val f = File(originalRoot, mf.relativePath)
                if (f.exists() && f.isFile && f.length() < 256 * 1024L) {
                    runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull()?.let { put(mf.relativePath, it) }
                }
            }
        }

        val (staticRole, staticExplanation) = explainFileStatically(targetFilePath, originalContent, intentReport)
        var explanation = staticExplanation
        var fileRole = staticRole
        var impacts = emptyList<String>()
        var candidateContent = explicitProposedContent ?: originalContent
        var usedCloud = false
        var modelUsed = "Static AST/Lua/Data Analyzer"
        var notice: String? = null

        if (explicitProposedContent == null && useCloudGemini) {
            val aiRes = try {
                FirebaseAiService.analyzeAndSuggestCodeEdit(
                    filePath = targetFilePath,
                    fileContent = originalContent,
                    userRequest = userRequest,
                    developerConstraints = intentReport.constraintRulesForRepair
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val aiVal = aiRes.getOrNull()
            if (aiVal != null) {
                usedCloud = true
                modelUsed = aiVal.modelUsed
                explanation = aiVal.explanationAr.ifBlank { staticExplanation }
                fileRole = aiVal.fileRoleAr.ifBlank { staticRole }
                impacts = aiVal.impactedComponents
                if (!aiVal.suggestedReplacementCode.isNullOrBlank()) {
                    candidateContent = aiVal.suggestedReplacementCode
                }
            } else {
                val err = aiRes.exceptionOrNull()?.message.orEmpty()
                notice = "تعذر الاتصال السحابي بـ Gemini (${err.take(90)}); تم التحليل عبر المحلل الساكن المحلي."
                // Deterministic local auto-repair suggestion if user asks to fix/repair syntax
                if (userRequest.contains("fix", ignoreCase = true) ||
                    userRequest.contains("repair", ignoreCase = true) ||
                    userRequest.contains("إصلاح")
                ) {
                    val repaired = LuaCodeRepairEngine.inspectProjectCode(originalRoot, listOf(targetFilePath))
                    if (repaired.issues.isNotEmpty()) {
                        impacts = repaired.issues.map { "${it.type.labelAr}: ${it.descriptionAr}" }
                    }
                }
            }
        }

        val breakingReport = ChangeSafetyAndProtectionEngine.detectBreakingChanges(
            targetPath = targetFilePath,
            beforeContent = originalContent,
            afterContent = candidateContent,
            workspaceFiles = workspaceTextMap,
            protectedSymbols = intentReport.protectedFunctionsOrSymbols.toSet()
        )
        val protAudit = ChangeSafetyAndProtectionEngine.verifyProtectedContent(originalContent, candidateContent)
        val diff = buildUnifiedLineDiff(originalContent, candidateContent)

        val constraintWarnings = intentReport.developerWarnings.filter { w ->
            w.startsWith(targetFilePath) || intentReport.protectedFunctionsOrSymbols.any { sym -> originalContent.contains(sym) }
        }

        return ProposedCodeEdit(
            targetFilePath = targetFilePath,
            userGoalAr = userRequest,
            explanationAr = explanation,
            fileRoleAr = fileRole,
            impactedComponents = impacts,
            originalContent = originalContent,
            proposedContent = candidateContent,
            diffPreview = diff,
            breakingChangeReport = breakingReport,
            protectedContentAudit = protAudit,
            developerConstraintWarnings = constraintWarnings,
            usedCloudAi = usedCloud,
            aiModelOrEngine = modelUsed,
            aiNoticeAr = notice
        )
    }

    fun applyApprovedCodeEdit(
        workspaceDir: File,
        proposal: ProposedCodeEdit,
        userExplicitlyApprovedBreaking: Boolean = false
    ): AppliedCodeEditOutcome {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val targetFile = File(originalRoot, proposal.targetFilePath)
        require(targetFile.exists()) { "الملف غير موجود: ${proposal.targetFilePath}" }

        if (proposal.breakingChangeReport.requiresUserApproval && !userExplicitlyApprovedBreaking) {
            val blockedConfidence = ChangeSafetyAndProtectionEngine.buildRepairConfidenceEvidence(
                targetPath = proposal.targetFilePath,
                originalErrorAr = proposal.userGoalAr,
                detectionReasonAr = "محجوب بواسطة كاشف التغييرات الخارقة",
                beforeContent = proposal.originalContent,
                afterContent = proposal.originalContent,
                checks = listOf("فحص منع التغييرات الخارقة دون موافقة" to false)
            )
            return AppliedCodeEditOutcome(
                targetFilePath = proposal.targetFilePath,
                backupFilePath = "",
                applied = false,
                blockedByBreakingRule = true,
                newBugsDetected = listOf(proposal.breakingChangeReport.summaryAr),
                confidenceReport = blockedConfidence
            )
        }

        val backupsDir = File(workspaceDir, "backups/code_assistant").apply { mkdirs() }
        val backupFile = File(backupsDir, "${System.currentTimeMillis()}_${targetFile.name}.bak")
        backupFile.writeText(proposal.originalContent, StandardCharsets.UTF_8)

        targetFile.writeText(proposal.proposedContent, StandardCharsets.UTF_8)

        // Post-edit checks for regressions or syntax errors
        val checks = mutableListOf<Pair<String, Boolean>>()
        val newBugs = mutableListOf<String>()

        checks.add("سلامة العناصر المحمية" to proposal.protectedContentAudit.intact)
        if (!proposal.protectedContentAudit.intact) {
            newBugs.add(proposal.protectedContentAudit.summaryAr)
        }

        val ext = targetFile.extension.lowercase()
        when (ext) {
            "json" -> {
                val valid = JsonModParser.validateSyntax(proposal.proposedContent).isSuccess
                checks.add("صلاحية بنية JSON بعد التعديل" to valid)
                if (!valid) newBugs.add("خطأ صياغة JSON بعد تطبيق التعديل.")
            }
            "xml" -> {
                val valid = XmlModParser.validateSyntax(proposal.proposedContent).isSuccess
                checks.add("صلاحية بنية XML بعد التعديل" to valid)
                if (!valid) newBugs.add("خطأ صياغة XML بعد تطبيق التعديل.")
            }
            "lua" -> {
                val luaSyntaxOk = LuaParser.validateSyntax(proposal.proposedContent).isSuccess
                val analysis = LuaCodeRepairEngine.inspectProjectCode(originalRoot, listOf(proposal.targetFilePath))
                val syntaxIssues = analysis.issues.filter {
                    it.type == CodeIssueType.LUA_SYNTAX_ERROR || it.type == CodeIssueType.CORRUPT_TEXT
                }
                val syntaxOk = luaSyntaxOk && syntaxIssues.isEmpty()
                checks.add("سلامة كود Lua وبنية الجداول" to syntaxOk)
                if (!luaSyntaxOk) newBugs.add("خطأ صياغة Lua في الكود المعدّل.")
                syntaxIssues.forEach { newBugs.add("${it.type.labelAr}: ${it.descriptionAr}") }
            }
            else -> {
                checks.add("كتابة الملف بنجاح" to (targetFile.exists() && targetFile.readText(StandardCharsets.UTF_8) == proposal.proposedContent))
            }
        }

        val confidence = ChangeSafetyAndProtectionEngine.buildRepairConfidenceEvidence(
            targetPath = proposal.targetFilePath,
            originalErrorAr = proposal.userGoalAr,
            detectionReasonAr = "تحقق بعد تطبيق تعديل المساعد الذكي (${proposal.aiModelOrEngine})",
            beforeContent = proposal.originalContent,
            afterContent = proposal.proposedContent,
            checks = checks
        )

        return AppliedCodeEditOutcome(
            targetFilePath = proposal.targetFilePath,
            backupFilePath = backupFile.absolutePath,
            applied = true,
            blockedByBreakingRule = false,
            newBugsDetected = newBugs,
            confidenceReport = confidence
        )
    }

    fun analyzeRootCause(
        errorTraceText: String,
        files: List<ModFileEntity>,
        recentOperations: List<OperationRecordEntity> = emptyList()
    ): RootCauseReport {
        val lines = errorTraceText.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            return RootCauseReport(
                rootErrorLine = "لا يوجد سجل أخطاء للتحليل.",
                cascadingErrors = emptyList(),
                responsibleFile = null,
                responsibleFunction = null,
                triggeringOperation = null,
                certainty = RootCauseCertainty.PROBABLE_CAUSE,
                explanationAr = "أدخل نص السجل أو مخرجات التتبع لعزل السبب الجذري.",
                suggestedFixAr = "ألصق مخرجات Console أو Stack Trace.",
                secondaryRegressionRiskAr = "غير محدد"
            )
        }

        // Prefer the deepest "Caused by:" in JVM stacks or earliest "ERROR:" / syntax failure in Lua/PZ logs
        val causedBy = lines.lastOrNull { it.startsWith("Caused by:", ignoreCase = true) }
        val earliestSyntaxOrMissing = lines.firstOrNull { l ->
            l.contains("syntax", ignoreCase = true) ||
                l.contains("unexpected symbol", ignoreCase = true) ||
                l.contains("nil", ignoreCase = true) ||
                l.contains("FileNotFound", ignoreCase = true) ||
                l.contains("JSONException", ignoreCase = true) ||
                l.contains("SAXParseException", ignoreCase = true) ||
                l.contains("ParseException", ignoreCase = true)
        }
        val firstError = lines.firstOrNull {
            it.contains("ERROR", ignoreCase = true) ||
                it.contains("Exception", ignoreCase = true) ||
                it.contains("STACK TRACE", ignoreCase = true)
        }

        val rootLine = causedBy ?: earliestSyntaxOrMissing ?: firstError ?: lines.first()
        val cascading = lines.filter { it != rootLine && (it.startsWith("at ") || it.contains("ERROR", ignoreCase = true) || it.contains("function:", ignoreCase = true) || it.contains("called", ignoreCase = true)) }.take(12)

        val filePattern = Regex("""([A-Za-z0-9_.\-/\\]+\.(?:lua|json|xml|txt|kt|java|ini|yaml|yml|properties))""")
        val rootFiles = filePattern.findAll(rootLine).map { it.groupValues[1].replace('\\', '/') }.toList()
        val mentionedFiles = filePattern.findAll(errorTraceText).map { it.groupValues[1].replace('\\', '/') }.toList()
        val matchFromList = { candidates: List<String> ->
            files.firstOrNull { mf ->
                candidates.any { m -> mf.relativePath.endsWith(m, ignoreCase = true) || mf.relativePath.contains(File(m).name, ignoreCase = true) }
            }?.relativePath ?: candidates.firstOrNull()
        }
        val matchedProjectFile = if (rootFiles.isNotEmpty()) matchFromList(rootFiles) else matchFromList(mentionedFiles)

        val funcMatch = Regex("""(?:function:\s*|at\s+[A-Za-z0-9_.]+\.)([A-Za-z0-9_]+)""").find(errorTraceText)
        val respFunc = funcMatch?.groupValues?.getOrNull(1)

        val triggeringOp = recentOperations.firstOrNull { op ->
            !op.reverted && (op.causedError || (matchedProjectFile != null && op.targetPath.contains(File(matchedProjectFile).name, ignoreCase = true)))
        }

        val certainty = if (matchedProjectFile != null && (causedBy != null || earliestSyntaxOrMissing != null || triggeringOp != null)) {
            RootCauseCertainty.CONFIRMED_CAUSE
        } else {
            RootCauseCertainty.PROBABLE_CAUSE
        }

        val suggestedFix = when {
            rootLine.contains("JSON", ignoreCase = true) -> "أصلح الفواصل أو علامات التنصيص في ملف JSON (${matchedProjectFile ?: "المتأثر"}) ثم تحقق عبر المحقق البنيوي."
            rootLine.contains("unexpected symbol", ignoreCase = true) || rootLine.contains("syntax", ignoreCase = true) ->
                "افحص إغلاق الأقواس أو علامات التنصيص و`end` في (${matchedProjectFile ?: "ملف Lua"}) باستخدام محرك إصلاح الكود."
            rootLine.contains("nil", ignoreCase = true) ->
                "تحقق من وجود الكائن/المفتاح قبل استدعائه في الدالة (${respFunc ?: "غير محددة"}) أو استعادة المفتاح المفقود."
            rootLine.contains("FileNotFound", ignoreCase = true) ->
                "استخدم محرك إعادة بناء المشروع لاسترجاع الملف المفقود أو تصحيح مساره."
            else -> "افحص السطر الجذري داخل (${matchedProjectFile ?: "السجل"}) وتأكد من التراجع عن آخر تعديل مسبب إن وُجد."
        }

        return RootCauseReport(
            rootErrorLine = rootLine,
            cascadingErrors = cascading,
            responsibleFile = matchedProjectFile,
            responsibleFunction = respFunc,
            triggeringOperation = triggeringOp?.let { "${it.operationType}: ${it.summaryAr} (${it.targetPath})" },
            certainty = certainty,
            explanationAr = "عُزل الخطأ الجذري الأول عن ${cascading.size} أخطاء لاحقة ناتجة عنه في السلسلة.",
            suggestedFixAr = suggestedFix,
            secondaryRegressionRiskAr = if (cascading.isNotEmpty()) {
                "إصلاح السبب الجذري سيُزيل غالباً ${cascading.size} أخطاء متسلسلة تابعة؛ أعد تشغيل الاختبارات الآلية للتحقق."
            } else {
                "تأثير موضعي منخفض الاحتمال لتراجعات جانبية."
            }
        )
    }

    fun buildUnifiedLineDiff(before: String, after: String): String {
        val b = before.lines()
        val a = after.lines()
        val sb = StringBuilder()
        val max = maxOf(b.size, a.size).coerceAtMost(120)
        for (i in 0 until max) {
            val bl = b.getOrNull(i)
            val al = a.getOrNull(i)
            if (bl != al) {
                if (bl != null) sb.appendLine("- L${i + 1}: $bl")
                if (al != null) sb.appendLine("+ L${i + 1}: $al")
            }
        }
        return sb.toString().trim().ifBlank { "لا توجد فروقات نصية." }
    }
}
