package com.example.core.dev

import android.content.Context
import com.example.core.code.CodeIssueType
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.parsers.JsonModParser
import com.example.core.parsers.TranslationStatus
import com.example.core.parsers.XmlModParser
import com.example.core.qa.PlaceholderProtector
import com.example.data.local.AutonomousTaskDao
import com.example.data.local.AutonomousTaskEntity
import com.example.data.local.GeneratedTestResultDao
import com.example.data.local.GeneratedTestResultEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.TranslationEntryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

data class DeviceResourcePlan(
    val maxHeapMb: Long,
    val usedHeapMb: Long,
    val freeHeapMb: Long,
    val isLowMemoryDevice: Boolean,
    val recommendedBatchSize: Int,
    val maxParallelTasks: Int,
    val enableStreamingForLargeMods: Boolean,
    val tempFilesCleanedCount: Int,
    val summaryAr: String
)

data class GeneratedTestSuiteReport(
    val suiteName: String,
    val results: List<GeneratedTestResultEntity>,
    val passedCount: Int,
    val failedCount: Int,
    val totalDurationMs: Long,
    val summaryAr: String
)

/**
 * 1. Automatic Test Generator (non-destructive static & structural tests)
 * 2. Android Device Adaptation Engine (heap profiling, batch/concurrency throttling, temp cleanup)
 * 3. Autonomous Development Planner (persisted multi-stage DAG with parallel groups & pause/resume)
 */
object AutonomousPlannerAndDeviceEngine {

    // ---- Android Device Adaptation Engine ----

    fun evaluateDeviceAndAdapt(
        cacheDir: File? = null,
        cleanTempFiles: Boolean = false
    ): DeviceResourcePlan {
        var cleaned = 0
        if (cleanTempFiles && cacheDir != null && cacheDir.exists()) {
            cacheDir.listFiles()?.forEach { child ->
                if (child.name.startsWith("update_") || child.name.startsWith("tmp_") || child.name.endsWith(".tmp")) {
                    if (child.deleteRecursively()) cleaned++
                }
            }
        }
        val rt = Runtime.getRuntime()
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val totalMb = rt.totalMemory() / (1024L * 1024L)
        val freeInternalMb = rt.freeMemory() / (1024L * 1024L)
        val usedMb = (totalMb - freeInternalMb).coerceAtLeast(1L)
        val availMb = (maxMb - usedMb).coerceAtLeast(1L)
        val isLowMem = maxMb <= 256L || availMb < 80L

        val recBatch = when {
            availMb < 64L -> 4
            availMb < 140L -> 8
            else -> 16
        }
        val maxParallel = when {
            availMb < 80L -> 1
            availMb < 180L -> 2
            else -> 4
        }
        val summary = "ذاكرة JVM: المستخدم ${usedMb}MB من ${maxMb}MB (متاح ${availMb}MB) • حجم الدفعة المقترح: $recBatch • التوازي: $maxParallel"
        return DeviceResourcePlan(
            maxHeapMb = maxMb,
            usedHeapMb = usedMb,
            freeHeapMb = availMb,
            isLowMemoryDevice = isLowMem,
            recommendedBatchSize = recBatch,
            maxParallelTasks = maxParallel,
            enableStreamingForLargeMods = isLowMem,
            tempFilesCleanedCount = cleaned,
            summaryAr = summary
        )
    }

    // ---- Automatic Non-Destructive Project Test Generator ----

    suspend fun generateAndRunProjectTests(
        projectId: String,
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        settingsBatchSize: Int = 16,
        testDao: GeneratedTestResultDao? = null
    ): GeneratedTestSuiteReport {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val suiteName = "AutoSuite_${System.currentTimeMillis()}"
        val results = mutableListOf<GeneratedTestResultEntity>()

        fun recordTest(name: String, category: String, block: () -> Pair<Boolean, String>) {
            val start = System.currentTimeMillis()
            val (ok, detail) = runCatching { block() }.getOrElse { false to "استثناء أثناء الفحص: ${it.message}" }
            results.add(
                GeneratedTestResultEntity(
                    projectId = projectId,
                    suiteName = suiteName,
                    testName = name,
                    category = category,
                    passed = ok,
                    durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                    evidenceDetailAr = detail
                )
            )
        }

        // Test 1: Required files exist on disk
        recordTest("التحقق من وجود جميع الملفات الأساسية على القرص", "FILESYSTEM") {
            val missing = files.filter { !File(originalRoot, it.relativePath).exists() }.map { it.relativePath }
            if (missing.isEmpty()) true to "جميع الملفات (${files.size}) موجودة فعلياً."
            else false to "ملفات مفقودة (${missing.size}): ${missing.take(5).joinToString()}"
        }

        // Test 2: No duplicate translation keys in same file
        recordTest("سلامة المفاتيح وعدم التكرار داخل نفس الملف", "KEY_INTEGRITY") {
            val filesWithDupes = files.filter { it.duplicateKeysCsv.isNotBlank() }
            if (filesWithDupes.isEmpty()) true to "لا توجد مفاتيح مكررة متعارضة في الملفات."
            else false to "مفاتيح مكررة في: ${filesWithDupes.joinToString { "${it.relativePath}(${it.duplicateKeysCsv})" }}"
        }

        // Test 3: Structured syntax checks (JSON/XML/Lua)
        recordTest("صلاحية البنية النحوية لملفات JSON وXML وLua", "SYNTAX_VALIDATION") {
            val broken = mutableListOf<String>()
            for (mf in files) {
                val f = File(originalRoot, mf.relativePath)
                if (!f.exists() || f.length() > 512 * 1024L) continue
                val txt = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
                when (f.extension.lowercase()) {
                    "json" -> if (JsonModParser.validateSyntax(txt).isFailure) broken.add(mf.relativePath)
                    "xml" -> if (XmlModParser.validateSyntax(txt).isFailure) broken.add(mf.relativePath)
                }
            }
            val luaIssues = LuaCodeRepairEngine.inspectProjectCode(
                originalRoot,
                files.filter { it.relativePath.endsWith(".lua", ignoreCase = true) }.map { it.relativePath }
            ).issues.filter { it.type == CodeIssueType.LUA_SYNTAX_ERROR || it.type == CodeIssueType.CORRUPT_TEXT }
            if (broken.isEmpty() && luaIssues.isEmpty()) true to "جميع ملفات JSON/XML/Lua سليمة نحوياً."
            else false to "مشاكل صياغة في ${broken.size} ملف بيانات و${luaIssues.size} تنبيه Lua."
        }

        // Test 4: Placeholder & variable protection across translated entries
        recordTest("سلامة المتغيرات والرموز المحمية (%s / {var} / <RGB>)", "PLACEHOLDERS") {
            val brokenEntries = entries.filter { e ->
                e.translatedText.isNotBlank() && PlaceholderProtector.hasMismatch(e.sourceText, e.translatedText)
            }
            if (brokenEntries.isEmpty()) true to "جميع الرموز المحمية (${entries.count { it.translatedText.isNotBlank() }} نص) مطابقة للأصل."
            else false to "فقدان/اختلاف رموز في ${brokenEntries.size} نصاً: ${brokenEntries.take(3).joinToString { it.entryUid }}"
        }

        // Test 5: Cross-file references & require(...) links
        recordTest("سلامة الارتباطات والاستدعاءات بين الملفات", "CROSS_FILE_LINKS") {
            val brokenRequires = mutableListOf<String>()
            val allPathsLower = files.map { it.relativePath.lowercase() }
            for (mf in files.filter { it.relativePath.endsWith(".lua", ignoreCase = true) }) {
                val f = File(originalRoot, mf.relativePath)
                val txt = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
                Regex("""require\s*\(\s*["']([^"']+)["']\s*\)""").findAll(txt).forEach { m ->
                    val req = m.groupValues[1].trim()
                    if (req.contains("/") && allPathsLower.none { it.contains(req.lowercase()) }) {
                        brokenRequires.add("${mf.relativePath} -> $req")
                    }
                }
            }
            if (brokenRequires.isEmpty()) true to "لم تُكتشف استدعاءات مسارات نسبية مقطوعة."
            else false to "مسارات require محلية غير موجودة: ${brokenRequires.take(4).joinToString()}"
        }

        // Test 6: Settings sanity test
        recordTest("صلاحية قيم الإعدادات وحماية الذاكرة", "SETTINGS") {
            val valid = settingsBatchSize in 1..25
            if (valid) true to "حجم الدفعة ($settingsBatchSize) ضمن الحدود الآمنة للذاكرة."
            else false to "حجم الدفعة ($settingsBatchSize) خارج النطاق الآمن [1..25]."
        }

        testDao?.let {
            it.clearForProject(projectId)
            it.insertAll(results)
        }

        val passed = results.count { it.passed }
        val failed = results.count { !it.passed }
        val dur = results.sumOf { it.durationMs }
        return GeneratedTestSuiteReport(
            suiteName = suiteName,
            results = results,
            passedCount = passed,
            failedCount = failed,
            totalDurationMs = dur,
            summaryAr = "الاختبارات الآلية: نجح $passed/${results.size} (${dur}ms)${if (failed > 0) "، فشل $failed" else ""}."
        )
    }

    // ---- Autonomous Multi-Stage Development Planner ----

    suspend fun createAndPersistPlan(
        projectId: String,
        goalTitleAr: String,
        taskDao: AutonomousTaskDao
    ): List<AutonomousTaskEntity> {
        val planId = "plan_${UUID.randomUUID().toString().take(8)}"
        val stages = listOf(
            AutonomousTaskEntity(
                planId = planId,
                projectId = projectId,
                goalTitleAr = goalTitleAr,
                stageOrder = 1,
                stageKey = "RESOURCE_CHECK",
                stageTitleAr = "فحص موارد الجهاز وتكييف التوازي",
                dependenciesCsv = "",
                parallelGroup = "PREP",
                status = "PENDING"
            ),
            AutonomousTaskEntity(
                planId = planId,
                projectId = projectId,
                goalTitleAr = goalTitleAr,
                stageOrder = 2,
                stageKey = "INTENT_AND_RECONSTRUCT",
                stageTitleAr = "فحص بنية المشروع وتعليمات المطور",
                dependenciesCsv = "RESOURCE_CHECK",
                parallelGroup = "ANALYSIS_PARALLEL",
                status = "PENDING"
            ),
            AutonomousTaskEntity(
                planId = planId,
                projectId = projectId,
                goalTitleAr = goalTitleAr,
                stageOrder = 3,
                stageKey = "DOC_QUALITY_AUDIT",
                stageTitleAr = "تدقيق جودة التوثيق والاعتماديات",
                dependenciesCsv = "RESOURCE_CHECK",
                parallelGroup = "ANALYSIS_PARALLEL",
                status = "PENDING"
            ),
            AutonomousTaskEntity(
                planId = planId,
                projectId = projectId,
                goalTitleAr = goalTitleAr,
                stageOrder = 4,
                stageKey = "AUTO_TEST_SUITE",
                stageTitleAr = "توليد وتشغيل اختبارات التحقق غير الإتلافية",
                dependenciesCsv = "INTENT_AND_RECONSTRUCT,DOC_QUALITY_AUDIT",
                parallelGroup = "VERIFY",
                status = "PENDING"
            )
        )
        taskDao.clearForProject(projectId)
        taskDao.insertAll(stages)
        return taskDao.getPlanStages(planId)
    }

    suspend fun executePlanUntilCompleteOrPaused(
        planId: String,
        projectId: String,
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        taskDao: AutonomousTaskDao,
        testDao: GeneratedTestResultDao? = null,
        cacheDir: File? = null,
        transientFailOnceOnStage: String? = null,
        pauseAfterStageKey: String? = null
    ): List<AutonomousTaskEntity> {
        val devicePlan = evaluateDeviceAndAdapt(cacheDir = cacheDir, cleanTempFiles = true)
        val sem = Semaphore(devicePlan.maxParallelTasks.coerceAtLeast(1))
        var injectedFailureConsumed = false

        while (true) {
            currentCoroutineContext().ensureActive()
            val all = taskDao.getPlanStages(planId)
            if (all.isEmpty() || all.all { it.status == "COMPLETED" || it.status == "FAILED" }) break
            if (all.any { it.status == "PAUSED" }) break

            val completedKeys = all.filter { it.status == "COMPLETED" }.map { it.stageKey }.toSet()
            val runnable = all.filter { st ->
                st.status == "PENDING" &&
                    st.dependenciesCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }.all { it in completedKeys }
            }
            if (runnable.isEmpty()) break

            val ranPauseTarget = coroutineScope {
                runnable.map { stage ->
                    async {
                        sem.withPermit {
                            currentCoroutineContext().ensureActive()
                            taskDao.updateStage(stage.copy(status = "RUNNING", updatedAtMillis = System.currentTimeMillis()))
                            var current = stage
                            var succeeded = false
                            while (!succeeded && current.retryCount <= current.maxRetries) {
                                try {
                                    if (!injectedFailureConsumed && transientFailOnceOnStage == current.stageKey) {
                                        injectedFailureConsumed = true
                                        throw IllegalStateException("خطأ مؤقت متعمد للاختبار في ${current.stageKey}")
                                    }
                                    val outputSummary = when (current.stageKey) {
                                        "RESOURCE_CHECK" -> devicePlan.summaryAr
                                        "INTENT_AND_RECONSTRUCT" -> {
                                            val rec = ProjectReconstructionEngine.inspectAndReconstruct(projectId, workspaceDir, files, applyRecovery = false)
                                            val intent = DeveloperIntentAndDocEngine.analyzeIntent(workspaceDir, files)
                                            "${rec.summaryAr} | ${intent.summaryAr}"
                                        }
                                        "DOC_QUALITY_AUDIT" -> {
                                            DeveloperIntentAndDocEngine.analyzeDocumentationQuality(workspaceDir, files).summaryAr
                                        }
                                        "AUTO_TEST_SUITE" -> {
                                            generateAndRunProjectTests(projectId, workspaceDir, files, entries, devicePlan.recommendedBatchSize, testDao).summaryAr
                                        }
                                        else -> "اكتملت المرحلة بنجاح."
                                    }
                                    taskDao.updateStage(
                                        current.copy(
                                            status = "COMPLETED",
                                            outputSummaryAr = outputSummary,
                                            lastError = null,
                                            updatedAtMillis = System.currentTimeMillis()
                                        )
                                    )
                                    succeeded = true
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Exception) {
                                    val nextRetry = current.retryCount + 1
                                    if (nextRetry > current.maxRetries) {
                                        taskDao.updateStage(
                                            current.copy(
                                                status = "FAILED",
                                                retryCount = nextRetry,
                                                lastError = e.message ?: "خطأ غير متوقع",
                                                updatedAtMillis = System.currentTimeMillis()
                                            )
                                        )
                                        break
                                    } else {
                                        current = current.copy(
                                            retryCount = nextRetry,
                                            lastError = e.message,
                                            updatedAtMillis = System.currentTimeMillis()
                                        )
                                        taskDao.updateStage(current)
                                    }
                                }
                            }
                            pauseAfterStageKey != null && stage.stageKey == pauseAfterStageKey
                        }
                    }
                }.awaitAll().any { it }
            }

            if (ranPauseTarget) {
                taskDao.updatePlanActiveStatus(planId, "PAUSED")
                break
            }
        }
        return taskDao.getPlanStages(planId)
    }

    suspend fun resumePausedPlan(
        planId: String,
        projectId: String,
        workspaceDir: File,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        taskDao: AutonomousTaskDao,
        testDao: GeneratedTestResultDao? = null
    ): List<AutonomousTaskEntity> {
        val stages = taskDao.getPlanStages(planId)
        stages.filter { it.status == "PAUSED" || it.status == "RUNNING" }.forEach { st ->
            taskDao.updateStage(st.copy(status = "PENDING", updatedAtMillis = System.currentTimeMillis()))
        }
        return executePlanUntilCompleteOrPaused(
            planId = planId,
            projectId = projectId,
            workspaceDir = workspaceDir,
            files = files,
            entries = entries,
            taskDao = taskDao,
            testDao = testDao
        )
    }
}
