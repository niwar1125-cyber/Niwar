package com.example.core.dev

import java.io.File
import java.nio.charset.StandardCharsets

enum class BreakingSeverity(val labelAr: String, val blocksAutoApply: Boolean) {
    LOW("منخفضة", false),
    MEDIUM("متوسطة", false),
    HIGH("عالية — يتطلب موافقة", true),
    CRITICAL("حرجة — خطر كسر التوافق", true)
}

data class BreakingChangeItem(
    val filePath: String,
    val severity: BreakingSeverity,
    val categoryAr: String,
    val symbolName: String,
    val impactedFiles: List<String>,
    val detailAr: String
)

data class BreakingChangeReport(
    val items: List<BreakingChangeItem>,
    val maxSeverity: BreakingSeverity?,
    val requiresUserApproval: Boolean,
    val summaryAr: String
)

data class UnintendedFileChange(
    val filePath: String,
    val changeType: String, // MODIFIED, ADDED, DELETED, UNREQUESTED_SCOPE
    val addedLines: Int,
    val removedLines: Int,
    val modifiedFunctions: List<String>,
    val isRequestedTarget: Boolean,
    val isRisky: Boolean,
    val diffPreview: String
)

data class UnintendedChangeReport(
    val changes: List<UnintendedFileChange>,
    val unrequestedCount: Int,
    val riskyCount: Int,
    val summaryAr: String
)

data class ProtectedContentMatch(
    val kind: String,
    val token: String
)

data class ProtectedContentAudit(
    val detectedTokens: List<ProtectedContentMatch>,
    val missingAfterEdit: List<ProtectedContentMatch>,
    val intact: Boolean,
    val summaryAr: String
)

enum class RepairConfidenceVerdict(val labelAr: String) {
    CONFIRMED_FIXED("مؤكد الإصلاح"),
    NEEDS_REVIEW("يحتاج مراجعة"),
    FAILED_OR_REGRESSION("فشل أو أحدث تراجعاً")
}

data class RepairConfidenceReport(
    val targetPath: String,
    val originalErrorAr: String,
    val detectionReasonAr: String,
    val diffPreview: String,
    val verificationChecks: List<Pair<String, Boolean>>,
    val verdict: RepairConfidenceVerdict,
    val summaryAr: String
)

/**
 * Breaking Change Detector, Unintended Change Detector, Protected Content Detector,
 * and Repair Confidence Evidence Evaluator.
 */
object ChangeSafetyAndProtectionEngine {

    private val LUA_FUNC_REGEX = Regex("""(?m)^(?:local\s+)?function\s+([A-Za-z_][A-Za-z0-9_.:]*)\s*\(""")
    private val KT_FUNC_REGEX = Regex("""(?m)\bfun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
    private val KEY_ASSIGN_REGEX = Regex("""(?m)^\s*([A-Za-z_][A-Za-z0-9_.\-]{2,})\s*=\s*""")
    private val JSON_KEY_REGEX = Regex(""""([A-Za-z_][A-Za-z0-9_.\-]{1,})"\s*:""")
    private val VAR_DECL_REGEX = Regex("""(?m)^\s*(?:local\s+|val\s+|var\s+|const\s+)([A-Za-z_][A-Za-z0-9_]*)\s*=""")

    private val CRITICAL_FILENAMES = setOf("mod.info", "language.txt", "package.json", "androidmanifest.xml", "build.gradle.kts")

    private val PROTECTED_PATTERNS = listOf(
        "PLACEHOLDER" to Regex("""%(?:\d+\$)?[+#0\- ]*(?:\d+|\*)?(?:\.(?:\d+|\*))?[sdifouxXcFeEgGaA]|\{\d+\}|\{[A-Za-z_][\w.\-]*\}|\$\{[A-Za-z_][\w.\-]*\}"""),
        "TAG_OR_COLOR" to Regex("""</?[A-Za-z_][A-Za-z0-9_=:.,#\-]*>|\\n|\\t"""),
        "GAME_ID" to Regex("""\b(?:Base|IGUI|UI|Tooltip|ContextMenu|ItemName|Recipe|Moodles|Sandbox)_[A-Za-z0-9_]+\b|\bBase\.[A-Za-z0-9_]+\b"""),
        "LUA_EVENT_OR_HOOK" to Regex("""\bEvents\.[A-Za-z0-9_]+\.(?:Add|Remove)\b"""),
        "URL" to Regex("""https?://[^\s"'<>]+"""),
        "FILE_PATH" to Regex("""(?:media/[A-Za-z0-9_./\-]+|[A-Za-z0-9_\-]+/[A-Za-z0-9_./\-]+\.[A-Za-z]{2,5})""")
    )

    fun extractFunctions(content: String): Set<String> {
        val out = linkedSetOf<String>()
        LUA_FUNC_REGEX.findAll(content).forEach { out.add(it.groupValues[1]) }
        KT_FUNC_REGEX.findAll(content).forEach { out.add(it.groupValues[1]) }
        return out
    }

    fun extractKeysAndIds(content: String): Set<String> {
        val out = linkedSetOf<String>()
        KEY_ASSIGN_REGEX.findAll(content).forEach { out.add(it.groupValues[1]) }
        JSON_KEY_REGEX.findAll(content).forEach { out.add(it.groupValues[1]) }
        return out
    }

    fun extractVariables(content: String): Set<String> {
        val out = linkedSetOf<String>()
        VAR_DECL_REGEX.findAll(content).forEach { out.add(it.groupValues[1]) }
        return out
    }

    fun detectBreakingChanges(
        targetPath: String,
        beforeContent: String,
        afterContent: String,
        workspaceFiles: Map<String, String> = emptyMap(),
        protectedSymbols: Set<String> = emptySet()
    ): BreakingChangeReport {
        val items = mutableListOf<BreakingChangeItem>()

        if (afterContent.isBlank() && beforeContent.isNotBlank()) {
            val isCrit = File(targetPath).name.lowercase() in CRITICAL_FILENAMES
            items.add(
                BreakingChangeItem(
                    filePath = targetPath,
                    severity = if (isCrit) BreakingSeverity.CRITICAL else BreakingSeverity.HIGH,
                    categoryAr = "حذف أو تفريغ ملف",
                    symbolName = targetPath,
                    impactedFiles = workspaceFiles.filter { it.key != targetPath && it.value.contains(File(targetPath).nameWithoutExtension) }.keys.toList(),
                    detailAr = "سيتم تفريغ الملف بالكامل مما يكسر المشروع أو التوافق."
                )
            )
        }

        val beforeFuncs = extractFunctions(beforeContent)
        val afterFuncs = extractFunctions(afterContent)
        val removedFuncs = beforeFuncs - afterFuncs
        for (fn in removedFuncs) {
            val shortName = fn.substringAfterLast('.').substringAfterLast(':')
            val callers = workspaceFiles.filter { (path, txt) ->
                path != targetPath && Regex("""\b${Regex.escape(shortName)}\b""").containsMatchIn(txt)
            }.keys.toList()
            val isProt = fn in protectedSymbols || shortName in protectedSymbols
            val sev = when {
                isProt || callers.isNotEmpty() -> BreakingSeverity.CRITICAL
                else -> BreakingSeverity.HIGH
            }
            items.add(
                BreakingChangeItem(
                    filePath = targetPath,
                    severity = sev,
                    categoryAr = if (isProt) "حذف دالة محمية بنص المطور" else "حذف أو تغيير اسم دالة",
                    symbolName = fn,
                    impactedFiles = callers,
                    detailAr = "الدالة ($fn) كانت موجودة قبل التعديل وأُزيلت؛ تستخدمها ${callers.size} ملفات أخرى."
                )
            )
        }

        val beforeVars = extractVariables(beforeContent)
        val afterVars = extractVariables(afterContent)
        for (v in (beforeVars - afterVars)) {
            val usedElsewhere = workspaceFiles.filter { (path, txt) ->
                path != targetPath && Regex("""\b${Regex.escape(v)}\b""").containsMatchIn(txt)
            }.keys.toList()
            if (usedElsewhere.isNotEmpty() || v in protectedSymbols) {
                items.add(
                    BreakingChangeItem(
                        filePath = targetPath,
                        severity = BreakingSeverity.HIGH,
                        categoryAr = "تغيير/حذف متغير مرتبط",
                        symbolName = v,
                        impactedFiles = usedElsewhere,
                        detailAr = "المتغير ($v) اختفى بعد التعديل ومرتبط بـ ${usedElsewhere.size} ملفاً."
                    )
                )
            }
        }

        val beforeKeys = extractKeysAndIds(beforeContent)
        val afterKeys = extractKeysAndIds(afterContent)
        val removedKeys = beforeKeys - afterKeys
        if (removedKeys.isNotEmpty()) {
            removedKeys.take(12).forEach { key ->
                val refs = workspaceFiles.filter { it.key != targetPath && it.value.contains(key) }.keys.toList()
                val sev = if (refs.isNotEmpty() || key.contains("_")) BreakingSeverity.HIGH else BreakingSeverity.MEDIUM
                items.add(
                    BreakingChangeItem(
                        filePath = targetPath,
                        severity = sev,
                        categoryAr = "تغيير معرّف أو بنية بيانات (Schema/Key)",
                        symbolName = key,
                        impactedFiles = refs,
                        detailAr = "المفتاح/المعرّف ($key) تغيّر أو حُذف مما قد يمنع قراءة الترجمة أو الإعدادات."
                    )
                )
            }
        }

        val maxSev = items.maxByOrNull { it.severity.ordinal }?.severity
        val needsApproval = items.any { it.severity.blocksAutoApply }
        val summary = if (items.isEmpty()) {
            "لم تُرصد تغييرات خارقة (Breaking Changes) في $targetPath."
        } else {
            "رُصدت ${items.size} تغييرات حساسة (أعلى خطورة: ${maxSev?.labelAr}). ${if (needsApproval) "ممنوع التطبيق التلقائي دون موافقة صريحة." else ""}"
        }
        return BreakingChangeReport(
            items = items,
            maxSeverity = maxSev,
            requiresUserApproval = needsApproval,
            summaryAr = summary
        )
    }

    fun detectUnintendedChanges(
        beforeFiles: Map<String, String>,
        afterFiles: Map<String, String>,
        requestedTargetPaths: Set<String>
    ): UnintendedChangeReport {
        val allPaths = (beforeFiles.keys + afterFiles.keys).sorted()
        val changes = mutableListOf<UnintendedFileChange>()

        for (path in allPaths) {
            val before = beforeFiles[path]
            val after = afterFiles[path]
            if (before == after) continue

            val isRequested = requestedTargetPaths.isEmpty() || path in requestedTargetPaths
            when {
                before == null && after != null -> {
                    changes.add(
                        UnintendedFileChange(
                            filePath = path,
                            changeType = if (isRequested) "ADDED" else "UNREQUESTED_ADDED",
                            addedLines = after.lines().size,
                            removedLines = 0,
                            modifiedFunctions = extractFunctions(after).toList(),
                            isRequestedTarget = isRequested,
                            isRisky = !isRequested,
                            diffPreview = "+ ملف مضاف (${after.lines().size} سطراً)"
                        )
                    )
                }
                before != null && after == null -> {
                    changes.add(
                        UnintendedFileChange(
                            filePath = path,
                            changeType = "DELETED",
                            addedLines = 0,
                            removedLines = before.lines().size,
                            modifiedFunctions = extractFunctions(before).toList(),
                            isRequestedTarget = isRequested,
                            isRisky = true,
                            diffPreview = "- حُذف الملف (${before.lines().size} سطراً)"
                        )
                    )
                }
                before != null && after != null -> {
                    val bLines = before.lines()
                    val aLines = after.lines()
                    val bSet = bLines.toSet()
                    val aSet = aLines.toSet()
                    val added = aLines.count { it !in bSet }
                    val removed = bLines.count { it !in aSet }
                    val modFuncs = ((extractFunctions(before) - extractFunctions(after)) +
                        (extractFunctions(after) - extractFunctions(before))).distinct().toList()
                    val previewLines = buildList {
                        bLines.filter { it !in aSet }.take(5).forEach { add("- $it") }
                        aLines.filter { it !in bSet }.take(5).forEach { add("+ $it") }
                    }
                    val protAudit = verifyProtectedContent(before, after)
                    val risky = !isRequested || !protAudit.intact || (removed > added + 5 && File(path).name.lowercase() in CRITICAL_FILENAMES)
                    changes.add(
                        UnintendedFileChange(
                            filePath = path,
                            changeType = if (isRequested) "MODIFIED" else "UNREQUESTED_SCOPE",
                            addedLines = added,
                            removedLines = removed,
                            modifiedFunctions = modFuncs,
                            isRequestedTarget = isRequested,
                            isRisky = risky,
                            diffPreview = previewLines.joinToString("\n").ifBlank { "تعديل طفيف في الترتيب/المسافات" }
                        )
                    )
                }
            }
        }

        val unreq = changes.count { !it.isRequestedTarget }
        val risky = changes.count { it.isRisky }
        val summary = if (changes.isEmpty()) {
            "لا توجد أي تغييرات غير مقصودة بين الحالتين."
        } else {
            "تغيّر ${changes.size} ملفاً (${unreq} خارج النطاق المطلوب، $risky تعديلاً عالي الخطورة)."
        }
        return UnintendedChangeReport(
            changes = changes,
            unrequestedCount = unreq,
            riskyCount = risky,
            summaryAr = summary
        )
    }

    fun detectProtectedContent(text: String): List<ProtectedContentMatch> {
        val found = linkedSetOf<ProtectedContentMatch>()
        for ((kind, regex) in PROTECTED_PATTERNS) {
            regex.findAll(text).forEach { m ->
                found.add(ProtectedContentMatch(kind = kind, token = m.value))
            }
        }
        return found.toList()
    }

    fun verifyProtectedContent(before: String, after: String): ProtectedContentAudit {
        val detected = detectProtectedContent(before)
        val missing = detected.filter { match -> !after.contains(match.token) }
        val intact = missing.isEmpty()
        val summary = if (intact) {
            "جميع العناصر التقنية والمحمية (${detected.size}) بقيت سليمة تماماً."
        } else {
            "تحذير: فُقد أو تغيّر ${missing.size} عنصر محمي (${missing.take(4).joinToString { it.token }})."
        }
        return ProtectedContentAudit(
            detectedTokens = detected,
            missingAfterEdit = missing,
            intact = intact,
            summaryAr = summary
        )
    }

    fun buildRepairConfidenceEvidence(
        targetPath: String,
        originalErrorAr: String,
        detectionReasonAr: String,
        beforeContent: String,
        afterContent: String,
        checks: List<Pair<String, Boolean>>
    ): RepairConfidenceReport {
        val bLines = beforeContent.lines()
        val aLines = afterContent.lines()
        val diff = buildString {
            val maxPreview = maxOf(bLines.size, aLines.size).coerceAtMost(80)
            for (i in 0 until maxPreview) {
                val bl = bLines.getOrNull(i)
                val al = aLines.getOrNull(i)
                if (bl != al) {
                    if (bl != null) appendLine("- [L${i + 1}] $bl")
                    if (al != null) appendLine("+ [L${i + 1}] $al")
                }
            }
        }.trim().ifBlank { "لم تتغير أسطر نصية." }

        val allPassed = checks.isNotEmpty() && checks.all { it.second }
        val anyFailed = checks.any { !it.second }
        val verdict = when {
            allPassed -> RepairConfidenceVerdict.CONFIRMED_FIXED
            anyFailed -> RepairConfidenceVerdict.FAILED_OR_REGRESSION
            else -> RepairConfidenceVerdict.NEEDS_REVIEW
        }
        val passedCnt = checks.count { it.second }
        return RepairConfidenceReport(
            targetPath = targetPath,
            originalErrorAr = originalErrorAr,
            detectionReasonAr = detectionReasonAr,
            diffPreview = diff,
            verificationChecks = checks,
            verdict = verdict,
            summaryAr = "${verdict.labelAr}: اجتاز $passedCnt/${checks.size} فحصاً فعلياً بعد الإصلاح."
        )
    }
}
