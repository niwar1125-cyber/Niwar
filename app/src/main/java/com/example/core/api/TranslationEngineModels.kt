package com.example.core.api

enum class TranslationEngine(
    val labelAr: String,
    val shortName: String,
    val descriptionAr: String,
    val requiresCustomEndpoint: Boolean = false,
    val supportsOptionalKey: Boolean = false,
    val defaultEnabled: Boolean = true,
    val priorityWeight: Int = 0,
    val usageLimitNoteAr: String = ""
) {
    GEMINI_AI(
        labelAr = "Gemini AI (Firebase AI Logic)",
        shortName = "Gemini AI",
        descriptionAr = "ذكاء اصطناعي سحابي يفهم السياق والحوارات عبر Firebase App Check بدون أي مفتاح API",
        requiresCustomEndpoint = false,
        supportsOptionalKey = false,
        defaultEnabled = false,
        priorityWeight = 4,
        usageLimitNoteAr = "مجاني ضمن حصص Firebase AI Logic دون إدخال مفتاح API من المستخدم"
    ),
    GOOGLE_TRANSLATE(
        labelAr = "Google Translate",
        shortName = "Google",
        descriptionAr = "يعمل مجاناً بلا مفتاح API مع دعم تجميع الدفعات والمرايا التلقائية",
        requiresCustomEndpoint = false,
        supportsOptionalKey = false,
        defaultEnabled = true,
        priorityWeight = 2,
        usageLimitNoteAr = "نقطة ويب مجانية غير رسمية — قد تفرض حظراً مؤقتاً (HTTP 429) عند الطلبات المتسارعة"
    ),
    MICROSOFT_TRANSLATOR(
        labelAr = "Microsoft Translator",
        shortName = "Microsoft",
        descriptionAr = "يعمل مجاناً عبر رمز المصادقة التلقائي ويدعم مفتاح Azure اختيارياً",
        requiresCustomEndpoint = false,
        supportsOptionalKey = true,
        defaultEnabled = true,
        priorityWeight = 2,
        usageLimitNoteAr = "مجاني بحدود معدل معتدلة عبر Edge Auth أو مدفوع بمفتاح Azure"
    ),
    DEEPL(
        labelAr = "DeepL Translator",
        shortName = "DeepL",
        descriptionAr = "ترجمة طبيعية عالية الدقة عبر مفتاح DeepL المجاني/الاحترافي أو خادم DeepLX",
        requiresCustomEndpoint = true,
        supportsOptionalKey = true,
        defaultEnabled = false,
        priorityWeight = 3,
        usageLimitNoteAr = "الخطة المجانية: 500,000 حرف/شهر بمفتاح DeepL Free أو خادم DeepLX خاص"
    ),
    LIBRE_TRANSLATE(
        labelAr = "LibreTranslate",
        shortName = "LibreTranslate",
        descriptionAr = "محرك ترجمة مفتوح المصدر يعمل عبر خادم خاص أو بمفتاح API",
        requiresCustomEndpoint = true,
        supportsOptionalKey = true,
        defaultEnabled = false,
        priorityWeight = 1,
        usageLimitNoteAr = "يتطلب مفتاح API على الخادم العام أو رابط خادم مستضاف ذاتياً"
    ),
    MYMEMORY(
        labelAr = "MyMemory Translation",
        shortName = "MyMemory",
        descriptionAr = "خدمة ترجمة مجانية بلا مفتاح عبر api.mymemory.translated.net",
        requiresCustomEndpoint = false,
        supportsOptionalKey = false,
        defaultEnabled = true,
        priorityWeight = 0,
        usageLimitNoteAr = "حد مجاني يومي (~5,000 كلمة/يوم مجهولاً، حد المقطع 380 حرفاً)"
    ),
    OPENAI_COMPATIBLE(
        labelAr = "OpenAI / خادم ذكاء متوافق",
        shortName = "Custom AI",
        descriptionAr = "للمستخدمين الذين يملكون مفتاح أو خادماً متوافقاً مع واجهة Chat Completions",
        requiresCustomEndpoint = true,
        supportsOptionalKey = true,
        defaultEnabled = false,
        priorityWeight = 3,
        usageLimitNoteAr = "يعتمد على تسعيرة وحصة مزود API أو الخادم المحلي الخاص بالمستخدم"
    );

    companion object {
        fun defaultEnabledSet(): Set<String> =
            entries.filter { it.defaultEnabled }.map { it.name }.toSet()
    }
}

enum class MultiEngineMode(
    val labelAr: String,
    val descriptionAr: String
) {
    FAST_PARALLEL(
        labelAr = "سريع متوازي (توزيع ذكي للأسرع)",
        descriptionAr = "يوزّع الدفعات بالتوازي على المحركات الأسرع والأكثر استقراراً مع إعادة استخدام الاتصالات والانتقال الفوري عند الفشل"
    ),
    SMART_COMPARE(
        labelAr = "مقارنة ذكية واختيار الأفضل",
        descriptionAr = "يقارن بين المحركات المفعّلة ويختار الترجمة الأكثر دقة وسلامة لغوياً"
    ),
    FALLBACK_PRIORITY(
        labelAr = "الأساسي مع تبديل احتياطي",
        descriptionAr = "يبدأ بالمحرك الأساسي وينتقل تلقائياً للبديل عند فشل أي محرك دون توقف"
    )
}

enum class GeminiModelOption(
    val modelId: String,
    val labelAr: String,
    val shortLabelAr: String,
    val isPaidOrBlaze: Boolean,
    val tierNoteAr: String
) {
    AUTO_ADAPTIVE(
        modelId = "auto",
        labelAr = "تلقائي ذكي (سريع للعادي / قوي للمعقد)",
        shortLabelAr = "تلقائي ذكي",
        isPaidOrBlaze = false,
        tierNoteAr = "يوجّه النصوص القصيرة إلى Gemini 3.5 Flash-Lite، والحوارات والنصوص المعقدة والمراجعة إلى Gemini 4 Hydrogen مجاناً"
    ),
    FAST_FLASH_LITE(
        modelId = "gemini-3.5-flash-lite",
        labelAr = "Gemini 3.5 Flash-Lite (فائق السرعة · مجاني)",
        shortLabelAr = "3.5 Flash-Lite",
        isPaidOrBlaze = false,
        tierNoteAr = "الأسرع للدفعات الكبيرة والقوائم والأوصاف القصيرة ضمن الحصة المجانية"
    ),
    BALANCED_HYDROGEN(
        modelId = "gemini-4-hydrogen",
        labelAr = "Gemini 4 Hydrogen (ذكي متوازن · مجاني)",
        shortLabelAr = "4 Hydrogen",
        isPaidOrBlaze = false,
        tierNoteAr = "توازن ممتاز بين السرعة والفهم السياقي العميق للحوارات والمصطلحات مجاناً"
    ),
    GENERAL_FLASH_38(
        modelId = "gemini-3.8-flash",
        labelAr = "Gemini 3.8 Flash (قياسي · مجاني)",
        shortLabelAr = "3.8 Flash",
        isPaidOrBlaze = false,
        tierNoteAr = "بديل مجاني حديث متعدد الأغراض مع تحوّل احتياطي فوري لـ Flash-Lite"
    ),
    DEEP_ARGON(
        modelId = "gemini-4-argon",
        labelAr = "Gemini 4 Argon (فهم عميق · Blaze)",
        shortLabelAr = "4 Argon",
        isPaidOrBlaze = true,
        tierNoteAr = "مخصص للنصوص الأدبية والمعقدة جداً (يتطلب خطة Blaze؛ ويتحول احتياطياً عند التعذر)"
    )
}

data class EngineCredentialConfig(
    val customEndpoint: String = "",
    val apiKey: String = "",
    val region: String = "",
    val model: String = "gpt-4o-mini"
)

data class EngineConfig(
    val engine: TranslationEngine = TranslationEngine.GOOGLE_TRANSLATE,
    val sourceLang: String = "en",
    val targetLang: String = "ar",
    val customEndpoint: String = "",
    val optionalApiKey: String = "",
    val optionalModel: String = "gpt-4o-mini",
    val optionalRegion: String = "",
    val multiEngineMode: MultiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
    val enabledEngines: Set<TranslationEngine> = setOf(engine),
    val perEngineCredentials: Map<TranslationEngine, EngineCredentialConfig> = emptyMap(),
    val arabicStyleMode: com.example.data.security.ArabicStyleMode = com.example.data.security.ArabicStyleMode.FUSHA_CLEAR,
    val geminiModelMode: GeminiModelOption = GeminiModelOption.AUTO_ADAPTIVE,
    val aiQualityReviewEnabled: Boolean = true
) {
    fun orderedActiveEngines(): List<TranslationEngine> {
        val base = if (enabledEngines.isEmpty()) setOf(engine) else enabledEngines
        val list = mutableListOf<TranslationEngine>()
        if (engine in base) list.add(engine)
        TranslationEngine.entries.forEach { e ->
            if (e in base && e !in list) list.add(e)
        }
        return if (list.isEmpty()) listOf(engine) else list
    }

    fun endpointFor(target: TranslationEngine): String {
        val specific = perEngineCredentials[target]?.customEndpoint?.trim().orEmpty()
        if (specific.isNotEmpty()) return specific
        return if (target == engine) customEndpoint.trim() else ""
    }

    fun apiKeyFor(target: TranslationEngine): String {
        val specific = perEngineCredentials[target]?.apiKey?.trim().orEmpty()
        if (specific.isNotEmpty()) return specific
        return if (target == engine) optionalApiKey.trim() else ""
    }

    fun regionFor(target: TranslationEngine): String {
        val specific = perEngineCredentials[target]?.region?.trim().orEmpty()
        if (specific.isNotEmpty()) return specific
        return if (target == engine) optionalRegion.trim() else ""
    }

    fun modelFor(target: TranslationEngine): String {
        if (target == TranslationEngine.GEMINI_AI) {
            return geminiModelMode.modelId
        }
        val specific = perEngineCredentials[target]?.model?.trim().orEmpty()
        if (specific.isNotEmpty()) return specific
        return if (target == engine) optionalModel.ifBlank { "gpt-4o-mini" } else "gpt-4o-mini"
    }

    fun activeModelDisplayFor(target: TranslationEngine, isComplexTask: Boolean = false): String = when (target) {
        TranslationEngine.GEMINI_AI -> when (geminiModelMode) {
            GeminiModelOption.AUTO_ADAPTIVE -> if (isComplexTask) "gemini-4-hydrogen" else "gemini-3.5-flash-lite"
            else -> geminiModelMode.modelId
        }
        TranslationEngine.GOOGLE_TRANSLATE -> "Google GTX + Mirror"
        TranslationEngine.MICROSOFT_TRANSLATOR -> if (apiKeyFor(target).isNotBlank()) "Azure Translator v3" else "Edge Translator v3"
        TranslationEngine.DEEPL -> if (apiKeyFor(target).isNotBlank()) "DeepL v2" else "DeepLX"
        TranslationEngine.LIBRE_TRANSLATE -> "LibreTranslate OSS"
        TranslationEngine.MYMEMORY -> "MyMemory REST"
        TranslationEngine.OPENAI_COMPATIBLE -> modelFor(TranslationEngine.OPENAI_COMPATIBLE)
    }
}

data class EngineEndpointOverrides(
    val googlePrimaryUrl: String? = null,
    val googleFallbackUrl: String? = null,
    val microsoftAuthUrl: String? = null,
    val microsoftTranslateUrl: String? = null,
    val deeplUrl: String? = null,
    val libreTranslateUrl: String? = null,
    val myMemoryUrl: String? = null
)

data class EngineTestResult(
    val success: Boolean,
    val engineLabel: String,
    val latencyMs: Long,
    val sampleOutput: String = "",
    val detailMessage: String,
    val engine: TranslationEngine = TranslationEngine.GOOGLE_TRANSLATE,
    val modelUsed: String = ""
)

data class TranslationBatchItem(
    val entryId: Long,
    val entryUid: String,
    val filePath: String,
    val sourceText: String,
    val contextHint: String = "",
    val uiRoleHint: String = ""
)

data class EngineAttemptRecord(
    val engine: TranslationEngine,
    val succeeded: Boolean,
    val acceptedQuality: Boolean,
    val latencyMs: Long,
    val score: Int = 0,
    val errorMessage: String? = null,
    val modelUsed: String = ""
)

data class BatchTranslationOutcome(
    val accepted: Map<Long, String>,
    val needsReview: Map<Long, Pair<String, String>>,
    val failedIds: List<Long>,
    val errorMessage: String? = null,
    val rateLimited: Boolean = false,
    val winningEngines: Map<Long, TranslationEngine> = emptyMap(),
    val reviewEngines: Map<Long, TranslationEngine> = emptyMap(),
    val engineAttemptStats: List<EngineAttemptRecord> = emptyList(),
    val fastestEngineUsed: TranslationEngine? = null,
    val activeModelName: String = "",
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val durationMs: Long = 0L
)

class ApiHttpException(
    val statusCode: Int,
    message: String,
    val retryAfterSeconds: Long? = null
) : Exception(message)
