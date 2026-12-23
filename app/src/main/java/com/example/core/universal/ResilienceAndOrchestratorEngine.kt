package com.example.core.universal

import android.icu.text.Bidi
import com.example.core.arabic.ArabicPzShaper
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.games.GameStructureRegistry
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.LuaParser
import com.example.core.parsers.PoModParser
import com.example.core.parsers.PropertiesModParser
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.XmlModParser
import com.example.core.parsers.YamlModParser
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationMemoryEntity
import java.io.File
import java.util.Locale

// ---- 12. Pre-Translation Diagnostics Engine ----

object PreTranslationDiagnosticsEngine {
    fun execute(
        entries: List<TranslationEntryEntity>,
        encodingOutput: EncodingIntelligenceOutput,
        dependencyOutput: DependencyGraphOutput,
        bus: EngineMessageBus
    ): EngineExecutionRecord {
        val t0 = System.currentTimeMillis()
        val errors = mutableListOf<EngineError>()
        var malformedPlaceholders = 0
        for (e in entries) {
            if (e.translatedText.isNotBlank() && PlaceholderProtector.hasMismatch(e.sourceText, e.translatedText)) {
                malformedPlaceholders++
            }
        }
        if (encodingOutput.nonUtf8Count > 0) {
            errors.add(EngineError(EngineStageId.PRE_TRANSLATION_DIAGNOSTICS, code = "PRE_ENC", messageAr = "${encodingOutput.nonUtf8Count} ملف ليس UTF-8؛ يُنصح بتحويلها أولاً."))
        }
        if (malformedPlaceholders > 0) {
            errors.add(EngineError(EngineStageId.PRE_TRANSLATION_DIAGNOSTICS, code = "PRE_PH", messageAr = "$malformedPlaceholders ترجمة حالية بها تفاوت متغيرات."))
        }
        bus.publish(
            from = EngineStageId.PRE_TRANSLATION_DIAGNOSTICS,
            topic = "PRE_FLIGHT_CHECK",
            payloadSummary = "BOM=${encodingOutput.bomFilesCount}, getText_missing=${dependencyOutput.missingGetTextKeys.size}, placeholders=$malformedPlaceholders"
        )
        return EngineExecutionRecord(
            engineId = EngineStageId.PRE_TRANSLATION_DIAGNOSTICS,
            status = if (errors.isNotEmpty()) EngineExecStatus.WARNING else EngineExecStatus.SUCCESS,
            inputSummaryAr = "${entries.size} سجل + نتائج الترميز والتبعيات",
            outputSummaryAr = if (errors.isEmpty()) "البيئة جاهزة للترجمة دون عوائق." else "${errors.size} تنبيهات قبل الترجمة.",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("alerts" to "${errors.size}", "placeholderIssues" to "$malformedPlaceholders"),
            logs = errors.map { it.messageAr }.ifEmpty { listOf("لم تُرصد أي أعطال مسبقة تعرقل الترجمة.") },
            errors = errors
        )
    }
}

// ---- 13. Memory Optimization Engine ----

object MemoryOptimizationEngine {
    fun execute(
        entries: List<TranslationEntryEntity>,
        bus: EngineMessageBus
    ): Pair<MemoryOptimizationReport, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()).toDouble() / (1024.0 * 1024.0))
        val maxMb = (rt.maxMemory().toDouble() / (1024.0 * 1024.0))
        val uniqueSources = entries.map { it.sourceText }.toSet().size
        val savings = if (entries.isNotEmpty()) {
            ((entries.size - uniqueSources).toDouble() / entries.size.toDouble()) * 100.0
        } else 0.0

        val recText = if (savings >= 10.0) {
            "تكرار النصوص يوفر %.1f%% من طلبات الشبكة عبر التجميع الفعلي.".format(Locale.US, savings)
        } else {
            "توزيع الذاكرة مستقر (%.1f / %.0f MB).".format(Locale.US, usedMb, maxMb)
        }
        val report = MemoryOptimizationReport(
            usedHeapMb = usedMb,
            maxHeapMb = maxMb,
            totalEntriesCount = entries.size,
            uniqueSourceStringsCount = uniqueSources,
            deduplicationSavingsPercent = savings,
            recommendationAr = recText
        )
        bus.publish(
            from = EngineStageId.MEMORY_OPTIMIZATION,
            topic = "MEMORY_STATS",
            payloadSummary = recText
        )
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.MEMORY_OPTIMIZATION,
            status = EngineExecStatus.SUCCESS,
            inputSummaryAr = "${entries.size} سجل",
            outputSummaryAr = "الذاكرة %.1fMB · وفر التكرار %.1f%%".format(Locale.US, usedMb, savings),
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("usedMb" to "%.1f".format(Locale.US, usedMb), "dedupPct" to "%.1f".format(Locale.US, savings)),
            logs = listOf(recText)
        )
        return report to rec
    }
}

// ---- 14. Stress Testing Engine (Genuine Multi-Format Timed Benchmark) ----

object StressTestingEngine {
    fun runBenchmark(iterations: Int = 60): Pair<StressTestResult, EngineExecutionRecord> {
        val t0 = System.currentTimeMillis()
        val sampleLua = """
            UI_EN = {
                UI_Backpack_Open = "Open tactical backpack (%1${'$'}s)",
                UI_Backpack_Weight = "Weight: %1${'$'}d / %2${'$'}d",
            }
        """.trimIndent()
        val sampleJson = """{"menu": {"play": "Play Game", "exit": "Exit to Desktop"}}"""
        val sampleXml = """<resources><string name="app_title">Survival Mod</string></resources>"""
        val sampleYaml = "ui:\n  title: \"Campfire Menu\"\n  status: \"Ready to craft\""
        val samplePo = "msgid \"Bandage Wound\"\nmsgstr \"\"\n\nmsgid \"Drink Water\"\nmsgstr \"\"\n"
        val sampleProps = "item.axe.name=Fire Axe\nitem.axe.desc=Heavy chopping tool\n"

        var stringsProcessed = 0
        var allPassed = true

        for (i in 0 until iterations) {
            val l = LuaParser.extract("Translate/EN/UI_EN.txt", sampleLua, com.example.core.parsers.FileKind.TRANSLATE)
            val j = JsonModParser.extract("stress/ui.json", sampleJson)
            val x = XmlModParser.extract("stress/ui.xml", sampleXml)
            val y = YamlModParser.extract("stress/ui.yml", sampleYaml)
            val p = PoModParser.extract("stress/ui.po", samplePo)
            val pr = PropertiesModParser.extract("stress/ui.properties", sampleProps)
            stringsProcessed += l.size + j.size + x.size + y.size + p.size + pr.size

            val arSample = "حقيبة تكتيكية (%1${'$'}s) - الوزن 5"
            val unshaped = ArabicPzShaper.unshapeToStandardArabic(ArabicPzShaper.shapeArabicLetters(arSample))
            val bidi = Bidi(arSample, Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT)
            if (unshaped.isBlank() || (!bidi.isMixed && !bidi.isRightToLeft)) {
                allPassed = false
            }
        }

        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        val rate = (stringsProcessed.toDouble() / elapsed.toDouble()) * 1000.0
        val notes = "اختبار فعلي عبر 6 محللات + BiDi ($iterations دورة، $stringsProcessed نصاً خلال ${elapsed}ms بمعدل %.0f نص/ث)".format(Locale.US, rate)
        val res = StressTestResult(
            iterationsRun = iterations,
            parsersTestedCount = 6,
            stringsProcessed = stringsProcessed,
            elapsedMs = elapsed,
            stringsPerSecond = rate,
            allValidationsPassed = allPassed,
            notesAr = notes
        )
        val rec = EngineExecutionRecord(
            engineId = EngineStageId.STRESS_TESTING,
            status = if (allPassed) EngineExecStatus.SUCCESS else EngineExecStatus.FAILED,
            inputSummaryAr = "$iterations دورة × 6 محللات + BiDi",
            outputSummaryAr = notes,
            durationMs = elapsed,
            metrics = mapOf("strings" to "$stringsProcessed", "ms" to "$elapsed", "ratePerSec" to "%.0f".format(Locale.US, rate)),
            logs = listOf(notes)
        )
        return res to rec
    }
}

// ---- 15. AI Repair Agent (Safe Automated Mechanical Fixes Wrapper) ----

object AiRepairAgentEngine {
    fun executeInspection(
        workspaceDir: File,
        relativePaths: List<String>,
        resolvedArabicCode: String,
        bus: EngineMessageBus
    ): EngineExecutionRecord {
        val t0 = System.currentTimeMillis()
        val report = LuaCodeRepairEngine.inspectProjectCode(workspaceDir, relativePaths, resolvedArabicCode)
        bus.publish(
            from = EngineStageId.AI_REPAIR_AGENT,
            topic = "REPAIR_READINESS",
            payloadSummary = "مشاكل=${report.issues.size} · قابلة للإصلاح الآمن=${report.autoFixableCount}"
        )
        return EngineExecutionRecord(
            engineId = EngineStageId.AI_REPAIR_AGENT,
            status = if (report.issues.any { it.severity == com.example.core.code.CodeIssueSeverity.ERROR }) EngineExecStatus.WARNING else EngineExecStatus.SUCCESS,
            inputSummaryAr = "${report.luaFilesCount} ملف Lua · ${report.totalFunctionsCount} دالة",
            outputSummaryAr = "مشاكل مكتشفة: ${report.issues.size} (قابلة للإصلاح الآمن مع تراجع: ${report.autoFixableCount})",
            durationMs = System.currentTimeMillis() - t0,
            metrics = mapOf("issues" to "${report.issues.size}", "autoFixable" to "${report.autoFixableCount}"),
            logs = listOf(report.summaryAr)
        )
    }
}

// ---- 16. Universal Localization Task Orchestrator ----

object UniversalLocalizationOrchestrator {

    fun runFullPipeline(
        project: ModProjectEntity,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        memory: List<TranslationMemoryEntity>,
        history: List<ChangeHistoryEntity>,
        mode: LocalizationPipelineMode,
        arabicCodeMode: PzArabicCodeMode,
        runStressTest: Boolean = false
    ): UniversalOrchestrationReport {
        val startMs = System.currentTimeMillis()
        val workspaceDir = File(project.workspaceDirPath)
        val relPaths = files.map { it.relativePath }
        val bus = EngineMessageBus()
        val records = mutableListOf<EngineExecutionRecord>()

        // Stage 0: Archive / Workspace Ingestion Audit
        val tIng = System.currentTimeMillis()
        val gameStructure = GameStructureRegistry.detect(relPaths, workspaceDir)
        bus.publish(
            from = EngineStageId.ARCHIVE_INGESTION,
            topic = "WORKSPACE_READY",
            payloadSummary = "ملفات=${files.size} · اللعبة=${gameStructure.gameDisplayName}"
        )
        records.add(
            EngineExecutionRecord(
                engineId = EngineStageId.ARCHIVE_INGESTION,
                status = EngineExecStatus.SUCCESS,
                inputSummaryAr = project.archiveName,
                outputSummaryAr = "${files.size} ملفاً · ${gameStructure.gameDisplayName}",
                durationMs = System.currentTimeMillis() - tIng,
                metrics = mapOf("files" to "${files.size}", "supported" to "${project.supportedFiles}"),
                logs = listOf(gameStructure.summaryAr)
            )
        )

        // Stage 1: Encoding Intelligence
        val (encOut, encRec) = EncodingIntelligenceEngine.execute(workspaceDir, relPaths, bus)
        records.add(encRec)

        // Stage 2: Framework Detection
        val (fwOut, fwRec) = LocalizationFrameworkDetector.execute(workspaceDir, relPaths, arabicCodeMode, bus)
        records.add(fwRec)

        // Stage 3: Reverse Engineering
        val (_, revRec) = ReverseEngineeringEngine.execute(workspaceDir, relPaths, bus)
        records.add(revRec)

        // Stage 4: Mod Dependency Resolver
        val (depOut, depRec) = ModDependencyResolver.execute(workspaceDir, relPaths, bus)
        records.add(depRec)

        // Stage 5 & 6: Binary Assets & Visual Font/Image Asset Inspector
        val (_, binPair) = BinaryAndAssetAnalyzer.execute(workspaceDir, relPaths, bus)
        records.add(binPair.first)
        records.add(binPair.second)

        // Stage 7 & 8: Non-Translatable Filter & Deep Discovery
        val (_, deepPair) = DeepStringDiscoveryEngine.runNonTranslatableAndDeepScan(
            workspaceDir = workspaceDir,
            relativePaths = relPaths,
            extractedSources = entries.map { it.sourceText },
            bus = bus
        )
        records.add(deepPair.first)
        records.add(deepPair.second)

        // Stage 9 & 10: Context & Dialogue Intelligence
        val (_, ctxPair) = ContextAnalyzerEngine.execute(entries, bus)
        records.add(ctxPair.first)
        records.add(ctxPair.second)

        // Stage 11: Pre-Translation Diagnostics
        records.add(PreTranslationDiagnosticsEngine.execute(entries, encOut, depOut, bus))

        // Stage 12..15: Terminology, Offline, Multi-Layer, Adaptive Translation
        val (adaptivePlan, adaptRecs) = MultiLayerAndAdaptiveEngine.execute(entries, memory, history, bus)
        records.addAll(adaptRecs)

        // Stage 16..18: Arabic Localization, Adaptive Length, Visual BiDi Tester
        records.addAll(ArabicAndVisualQualityEngine.execute(entries, fwOut.requiresLegacyArabicShaping, bus))

        // Stage 19..22: Conflict Detector, Incremental Processing, Smart Diff, Version Compatibility
        records.addAll(ConflictDiffAndVersionEngine.execute(workspaceDir, files, entries, mode, bus))

        // Stage 23: Memory Optimization
        val (memReport, memRec) = MemoryOptimizationEngine.execute(entries, bus)
        records.add(memRec)

        // Stage 24: Stress Testing (lightweight quick check or full)
        if (runStressTest) {
            val (_, stressRec) = StressTestingEngine.runBenchmark(iterations = 40)
            records.add(stressRec)
        } else {
            val (_, stressRec) = StressTestingEngine.runBenchmark(iterations = 8)
            records.add(stressRec)
        }

        // Stage 25: AI Safe Repair Agent Inspection
        records.add(AiRepairAgentEngine.executeInspection(workspaceDir, relPaths, fwOut.resolvedPzArabicCode, bus))

        // Stage 26: In-Game Validation
        val (valReport, valRec) = InGameLocalizationValidator.execute(
            workspaceDir = workspaceDir,
            relativePaths = relPaths,
            entries = entries,
            resolvedArabicCode = fwOut.resolvedPzArabicCode,
            bus = bus
        )
        records.add(valRec)

        // Stage 27: Task Orchestrator Final Summary
        val busMessages = bus.allMessages()
        val allErrors = records.flatMap { it.errors }
        val succeeded = records.count { it.status == EngineExecStatus.SUCCESS }
        val warnings = records.count { it.status == EngineExecStatus.WARNING }
        val failed = records.count { it.status == EngineExecStatus.FAILED }
        val totalMs = System.currentTimeMillis() - startMs

        val actions = buildList {
            if (encOut.bomFilesCount > 0 || encOut.nonUtf8Count > 0) {
                add("استخدم 'إصلاح الآمن' في تبويب مصلح الكود لتنظيف UTF-8 BOM والترميز.")
            }
            if (adaptivePlan.exactMemoryMatches.isNotEmpty() || adaptivePlan.fuzzyMemoryMatches.isNotEmpty()) {
                val cnt = adaptivePlan.exactMemoryMatches.size + adaptivePlan.fuzzyMemoryMatches.size
                add("تتوفر $cnt مطابقة محلية جاهزة في الذاكرة لتطبيقها دون إنترنت.")
            }
            if (depOut.missingGetTextKeys.isNotEmpty()) {
                add("أضف ${depOut.missingGetTextKeys.size} مفتاح getText مفقود إلى Translate/EN قبل التعريب.")
            }
            if (!valReport.languageTxtReady) {
                add("سيُنشأ language.txt تلقائياً لمجلد ${fwOut.resolvedPzArabicCode} عند التصدير.")
            }
            if (isEmpty()) {
                add("جميع المحركات سليمة؛ يمكنك متابعة الترجمة أو التصدير مباشرة.")
            }
        }

        val orchRec = EngineExecutionRecord(
            engineId = EngineStageId.TASK_ORCHESTRATOR,
            status = if (failed > 0) EngineExecStatus.FAILED else if (warnings > 0) EngineExecStatus.WARNING else EngineExecStatus.SUCCESS,
            inputSummaryAr = "${records.size} محركاً مترابطاً · ${busMessages.size} رسالة ناقل",
            outputSummaryAr = "نجح=$succeeded · تحذير=$warnings · فشل=$failed (${totalMs}ms)",
            durationMs = totalMs,
            metrics = mapOf("engines" to "${records.size + 1}", "busMessages" to "${busMessages.size}"),
            logs = actions
        )
        records.add(orchRec)

        val summary = "اكتمل تشغيل ${records.size} محركاً (${busMessages.size} رسالة متبادلة) خلال ${totalMs}ms — نجح $succeeded، تحذير $warnings، فشل $failed."
        return UniversalOrchestrationReport(
            projectId = project.id,
            mode = mode,
            gameTypeLabelAr = gameStructure.gameDisplayName,
            frameworkLabelAr = fwOut.primaryFramework.labelAr,
            resolvedArabicCode = fwOut.resolvedPzArabicCode,
            totalDurationMs = totalMs,
            overallSuccess = failed == 0,
            stagesSucceeded = records.count { it.status == EngineExecStatus.SUCCESS },
            stagesWarning = records.count { it.status == EngineExecStatus.WARNING },
            stagesFailed = records.count { it.status == EngineExecStatus.FAILED },
            records = records,
            busMessages = busMessages,
            allErrors = allErrors,
            memoryReport = memReport,
            validationReport = valReport,
            recommendedActionsAr = actions,
            summaryAr = summary
        )
    }
}
