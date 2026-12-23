package com.example.core.universal

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

enum class EngineStageId(
    val titleAr: String,
    val roleAr: String
) {
    ARCHIVE_INGESTION("محرك الأرشيف والفحص الآمن", "تحليل ZIP وتدقيق CRC32 والمسارات"),
    ENCODING_INTELLIGENCE("محرك ذكاء الترميز", "كشف UTF-8 / BOM / UTF-16 / Windows-1256 ومنع ???"),
    FRAMEWORK_DETECTION("محرك كشف إطار التعريب", "تحديد PZ (AR/ARB) / Gettext PO / YAML / Properties / Unity"),
    REVERSE_ENGINEERING("محرك تحليل البنية والأكواد", "استخراج الدوال والأحداث وواجهات Lua دون تعديل المنطق"),
    MOD_DEPENDENCY_RESOLVER("محرك التبعيات والربط", "فحص require في mod.info و Lua وبناء رسم الاعتمادية"),
    BINARY_ASSET_ANALYZER("محرك فحص الملفات الثنائية", "حماية الصور والأصوات والخطوط عبر توقيع البايتات"),
    OCR_ASSET_INSPECTOR("فاحص نصوص الأصول والخطوط", "قراءة أبعاد الصور وتغطية الحروف العربية في ملفات .fnt"),
    INCREMENTAL_PROCESSING("محرك المعالجة التزايدية", "عزل الملفات المعدلة فقط عبر بصمة CRC32"),
    NON_TRANSLATABLE_FILTER("مرشّح النصوص غير القابلة للترجمة", "استبعاد المعرّفات البرمجية والمسارات والأوامر التقنية"),
    DEEP_STRING_DISCOVERY("محرك الاكتشاف العميق للنصوص", "رصد نصوص الواجهات المضمنة والقابلة للاستخراج"),
    CONTEXT_ANALYZER("محرك تحليل السياق", "تصنيف النصوص (قتال، طب، حرفة، حوار، واجهة، تلميح)"),
    DIALOGUE_INTELLIGENCE("محرك ذكاء الحوارات", "تحديد نبرة المخاطب والحوارات المتسلسلة في الألعاب"),
    PRE_TRANSLATION_DIAGNOSTICS("محرك التشخيص قبل الترجمة", "اكتشاف أخطاء الترميز والمتغيرات والتضاربات مبكراً"),
    TERMINOLOGY_DATABASE("قاعدة المصطلحات التكيفية", "استخلاص مصطلحات المود المعتمدة لضمان اتساق الترجمة"),
    OFFLINE_LOCALIZATION("محرك التعريب دون إنترنت", "تطابق مباشر وتقريبي من الذاكرة المحلية المعتمدة"),
    MULTI_LAYER_LOCALIZATION("محرك التعريب متعدد الطبقات", "دمج الطبقات: يدوي > معتمد > ذاكرة > آلي"),
    ADAPTIVE_TRANSLATION("محرك التعلّم التكيفي", "الاستفادة من تصحيحات المستخدم وسجل التغييرات"),
    ARABIC_LOCALIZATION("محرك التعريب العربي و BiDi", "ضبط RTL والمسافات والترقيم دون تشكيل قسري غير متوافق"),
    ADAPTIVE_TEXT_LENGTH("محرك توازن طول النص", "مقارنة الطول اللفظي والبصري بالبكسل لتفادي القص"),
    VISUAL_LOCALIZATION_TESTER("فاحص العرض البصري والاتجاه", "فحص android.icu BiDi والقياس الفعلي عبر Paint"),
    CONFLICT_DETECTOR("كاشف تضارب الترجمات", "كشف تكرار المفاتيح وتباين ترجمة النص الواحد وتضارب AR/ARB"),
    SMART_DIFF_ENGINE("محرك الفروقات الذكي", "مقارنة تفصيلية بين النصوص والمفاتيح المضافة والمعدلة"),
    VERSION_COMPATIBILITY("محرك توافق الإصدارات", "توافق Build 41 / Build 42 وقواعد تسمية الجداول"),
    MEMORY_OPTIMIZATION("محرك تحسين الذاكرة", "حساب استهلاك الذاكرة والتكرارات القابلة للضغط"),
    STRESS_TESTING("محرك اختبار الضغط الفعلي", "اختبار سرعة واستقرار المحللات على أحمال حقيقية"),
    AI_REPAIR_AGENT("وكيل الإصلاح الآمن والتراجع", "إصلاح المشاكل الميكانيكية مع نسخ احتياطي وتراجع فوري"),
    INGAME_VALIDATOR("مدقق التوافق داخل اللعبة", "محاكاة استدعاءات getText والتحقق من صياغة الملفات"),
    TASK_ORCHESTRATOR("منسق المهام الشامل", "تنسيق العمل المتكامل بين جميع المحركات عبر ناقل الرسائل")
}

enum class EngineExecStatus(val labelAr: String) {
    SUCCESS("نجح"),
    WARNING("تحذير"),
    FAILED("فشل"),
    SKIPPED("متخطى")
}

enum class LocalizationPipelineMode(val labelAr: String, val descriptionAr: String) {
    FULL_ARABIC_MODE(
        labelAr = "وضع التعريب الشامل (Full Arabic)",
        descriptionAr = "يفحص ويهيّئ جميع الملفات والذاكرة والتوافق والأصول وإصلاحات ما قبل التصدير."
    ),
    INCREMENTAL_DELTA_MODE(
        labelAr = "المعالجة التزايدية (Incremental)",
        descriptionAr = "يركّز على النصوص والملفات غير المترجمة أو المعدّلة مؤخراً فقط لتوفير الوقت."
    )
}

data class EngineError(
    val engineId: EngineStageId,
    val filePath: String = "",
    val code: String,
    val messageAr: String,
    val isCritical: Boolean = false
)

data class EngineMessage(
    val id: Long,
    val from: EngineStageId,
    val to: EngineStageId?,
    val topic: String,
    val payloadSummary: String,
    val metrics: Map<String, String> = emptyMap(),
    val timestampMillis: Long = System.currentTimeMillis()
)

class EngineMessageBus {
    private val seq = AtomicLong(1L)
    private val messages = CopyOnWriteArrayList<EngineMessage>()

    fun publish(
        from: EngineStageId,
        topic: String,
        payloadSummary: String,
        to: EngineStageId? = null,
        metrics: Map<String, String> = emptyMap()
    ): EngineMessage {
        val msg = EngineMessage(
            id = seq.getAndIncrement(),
            from = from,
            to = to,
            topic = topic,
            payloadSummary = payloadSummary,
            metrics = metrics
        )
        messages.add(msg)
        return msg
    }

    fun allMessages(): List<EngineMessage> = messages.toList()

    fun messagesForTopic(topic: String): List<EngineMessage> =
        messages.filter { it.topic == topic }

    fun messagesForTarget(target: EngineStageId): List<EngineMessage> =
        messages.filter { it.to == null || it.to == target }
}

data class EngineExecutionRecord(
    val engineId: EngineStageId,
    val status: EngineExecStatus,
    val inputSummaryAr: String,
    val outputSummaryAr: String,
    val durationMs: Long,
    val metrics: Map<String, String> = emptyMap(),
    val logs: List<String> = emptyList(),
    val errors: List<EngineError> = emptyList()
)

data class MemoryOptimizationReport(
    val usedHeapMb: Double,
    val maxHeapMb: Double,
    val totalEntriesCount: Int,
    val uniqueSourceStringsCount: Int,
    val deduplicationSavingsPercent: Double,
    val recommendationAr: String
)

data class StressTestResult(
    val iterationsRun: Int,
    val parsersTestedCount: Int,
    val stringsProcessed: Int,
    val elapsedMs: Long,
    val stringsPerSecond: Double,
    val allValidationsPassed: Boolean,
    val notesAr: String
)

data class InGameValidationReport(
    val totalKeysChecked: Int,
    val resolvedGetTextCalls: Int,
    val unresolvedGetTextKeys: List<String>,
    val syntaxValidFiles: Int,
    val syntaxFailedFiles: List<String>,
    val languageTxtReady: Boolean,
    val arabicCompatibilityReady: Boolean,
    val readyForGameLaunch: Boolean,
    val summaryAr: String
)

data class UniversalOrchestrationReport(
    val projectId: String,
    val mode: LocalizationPipelineMode,
    val gameTypeLabelAr: String,
    val frameworkLabelAr: String,
    val resolvedArabicCode: String,
    val totalDurationMs: Long,
    val overallSuccess: Boolean,
    val stagesSucceeded: Int,
    val stagesWarning: Int,
    val stagesFailed: Int,
    val records: List<EngineExecutionRecord>,
    val busMessages: List<EngineMessage>,
    val allErrors: List<EngineError>,
    val memoryReport: MemoryOptimizationReport,
    val validationReport: InGameValidationReport,
    val recommendedActionsAr: List<String>,
    val summaryAr: String
)
