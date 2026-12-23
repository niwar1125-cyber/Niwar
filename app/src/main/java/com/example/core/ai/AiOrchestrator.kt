package com.example.core.ai

import android.content.Context
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.LuaCodeRepairEngine
import com.example.core.pz.UnifiedAutonomousDirector
import com.example.core.pz.UnifiedMissionDependencies
import com.example.core.pz.UnifiedMissionState
import com.example.data.local.AppDatabase
import com.example.data.security.TranslatorSettings
import java.io.File

data class AiOrchestratorStageSpec(
    val stageNumber: Int,
    val titleAr: String,
    val blockingGate: Boolean
)

/**
 * Central AI Orchestrator unifying all specialized engines (parsers, translation,
 * Arabic shaping/direction, surgical Lua/JSON/XML repair, QA, and ZIP packaging)
 * under one 14-stage gated autonomous execution flow.
 */
object AiOrchestrator {

    const val TOTAL_STAGES = 14

    val orderedStages: List<AiOrchestratorStageSpec> = listOf(
        AiOrchestratorStageSpec(1, "استيراد ملفات المود", blockingGate = true),
        AiOrchestratorStageSpec(2, "فك ضغط الملفات والتحقق من سلامتها", blockingGate = true),
        AiOrchestratorStageSpec(3, "تحليل بنية المود", blockingGate = true),
        AiOrchestratorStageSpec(4, "اكتشاف ملفات النصوص واللغات", blockingGate = false),
        AiOrchestratorStageSpec(5, "استخراج النصوص القابلة للترجمة", blockingGate = false),
        AiOrchestratorStageSpec(6, "تحديد السياق ومعنى النصوص", blockingGate = false),
        AiOrchestratorStageSpec(7, "ترجمة النصوص إلى العربية", blockingGate = false),
        AiOrchestratorStageSpec(8, "إصلاح اتجاه العربية واتصال الحروف والترميز", blockingGate = false),
        AiOrchestratorStageSpec(9, "إصلاح الملفات المتضررة عند الحاجة", blockingGate = false),
        AiOrchestratorStageSpec(10, "التحقق من المفاتيح والمتغيرات والبنية", blockingGate = false),
        AiOrchestratorStageSpec(11, "اكتشاف النصوص الإنجليزية المتبقية", blockingGate = false),
        AiOrchestratorStageSpec(12, "مراجعة الترجمة وجودتها", blockingGate = false),
        AiOrchestratorStageSpec(13, "اختبار الملفات الناتجة", blockingGate = false),
        AiOrchestratorStageSpec(14, "إنشاء نسخة نهائية قابلة للتصدير", blockingGate = true)
    )

    suspend fun orchestrateModPipeline(
        projectId: String,
        settings: TranslatorSettings,
        deps: UnifiedMissionDependencies,
        isStopRequested: suspend () -> Boolean = { false },
        onStateUpdate: suspend (UnifiedMissionState) -> Unit = {}
    ): UnifiedMissionState = UnifiedAutonomousDirector.execute(
        projectId = projectId,
        settings = settings,
        deps = deps,
        isStopRequested = isStopRequested,
        onStateUpdate = onStateUpdate
    )

    suspend fun runSelfDiagnostics(
        context: Context?,
        db: AppDatabase? = null
    ): SelfDiagnosticReport = SelfDiagnosticEngine.runFullSelfDiagnostics(context, db)

    fun inspectProjectCode(
        workspaceDir: File,
        relativePaths: List<String>,
        resolvedArabicCode: String = "AR"
    ): CodeAnalysisReport = LuaCodeRepairEngine.inspectProjectCode(
        workspaceDir = workspaceDir,
        relativePaths = relativePaths,
        resolvedArabicCode = resolvedArabicCode
    )
}
