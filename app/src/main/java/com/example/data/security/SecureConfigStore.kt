package com.example.data.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.api.EngineConfig
import com.example.core.api.EngineCredentialConfig
import com.example.core.api.GeminiModelOption
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.translatorDataStore: DataStore<Preferences> by preferencesDataStore(name = "translator_settings")

enum class ArabicStyleMode(
    val labelAr: String,
    val descriptionAr: String
) {
    FUSHA_CLEAR(
        labelAr = "فصحى قياسية واضحة (افتراضي)",
        descriptionAr = "عربية فصحى طبيعية غير حرفية وموحدة المصطلحات، دقيقة في الحوارات والأوصاف."
    ),
    FUSHA_CONCISE_UI(
        labelAr = "فصحى موجزة للأزرار والقوائم",
        descriptionAr = "تعطي الأولوية للاختصار الذكي في الأزرار والقوائم دون حذف المعنى مع الحفاظ على دقة الأوصاف."
    ),
    COLLOQUIAL_OPTIONAL(
        labelAr = "مرن / حواري خفيف (اختياري)",
        descriptionAr = "يبقي العبارات القتالية والحوارات مرنة مع الحفاظ على سلامة العربية الفصحى في القوائم."
    )
}

enum class AppMode(
    val labelAr: String,
    val shortLabelAr: String,
    val subtitleAr: String
) {
    MOD_LOCALIZATION(
        labelAr = "تعريب المودات (Mod Localization)",
        shortLabelAr = "تعريب المودات",
        subtitleAr = "تحليل المودات، استخراج النصوص، الترجمة الذكية، إصلاح العربية، وتصدير الحزم"
    ),
    AI_PROJECT_DEVELOPMENT(
        labelAr = "تطوير المشاريع (AI Project Dev)",
        shortLabelAr = "تطوير المشاريع",
        subtitleAr = "تحليل الأكواد، المساعد الذكي، التغييرات الخارقة، الاختبارات التلقائية، والإصدارات المحلية"
    )
}

data class TranslatorSettings(
    val appModeName: String = AppMode.MOD_LOCALIZATION.name,
    val aiMultiPassEnabled: Boolean = true,
    val enableBackTranslationCheck: Boolean = true,
    val engineName: String = TranslationEngine.GOOGLE_TRANSLATE.name,
    val multiEngineModeName: String = MultiEngineMode.FAST_PARALLEL.name,
    val enabledEngines: Set<String> = TranslationEngine.defaultEnabledSet(),
    val sourceLang: String = "en",
    val targetLang: String = "ar",
    val customEndpoint: String = "",
    val optionalApiKey: String = "",
    val optionalModel: String = "gpt-4o-mini",
    val microsoftApiKey: String = "",
    val microsoftRegion: String = "",
    val deeplEndpoint: String = "",
    val deeplApiKey: String = "",
    val libreEndpoint: String = "",
    val libreApiKey: String = "",
    val openaiEndpoint: String = "",
    val openaiApiKey: String = "",
    val openaiModel: String = "gpt-4o-mini",
    val batchSize: Int = 32,
    val delayBetweenBatchesMs: Int = 80,
    val maxRetries: Int = 4,
    val timeoutSeconds: Int = 30,
    val autoTranslateOnImport: Boolean = false,
    val allowPartialExport: Boolean = false,
    val createArabicFolder: Boolean = true,
    val overwriteArabicConflicts: Boolean = false,
    val shapeArabicOnExport: Boolean = false,
    val visualRtlOnExport: Boolean = true,
    val pzArabicCodeMode: String = com.example.core.parsers.PzArabicCodeMode.AUTO.name,
    val generateLanguageTxt: Boolean = true,
    val externalizeLuaToTranslate: Boolean = true,
    val arabicStyleMode: String = ArabicStyleMode.FUSHA_CLEAR.name,
    val uiFontScale: Float = 1.0f,
    val uiLanguage: String = "ar",
    val geminiModelOption: String = GeminiModelOption.AUTO_ADAPTIVE.name,
    val onlyChangedFilesOnBatch: Boolean = false
) {
    fun appMode(): AppMode =
        runCatching { AppMode.valueOf(appModeName) }.getOrDefault(AppMode.MOD_LOCALIZATION)

    fun geminiModel(): GeminiModelOption =
        runCatching { GeminiModelOption.valueOf(geminiModelOption) }.getOrDefault(GeminiModelOption.AUTO_ADAPTIVE)

    fun arabicStyle(): ArabicStyleMode =
        runCatching { ArabicStyleMode.valueOf(arabicStyleMode) }.getOrDefault(ArabicStyleMode.FUSHA_CLEAR)

    fun isEngineEnabled(engine: TranslationEngine): Boolean = engine.name in enabledEngines

    fun withEngineEnabled(engine: TranslationEngine, enabled: Boolean): TranslatorSettings {
        val next = enabledEngines.toMutableSet()
        if (enabled) next.add(engine.name) else next.remove(engine.name)
        return copy(enabledEngines = next)
    }

    fun multiEngineMode(): MultiEngineMode =
        runCatching { MultiEngineMode.valueOf(multiEngineModeName) }
            .getOrDefault(MultiEngineMode.FAST_PARALLEL)

    fun toEngineConfig(): EngineConfig {
        val parsedEngine = runCatching { TranslationEngine.valueOf(engineName) }
            .getOrDefault(TranslationEngine.GOOGLE_TRANSLATE)
        val parsedEnabled = enabledEngines
            .mapNotNull { runCatching { TranslationEngine.valueOf(it) }.getOrNull() }
            .toSet()
            .ifEmpty { setOf(parsedEngine) }

        val perEngine = mapOf(
            TranslationEngine.MICROSOFT_TRANSLATOR to EngineCredentialConfig(
                apiKey = microsoftApiKey.ifBlank {
                    if (parsedEngine == TranslationEngine.MICROSOFT_TRANSLATOR) optionalApiKey else ""
                }.trim(),
                region = microsoftRegion.trim()
            ),
            TranslationEngine.DEEPL to EngineCredentialConfig(
                customEndpoint = deeplEndpoint.ifBlank {
                    if (parsedEngine == TranslationEngine.DEEPL) customEndpoint else ""
                }.trim(),
                apiKey = deeplApiKey.ifBlank {
                    if (parsedEngine == TranslationEngine.DEEPL) optionalApiKey else ""
                }.trim()
            ),
            TranslationEngine.LIBRE_TRANSLATE to EngineCredentialConfig(
                customEndpoint = libreEndpoint.ifBlank {
                    if (parsedEngine == TranslationEngine.LIBRE_TRANSLATE) customEndpoint else ""
                }.trim(),
                apiKey = libreApiKey.ifBlank {
                    if (parsedEngine == TranslationEngine.LIBRE_TRANSLATE) optionalApiKey else ""
                }.trim()
            ),
            TranslationEngine.OPENAI_COMPATIBLE to EngineCredentialConfig(
                customEndpoint = openaiEndpoint.ifBlank {
                    if (parsedEngine == TranslationEngine.OPENAI_COMPATIBLE) customEndpoint else ""
                }.trim(),
                apiKey = openaiApiKey.ifBlank {
                    if (parsedEngine == TranslationEngine.OPENAI_COMPATIBLE) optionalApiKey else ""
                }.trim(),
                model = openaiModel.ifBlank { optionalModel.ifBlank { "gpt-4o-mini" } }.trim()
            )
        )

        return EngineConfig(
            engine = parsedEngine,
            sourceLang = sourceLang.ifBlank { "en" },
            targetLang = targetLang.ifBlank { "ar" },
            customEndpoint = customEndpoint.trim(),
            optionalApiKey = optionalApiKey.trim(),
            optionalModel = optionalModel.ifBlank { "gpt-4o-mini" },
            multiEngineMode = multiEngineMode(),
            enabledEngines = parsedEnabled,
            perEngineCredentials = perEngine + (
                TranslationEngine.GEMINI_AI to EngineCredentialConfig(model = geminiModel().modelId)
            ),
            arabicStyleMode = arabicStyle(),
            geminiModelMode = geminiModel(),
            aiQualityReviewEnabled = aiMultiPassEnabled
        )
    }

    fun toArabicCodeMode(): com.example.core.parsers.PzArabicCodeMode =
        runCatching { com.example.core.parsers.PzArabicCodeMode.valueOf(pzArabicCodeMode) }
            .getOrDefault(com.example.core.parsers.PzArabicCodeMode.AUTO)
}

class SecureConfigStore(private val context: Context) {

    companion object {
        private val KEY_ENGINE = stringPreferencesKey("gt_engine_name")
        private val KEY_MULTI_MODE = stringPreferencesKey("gt_multi_engine_mode")
        private val KEY_ENABLED_ENGINES = stringSetPreferencesKey("gt_enabled_engines")
        private val KEY_SOURCE_LANG = stringPreferencesKey("gt_source_lang")
        private val KEY_TARGET_LANG = stringPreferencesKey("gt_target_lang")
        private val KEY_CUSTOM_ENDPOINT = stringPreferencesKey("gt_custom_endpoint")
        private val KEY_OPTIONAL_API_KEY = stringPreferencesKey("gt_optional_api_key")
        private val KEY_OPTIONAL_MODEL = stringPreferencesKey("gt_optional_model")
        private val KEY_MS_API_KEY = stringPreferencesKey("gt_ms_api_key")
        private val KEY_MS_REGION = stringPreferencesKey("gt_ms_region")
        private val KEY_DEEPL_ENDPOINT = stringPreferencesKey("gt_deepl_endpoint")
        private val KEY_DEEPL_API_KEY = stringPreferencesKey("gt_deepl_api_key")
        private val KEY_LIBRE_ENDPOINT = stringPreferencesKey("gt_libre_endpoint")
        private val KEY_LIBRE_API_KEY = stringPreferencesKey("gt_libre_api_key")
        private val KEY_OPENAI_ENDPOINT = stringPreferencesKey("gt_openai_endpoint")
        private val KEY_OPENAI_API_KEY = stringPreferencesKey("gt_openai_api_key")
        private val KEY_OPENAI_MODEL = stringPreferencesKey("gt_openai_model")
        private val KEY_BATCH_SIZE = intPreferencesKey("gt_batch_size")
        private val KEY_DELAY_MS = intPreferencesKey("gt_delay_ms")
        private val KEY_RETRIES = intPreferencesKey("gt_retries")
        private val KEY_TIMEOUT = intPreferencesKey("gt_timeout_sec")
        private val KEY_AUTO_TRANSLATE_IMPORT = booleanPreferencesKey("auto_translate_on_import")
        private val KEY_ALLOW_PARTIAL = booleanPreferencesKey("export_allow_partial")
        private val KEY_CREATE_AR = booleanPreferencesKey("export_create_ar")
        private val KEY_OVERWRITE_AR = booleanPreferencesKey("export_overwrite_ar")
        private val KEY_SHAPE_AR = booleanPreferencesKey("export_shape_ar")
        private val KEY_VISUAL_RTL = booleanPreferencesKey("export_visual_rtl")
        private val KEY_PZ_ARABIC_MODE = stringPreferencesKey("pz_arabic_code_mode")
        private val KEY_GENERATE_LANG_TXT = booleanPreferencesKey("pz_generate_language_txt")
        private val KEY_EXTERNALIZE_LUA = booleanPreferencesKey("pz_externalize_lua_to_translate")
        private val KEY_ARABIC_STYLE = stringPreferencesKey("arabic_style_mode")
        private val KEY_FONT_SCALE = floatPreferencesKey("ui_font_scale")
        private val KEY_UI_LANGUAGE = stringPreferencesKey("ui_language")
        private val KEY_APP_MODE = stringPreferencesKey("app_mode_name")
        private val KEY_AI_MULTIPASS = booleanPreferencesKey("ai_multipass_enabled")
        private val KEY_BACK_TRANSLATE = booleanPreferencesKey("ai_back_translate_enabled")
        private val KEY_GEMINI_MODEL_OPT = stringPreferencesKey("ai_gemini_model_option")
        private val KEY_ONLY_CHANGED_FILES = booleanPreferencesKey("ai_only_changed_files_batch")
    }

    val settingsFlow: Flow<TranslatorSettings> = context.translatorDataStore.data.map { prefs ->
        TranslatorSettings(
            appModeName = prefs[KEY_APP_MODE] ?: AppMode.MOD_LOCALIZATION.name,
            aiMultiPassEnabled = prefs[KEY_AI_MULTIPASS] ?: true,
            enableBackTranslationCheck = prefs[KEY_BACK_TRANSLATE] ?: true,
            engineName = prefs[KEY_ENGINE] ?: TranslationEngine.GOOGLE_TRANSLATE.name,
            multiEngineModeName = prefs[KEY_MULTI_MODE] ?: MultiEngineMode.FAST_PARALLEL.name,
            enabledEngines = prefs[KEY_ENABLED_ENGINES] ?: TranslationEngine.defaultEnabledSet(),
            sourceLang = prefs[KEY_SOURCE_LANG] ?: "en",
            targetLang = prefs[KEY_TARGET_LANG] ?: "ar",
            customEndpoint = prefs[KEY_CUSTOM_ENDPOINT] ?: "",
            optionalApiKey = prefs[KEY_OPTIONAL_API_KEY] ?: "",
            optionalModel = prefs[KEY_OPTIONAL_MODEL] ?: "gpt-4o-mini",
            microsoftApiKey = prefs[KEY_MS_API_KEY] ?: "",
            microsoftRegion = prefs[KEY_MS_REGION] ?: "",
            deeplEndpoint = prefs[KEY_DEEPL_ENDPOINT] ?: "",
            deeplApiKey = prefs[KEY_DEEPL_API_KEY] ?: "",
            libreEndpoint = prefs[KEY_LIBRE_ENDPOINT] ?: "",
            libreApiKey = prefs[KEY_LIBRE_API_KEY] ?: "",
            openaiEndpoint = prefs[KEY_OPENAI_ENDPOINT] ?: "",
            openaiApiKey = prefs[KEY_OPENAI_API_KEY] ?: "",
            openaiModel = prefs[KEY_OPENAI_MODEL] ?: (prefs[KEY_OPTIONAL_MODEL] ?: "gpt-4o-mini"),
            batchSize = (prefs[KEY_BATCH_SIZE] ?: 32).coerceIn(1, 60),
            delayBetweenBatchesMs = (prefs[KEY_DELAY_MS] ?: 80).coerceIn(0, 5000),
            maxRetries = (prefs[KEY_RETRIES] ?: 4).coerceIn(0, 6),
            timeoutSeconds = (prefs[KEY_TIMEOUT] ?: 30).coerceIn(10, 120),
            autoTranslateOnImport = prefs[KEY_AUTO_TRANSLATE_IMPORT] ?: false,
            allowPartialExport = prefs[KEY_ALLOW_PARTIAL] ?: false,
            createArabicFolder = prefs[KEY_CREATE_AR] ?: true,
            overwriteArabicConflicts = prefs[KEY_OVERWRITE_AR] ?: false,
            shapeArabicOnExport = prefs[KEY_SHAPE_AR] ?: false,
            visualRtlOnExport = prefs[KEY_VISUAL_RTL] ?: true,
            pzArabicCodeMode = prefs[KEY_PZ_ARABIC_MODE] ?: com.example.core.parsers.PzArabicCodeMode.AUTO.name,
            generateLanguageTxt = prefs[KEY_GENERATE_LANG_TXT] ?: true,
            externalizeLuaToTranslate = prefs[KEY_EXTERNALIZE_LUA] ?: true,
            arabicStyleMode = prefs[KEY_ARABIC_STYLE] ?: ArabicStyleMode.FUSHA_CLEAR.name,
            uiFontScale = (prefs[KEY_FONT_SCALE] ?: 1.0f).coerceIn(0.85f, 1.35f),
            uiLanguage = prefs[KEY_UI_LANGUAGE] ?: "ar",
            geminiModelOption = prefs[KEY_GEMINI_MODEL_OPT] ?: GeminiModelOption.AUTO_ADAPTIVE.name,
            onlyChangedFilesOnBatch = prefs[KEY_ONLY_CHANGED_FILES] ?: false
        )
    }

    suspend fun updateSettings(settings: TranslatorSettings) {
        context.translatorDataStore.edit { prefs ->
            prefs[KEY_ENGINE] = settings.engineName
            prefs[KEY_MULTI_MODE] = settings.multiEngineModeName
            prefs[KEY_ENABLED_ENGINES] = settings.enabledEngines
            prefs[KEY_SOURCE_LANG] = settings.sourceLang.ifBlank { "en" }
            prefs[KEY_TARGET_LANG] = settings.targetLang.ifBlank { "ar" }
            prefs[KEY_CUSTOM_ENDPOINT] = settings.customEndpoint.trim()
            prefs[KEY_OPTIONAL_API_KEY] = settings.optionalApiKey.trim()
            prefs[KEY_OPTIONAL_MODEL] = settings.optionalModel.ifBlank { "gpt-4o-mini" }
            prefs[KEY_MS_API_KEY] = settings.microsoftApiKey.trim()
            prefs[KEY_MS_REGION] = settings.microsoftRegion.trim()
            prefs[KEY_DEEPL_ENDPOINT] = settings.deeplEndpoint.trim()
            prefs[KEY_DEEPL_API_KEY] = settings.deeplApiKey.trim()
            prefs[KEY_LIBRE_ENDPOINT] = settings.libreEndpoint.trim()
            prefs[KEY_LIBRE_API_KEY] = settings.libreApiKey.trim()
            prefs[KEY_OPENAI_ENDPOINT] = settings.openaiEndpoint.trim()
            prefs[KEY_OPENAI_API_KEY] = settings.openaiApiKey.trim()
            prefs[KEY_OPENAI_MODEL] = settings.openaiModel.ifBlank { "gpt-4o-mini" }
            prefs[KEY_BATCH_SIZE] = settings.batchSize.coerceIn(1, 60)
            prefs[KEY_DELAY_MS] = settings.delayBetweenBatchesMs.coerceIn(0, 5000)
            prefs[KEY_RETRIES] = settings.maxRetries.coerceIn(0, 6)
            prefs[KEY_TIMEOUT] = settings.timeoutSeconds.coerceIn(10, 120)
            prefs[KEY_AUTO_TRANSLATE_IMPORT] = settings.autoTranslateOnImport
            prefs[KEY_ALLOW_PARTIAL] = settings.allowPartialExport
            prefs[KEY_CREATE_AR] = settings.createArabicFolder
            prefs[KEY_OVERWRITE_AR] = settings.overwriteArabicConflicts
            prefs[KEY_SHAPE_AR] = settings.shapeArabicOnExport
            prefs[KEY_VISUAL_RTL] = settings.visualRtlOnExport
            prefs[KEY_PZ_ARABIC_MODE] = settings.pzArabicCodeMode
            prefs[KEY_GENERATE_LANG_TXT] = settings.generateLanguageTxt
            prefs[KEY_EXTERNALIZE_LUA] = settings.externalizeLuaToTranslate
            prefs[KEY_ARABIC_STYLE] = settings.arabicStyleMode
            prefs[KEY_FONT_SCALE] = settings.uiFontScale.coerceIn(0.85f, 1.35f)
            prefs[KEY_UI_LANGUAGE] = settings.uiLanguage.ifBlank { "ar" }
            prefs[KEY_APP_MODE] = settings.appModeName
            prefs[KEY_AI_MULTIPASS] = settings.aiMultiPassEnabled
            prefs[KEY_BACK_TRANSLATE] = settings.enableBackTranslationCheck
            prefs[KEY_GEMINI_MODEL_OPT] = settings.geminiModelOption
            prefs[KEY_ONLY_CHANGED_FILES] = settings.onlyChangedFilesOnBatch
        }
    }

    suspend fun resetToDefaults() {
        updateSettings(TranslatorSettings())
    }
}
