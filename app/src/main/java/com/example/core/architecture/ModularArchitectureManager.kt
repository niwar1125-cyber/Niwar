package com.example.core.architecture

import com.example.data.local.ModuleErrorLogDao
import com.example.data.local.ModuleErrorLogEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AppModuleId(
    val titleAr: String,
    val capabilitySummaryAr: String
) {
    FILE_MANAGEMENT("وحدة إدارة الملفات", "الاستيراد، الفهرسة، الاستعادة، والنسخ الاحتياطي"),
    CODE_ANALYSIS("وحدة تحليل الأكواد", "فحص Lua/JSON/XML/Kotlin وتعليمات المطور والاعتماد"),
    TEXT_EXTRACTION("وحدة استخراج النصوص", "استخراج النصوص القابلة للترجمة وحماية المعرّفات والمتغيرات"),
    TRANSLATION("وحدة الترجمة الذكية", "مسار الذكاء متعدد المراحل، مقارنة المرشحين، وذاكرة التعلم"),
    FILE_REPAIR("وحدة إصلاح الملفات", "كشف الأعطال الجذرية والإصلاح الموثّق والتراجع الفوري"),
    VERIFICATION_AND_TESTS("وحدة الاختبارات والتحقق", "توليد الاختبارات الآلي، كشف التغييرات الخارقة، وفحص الجودة"),
    VERSIONING("وحدة إدارة الإصدارات", "لقطات المشروع المحلية، المقارنة، الوسوم، وسجل تعديل كل ملف"),
    MOD_DEVELOPMENT("وحدة تطوير المودات", "مساعد الذكاء، تحويل الصيغ، وتحليل التوافق"),
    EXPORT("وحدة التصدير والحزم", "تصدير ZIP والملفات المعربة وتقارير HTML/PDF/JSON"),
    EXTENSIONS("وحدة الإضافات والقواعد", "توسعات الألعاب ومحولات الصيغ دون كسر البنية")
}

data class ModuleHealthStatus(
    val module: AppModuleId,
    val totalExecutions: Int = 0,
    val failures: Int = 0,
    val lastLatencyMs: Long = 0L,
    val lastStatusMessageAr: String = "جاهز ومعزول",
    val degraded: Boolean = false
)

/**
 * Isolated modular orchestrator ensuring every subsystem communicates over explicit contracts
 * and any failure in one module is contained, logged, and never crashes unrelated modules.
 */
object ModularArchitectureManager {

    private val _healthState = MutableStateFlow(
        AppModuleId.entries.associateWith { ModuleHealthStatus(module = it) }
    )
    val healthState: StateFlow<Map<AppModuleId, ModuleHealthStatus>> = _healthState.asStateFlow()

    suspend fun <T> executeIsolated(
        module: AppModuleId,
        projectId: String? = null,
        errorLogDao: ModuleErrorLogDao? = null,
        actionDescription: String = "",
        block: suspend () -> T
    ): Result<T> {
        val startMs = System.currentTimeMillis()
        return try {
            val value = block()
            val elapsed = System.currentTimeMillis() - startMs
            _healthState.update { current ->
                val prev = current[module] ?: ModuleHealthStatus(module)
                current + (module to prev.copy(
                    totalExecutions = prev.totalExecutions + 1,
                    lastLatencyMs = elapsed,
                    lastStatusMessageAr = if (actionDescription.isNotBlank()) "نجح: $actionDescription (${elapsed}ms)" else "يعمل بكفاءة (${elapsed}ms)",
                    degraded = false
                ))
            }
            Result.success(value)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val elapsed = System.currentTimeMillis() - startMs
            val msg = t.message?.take(220) ?: t::class.java.simpleName
            _healthState.update { current ->
                val prev = current[module] ?: ModuleHealthStatus(module)
                current + (module to prev.copy(
                    totalExecutions = prev.totalExecutions + 1,
                    failures = prev.failures + 1,
                    lastLatencyMs = elapsed,
                    lastStatusMessageAr = "تعطل معزول: $msg",
                    degraded = true
                ))
            }
            runCatching {
                errorLogDao?.insert(
                    ModuleErrorLogEntity(
                        moduleId = module.name,
                        projectId = projectId,
                        severity = "ERROR",
                        messageAr = "${module.titleAr}: $msg",
                        exceptionType = t::class.java.simpleName
                    )
                )
            }
            Result.failure(t)
        }
    }

    fun recordModuleWarning(
        module: AppModuleId,
        messageAr: String
    ) {
        _healthState.update { current ->
            val prev = current[module] ?: ModuleHealthStatus(module)
            current + (module to prev.copy(lastStatusMessageAr = messageAr))
        }
    }

    fun resetHealthForTests() {
        _healthState.value = AppModuleId.entries.associateWith { ModuleHealthStatus(module = it) }
    }
}
