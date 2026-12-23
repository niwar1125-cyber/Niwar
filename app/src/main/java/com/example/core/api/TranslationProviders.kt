package com.example.core.api

import com.example.core.parsers.TranslatabilityRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import com.squareup.moshi.JsonReader
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class HttpTextResponse(
    val code: Int,
    val message: String,
    val isSuccessful: Boolean,
    val retryAfterSeconds: Long?,
    val bodyText: String
)

internal suspend fun awaitHttpCall(
    client: OkHttpClient,
    request: Request
): HttpTextResponse = suspendCancellableCoroutine { cont ->
    val call = client.newCall(request)
    cont.invokeOnCancellation {
        runCatching { call.cancel() }
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { resp ->
                    if (cont.isCancelled) return
                    val rawBody = resp.body?.string().orEmpty()
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()
                    if (cont.isActive) {
                        cont.resume(
                            HttpTextResponse(
                                code = resp.code,
                                message = resp.message,
                                isSuccessful = resp.isSuccessful,
                                retryAfterSeconds = retryAfter,
                                bodyText = rawBody
                            )
                        )
                    }
                }
            } catch (e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
            }
        }
    })
}

internal fun decodeHtmlEntities(raw: String): String {
    val pre = raw
        .replace("&nbsp;", " ", ignoreCase = true)
        .replace("&rsquo;", "’", ignoreCase = true)
        .replace("&lsquo;", "‘", ignoreCase = true)
        .replace("&rdquo;", "”", ignoreCase = true)
        .replace("&ldquo;", "“", ignoreCase = true)
        .replace("&ndash;", "–", ignoreCase = true)
        .replace("&mdash;", "—", ignoreCase = true)
        .replace("&hellip;", "…", ignoreCase = true)
    return TranslatabilityRules.decodeXml(pre)
}

internal fun validateSafeEndpoint(endpointUrl: String, label: String) {
    require(
        endpointUrl.startsWith("https://", ignoreCase = true) ||
            endpointUrl.startsWith("http://localhost", ignoreCase = true) ||
            endpointUrl.startsWith("http://127.0.0.1", ignoreCase = true)
    ) {
        "يجب استخدام رابط HTTPS أو localhost لخادم $label."
    }
}

internal fun parseJsonObjectSafe(raw: String, providerLabel: String): JSONObject {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) {
        throw IllegalStateException("أعاد خادم $providerLabel استجابة غير صالحة (ليست JSON Object).")
    }
    return try {
        JSONObject(trimmed)
    } catch (e: Exception) {
        throw IllegalStateException("تعذر قراءة استجابة JSON من $providerLabel: ${e.message}", e)
    }
}

internal fun parseJsonArraySafe(raw: String, providerLabel: String): JSONArray {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("[")) {
        throw IllegalStateException("أعاد خادم $providerLabel استجابة غير صالحة (ليست JSON Array).")
    }
    return try {
        JSONArray(trimmed)
    } catch (e: Exception) {
        throw IllegalStateException("تعذر قراءة مصفوفة JSON من $providerLabel: ${e.message}", e)
    }
}

interface MachineTranslationProvider {
    val engine: TranslationEngine
    val maxCharsPerSegment: Int
    val supportsBatchDelimiter: Boolean
    val supportsNativeJsonBatch: Boolean get() = false
    val maxNativeBatchItems: Int get() = 40

    fun isRunnable(config: EngineConfig): Boolean = true

    suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String

    suspend fun translateBatchPayloads(
        client: OkHttpClient,
        payloads: List<String>,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        retryAttempt: Int
    ): List<String> = throw UnsupportedOperationException("${engine.name} does not support native JSON batching")
}

class GoogleTranslateProvider(
    private val primaryUrl: String? = null,
    private val fallbackUrl: String? = null
) : MachineTranslationProvider {

    companion object {
        const val DEFAULT_PRIMARY_BASE = "https://translate.googleapis.com/translate_a/single"
        const val DEFAULT_MIRROR_BASE = "https://translate.google.com/translate_a/single"
        const val DEFAULT_FALLBACK_BASE = "https://clients5.google.com/translate_a/t"
        internal const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        fun parseGoogleTranslateJson(rawJson: String): String {
            val trimmed = rawJson.trim()
            require(trimmed.startsWith("[")) { "استجابة Google Translate ليست مصفوفة JSON صالحة." }

            val buffer = Buffer().writeUtf8(trimmed)
            val reader = JsonReader.of(buffer)
            reader.isLenient = true

            val sb = StringBuilder()
            reader.beginArray()
            if (reader.hasNext()) {
                when (reader.peek()) {
                    JsonReader.Token.STRING -> {
                        sb.append(reader.nextString())
                        while (reader.hasNext()) {
                            if (reader.peek() == JsonReader.Token.STRING) {
                                sb.append(reader.nextString())
                            } else {
                                reader.skipValue()
                            }
                        }
                    }
                    JsonReader.Token.BEGIN_ARRAY -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            when (reader.peek()) {
                                JsonReader.Token.STRING -> {
                                    sb.append(reader.nextString())
                                    while (reader.hasNext()) reader.skipValue()
                                }
                                JsonReader.Token.BEGIN_ARRAY -> {
                                    reader.beginArray()
                                    if (reader.hasNext() && reader.peek() == JsonReader.Token.STRING) {
                                        sb.append(reader.nextString())
                                    }
                                    while (reader.hasNext()) reader.skipValue()
                                    reader.endArray()
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endArray()
                        while (reader.hasNext()) reader.skipValue()
                    }
                    else -> {
                        while (reader.hasNext()) reader.skipValue()
                    }
                }
            }
            reader.endArray()
            reader.close()

            val result = sb.toString()
            require(result.isNotBlank()) { "أعاد Google Translate استجابة فارغة." }
            return result
        }
    }

    override val engine: TranslationEngine = TranslationEngine.GOOGLE_TRANSLATE
    override val maxCharsPerSegment: Int = 1400
    override val supportsBatchDelimiter: Boolean = true

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val urls = buildGoogleUrls(srcLang, dstLang, preferFallback)
        val targetUrl = urls[retryAttempt % urls.size]
        val body = FormBody.Builder()
            .add("q", payload)
            .build()

        val request = Request.Builder()
            .url(targetUrl)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Accept", "application/json, text/plain, */*")
            .post(body)
            .build()

        val response = awaitHttpCall(client, request)
        val rawBody = response.bodyText
        if (!response.isSuccessful) {
            val snippet = rawBody.take(220).ifBlank { response.message }
            throw ApiHttpException(response.code, snippet, response.retryAfterSeconds)
        }
        return decodeHtmlEntities(parseGoogleTranslateJson(rawBody))
    }

    private fun buildGoogleUrls(src: String, dst: String, preferFallback: Boolean): List<String> {
        val primary = if (!primaryUrl.isNullOrBlank()) {
            primaryUrl
        } else {
            DEFAULT_PRIMARY_BASE.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("client", "gtx")
                .addQueryParameter("sl", src)
                .addQueryParameter("tl", dst)
                .addQueryParameter("dt", "t")
                .build()
                .toString()
        }
        val mirror = if (primaryUrl.isNullOrBlank()) {
            DEFAULT_MIRROR_BASE.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("client", "gtx")
                .addQueryParameter("sl", src)
                .addQueryParameter("tl", dst)
                .addQueryParameter("dt", "t")
                .build()
                .toString()
        } else ""
        val fallback = if (fallbackUrl != null) {
            fallbackUrl
        } else {
            DEFAULT_FALLBACK_BASE.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("client", "dict-chrome-ex")
                .addQueryParameter("sl", src)
                .addQueryParameter("tl", dst)
                .build()
                .toString()
        }

        return buildList {
            if (preferFallback && fallback.isNotBlank()) add(fallback)
            add(primary)
            if (mirror.isNotBlank()) add(mirror)
            if (!preferFallback && fallback.isNotBlank() && fallback != primary) add(fallback)
        }.distinct()
    }
}

class MicrosoftTranslatorProvider(
    private val authUrlOverride: String? = null,
    private val translateUrlOverride: String? = null
) : MachineTranslationProvider {

    companion object {
        const val DEFAULT_EDGE_AUTH_URL = "https://edge.microsoft.com/translate/auth"
        const val DEFAULT_EDGE_TRANSLATE_URL =
            "https://api-edge.cognitive.microsofttranslator.com/translate"
        const val DEFAULT_AZURE_TRANSLATE_URL =
            "https://api.cognitive.microsofttranslator.com/translate"
        private const val TOKEN_TTL_MS = 8 * 60 * 1000L
    }

    private data class CachedToken(
        val token: String,
        val fetchedAtMs: Long
    ) {
        fun isValid(nowMs: Long): Boolean = token.isNotBlank() && (nowMs - fetchedAtMs) < TOKEN_TTL_MS
    }

    private val tokenCache = AtomicReference<CachedToken?>(null)

    override val engine: TranslationEngine = TranslationEngine.MICROSOFT_TRANSLATOR
    override val maxCharsPerSegment: Int = 1400
    override val supportsBatchDelimiter: Boolean = false
    override val supportsNativeJsonBatch: Boolean = true
    override val maxNativeBatchItems: Int = 45

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String = translateBatchPayloads(
        client = client,
        payloads = listOf(payload),
        srcLang = srcLang,
        dstLang = dstLang,
        config = config,
        retryAttempt = retryAttempt
    ).first()

    override suspend fun translateBatchPayloads(
        client: OkHttpClient,
        payloads: List<String>,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        retryAttempt: Int
    ): List<String> {
        if (payloads.isEmpty()) return emptyList()
        val azureKey = config.apiKeyFor(TranslationEngine.MICROSOFT_TRANSLATOR)
        val azureRegion = config.regionFor(TranslationEngine.MICROSOFT_TRANSLATOR)
        val customUrl = config.endpointFor(TranslationEngine.MICROSOFT_TRANSLATOR)
        val normalizedSrc = if (srcLang.equals("auto", ignoreCase = true) || srcLang.isBlank()) "" else srcLang
        val normalizedDst = dstLang.ifBlank { "ar" }

        return if (azureKey.isNotBlank()) {
            val base = customUrl.ifBlank { translateUrlOverride ?: DEFAULT_AZURE_TRANSLATE_URL }
            validateSafeEndpoint(base, "Microsoft Azure Translator")
            val url = base.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("api-version", "3.0")
                .apply { if (normalizedSrc.isNotBlank()) addQueryParameter("from", normalizedSrc) }
                .addQueryParameter("to", normalizedDst)
                .build()
            executeBatchTranslateRequest(
                client = client,
                url = url.toString(),
                payloads = payloads,
                bearerToken = null,
                azureKey = azureKey,
                azureRegion = azureRegion
            )
        } else {
            val base = customUrl.ifBlank { translateUrlOverride ?: DEFAULT_EDGE_TRANSLATE_URL }
            validateSafeEndpoint(base, "Microsoft Translator")
            val url = base.toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("api-version", "3.0")
                .apply { if (normalizedSrc.isNotBlank()) addQueryParameter("from", normalizedSrc) }
                .addQueryParameter("to", normalizedDst)
                .build()
                .toString()

            var token = getOrFetchEdgeToken(client, forceRefresh = false)
            try {
                executeBatchTranslateRequest(
                    client = client,
                    url = url,
                    payloads = payloads,
                    bearerToken = token,
                    azureKey = "",
                    azureRegion = ""
                )
            } catch (e: ApiHttpException) {
                if (e.statusCode == 401) {
                    token = getOrFetchEdgeToken(client, forceRefresh = true)
                    executeBatchTranslateRequest(
                        client = client,
                        url = url,
                        payloads = payloads,
                        bearerToken = token,
                        azureKey = "",
                        azureRegion = ""
                    )
                } else {
                    throw e
                }
            }
        }
    }

    private suspend fun getOrFetchEdgeToken(client: OkHttpClient, forceRefresh: Boolean): String {
        val now = System.currentTimeMillis()
        val cached = tokenCache.get()
        if (!forceRefresh && cached != null && cached.isValid(now)) {
            return cached.token
        }
        val authUrl = authUrlOverride?.takeIf { it.isNotBlank() } ?: DEFAULT_EDGE_AUTH_URL
        validateSafeEndpoint(authUrl, "Microsoft Auth")
        val req = Request.Builder()
            .url(authUrl)
            .addHeader("User-Agent", GoogleTranslateProvider.USER_AGENT)
            .get()
            .build()
        val resp = awaitHttpCall(client, req)
        if (!resp.isSuccessful) {
            throw ApiHttpException(resp.code, resp.bodyText.take(220).ifBlank { resp.message }, resp.retryAfterSeconds)
        }
        val token = resp.bodyText.trim().removePrefix("Bearer ").trim()
        require(token.isNotBlank()) { "فشل الحصول على رمز مصادقة Microsoft Translator." }
        tokenCache.set(CachedToken(token, System.currentTimeMillis()))
        return token
    }

    private suspend fun executeBatchTranslateRequest(
        client: OkHttpClient,
        url: String,
        payloads: List<String>,
        bearerToken: String?,
        azureKey: String,
        azureRegion: String
    ): List<String> {
        val reqArr = JSONArray()
        for (p in payloads) {
            reqArr.put(JSONObject().put("Text", p))
        }
        val bodyJson = reqArr.toString()
        val builder = Request.Builder()
            .url(url)
            .addHeader("User-Agent", GoogleTranslateProvider.USER_AGENT)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (!bearerToken.isNullOrBlank()) {
            builder.addHeader("Authorization", "Bearer $bearerToken")
        }
        if (azureKey.isNotBlank()) {
            builder.addHeader("Ocp-Apim-Subscription-Key", azureKey)
            if (azureRegion.isNotBlank()) {
                builder.addHeader("Ocp-Apim-Subscription-Region", azureRegion)
            }
        }

        val response = awaitHttpCall(client, builder.build())
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val arr = parseJsonArraySafe(raw, "Microsoft Translator")
        val out = ArrayList<String>(payloads.size)
        for (i in payloads.indices) {
            val text = arr.optJSONObject(i)
                ?.optJSONArray("translations")
                ?.optJSONObject(0)
                ?.optString("text", "")
                .orEmpty()
            val decoded = decodeHtmlEntities(text)
            if (decoded.isBlank() && payloads[i].isNotBlank()) {
                throw IllegalStateException("أعاد Microsoft Translator نصاً فارغاً عند العنصر #$i.")
            }
            out.add(decoded)
        }
        return out
    }
}

class DeepLProvider(
    private val urlOverride: String? = null
) : MachineTranslationProvider {

    companion object {
        const val DEFAULT_DEEPL_FREE_URL = "https://api-free.deepl.com/v2/translate"
        const val DEFAULT_DEEPL_PRO_URL = "https://api.deepl.com/v2/translate"
    }

    override val engine: TranslationEngine = TranslationEngine.DEEPL
    override val maxCharsPerSegment: Int = 1400
    override val supportsBatchDelimiter: Boolean = false
    override val supportsNativeJsonBatch: Boolean = true
    override val maxNativeBatchItems: Int = 40

    override fun isRunnable(config: EngineConfig): Boolean {
        val key = config.apiKeyFor(TranslationEngine.DEEPL)
        val endpoint = config.endpointFor(TranslationEngine.DEEPL).ifBlank { urlOverride.orEmpty() }
        return key.isNotBlank() || endpoint.isNotBlank()
    }

    override suspend fun translateBatchPayloads(
        client: OkHttpClient,
        payloads: List<String>,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        retryAttempt: Int
    ): List<String> {
        if (payloads.isEmpty()) return emptyList()
        val apiKey = config.apiKeyFor(TranslationEngine.DEEPL)
        val customEndpoint = config.endpointFor(TranslationEngine.DEEPL).ifBlank { urlOverride.orEmpty() }
        val targetLangCode = dstLang.ifBlank { "AR" }.uppercase()
        val sourceLangCode = if (srcLang.isBlank() || srcLang.equals("auto", ignoreCase = true)) "" else srcLang.uppercase()
        if (apiKey.isNotBlank()) {
            val endpoint = customEndpoint.ifBlank {
                if (apiKey.endsWith(":fx")) DEFAULT_DEEPL_FREE_URL else DEFAULT_DEEPL_PRO_URL
            }
            validateSafeEndpoint(endpoint, "DeepL")
            val textArr = JSONArray().apply { payloads.forEach { put(it) } }
            val json = JSONObject().apply {
                put("text", textArr)
                put("target_lang", targetLangCode)
                if (sourceLangCode.isNotBlank()) put("source_lang", sourceLangCode)
            }
            val request = Request.Builder()
                .url(endpoint)
                .addHeader("Authorization", "DeepL-Auth-Key $apiKey")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val response = awaitHttpCall(client, request)
            val raw = response.bodyText
            if (!response.isSuccessful) {
                throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
            }
            val translations = parseJsonObjectSafe(raw, "DeepL").optJSONArray("translations")
            return payloads.indices.map { i ->
                val text = translations?.optJSONObject(i)?.optString("text", "").orEmpty()
                val decoded = decodeHtmlEntities(text)
                if (decoded.isBlank() && payloads[i].isNotBlank()) {
                    throw IllegalStateException("أعاد DeepL استجابة فارغة عند العنصر #$i.")
                }
                decoded
            }
        }
        val sem = Semaphore(4)
        return coroutineScope {
            payloads.map { single ->
                async {
                    sem.withPermit {
                        translatePayload(client, single, srcLang, dstLang, config, false, retryAttempt)
                    }
                }
            }.awaitAll()
        }
    }

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val apiKey = config.apiKeyFor(TranslationEngine.DEEPL)
        val customEndpoint = config.endpointFor(TranslationEngine.DEEPL).ifBlank { urlOverride.orEmpty() }
        val targetLangCode = dstLang.ifBlank { "AR" }.uppercase()
        val sourceLangCode = if (srcLang.isBlank() || srcLang.equals("auto", ignoreCase = true)) "" else srcLang.uppercase()

        if (apiKey.isNotBlank()) {
            return translateBatchPayloads(client, listOf(payload), srcLang, dstLang, config, retryAttempt).first()
        }

        require(customEndpoint.isNotBlank()) {
            "محرك DeepL يحتاج مفتاح DeepL API أو رابط خادم DeepLX في الإعدادات."
        }
        validateSafeEndpoint(customEndpoint, "DeepLX")
        val json = JSONObject().apply {
            put("text", payload)
            put("source_lang", sourceLangCode.ifBlank { "EN" })
            put("target_lang", targetLangCode)
        }
        val request = Request.Builder()
            .url(customEndpoint)
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val response = awaitHttpCall(client, request)
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val obj = parseJsonObjectSafe(raw, "DeepLX")
        val text = obj.optString("data", "").ifBlank {
            obj.optJSONArray("translations")?.optJSONObject(0)?.optString("text", "").orEmpty()
        }
        val decoded = decodeHtmlEntities(text)
        require(decoded.isNotBlank()) { "أعاد خادم DeepLX استجابة فارغة." }
        return decoded
    }
}

class LibreTranslateProvider(
    private val urlOverride: String? = null
) : MachineTranslationProvider {

    companion object {
        const val DEFAULT_LIBRE_ENDPOINT = "https://libretranslate.com/translate"
    }

    override val engine: TranslationEngine = TranslationEngine.LIBRE_TRANSLATE
    override val maxCharsPerSegment: Int = 750
    override val supportsBatchDelimiter: Boolean = false

    override fun isRunnable(config: EngineConfig): Boolean {
        val key = config.apiKeyFor(TranslationEngine.LIBRE_TRANSLATE)
        val endpoint = config.endpointFor(TranslationEngine.LIBRE_TRANSLATE).ifBlank { urlOverride.orEmpty() }
        return key.isNotBlank() || endpoint.isNotBlank()
    }

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val endpointUrl = config.endpointFor(TranslationEngine.LIBRE_TRANSLATE)
            .ifBlank { urlOverride ?: DEFAULT_LIBRE_ENDPOINT }
        validateSafeEndpoint(endpointUrl, "LibreTranslate")
        val apiKey = config.apiKeyFor(TranslationEngine.LIBRE_TRANSLATE)
        val json = JSONObject().apply {
            put("q", payload)
            put("source", srcLang.ifBlank { "en" })
            put("target", dstLang.ifBlank { "ar" })
            put("format", "text")
            if (apiKey.isNotBlank()) put("api_key", apiKey)
        }
        val request = Request.Builder()
            .url(endpointUrl)
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val response = awaitHttpCall(client, request)
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val text = parseJsonObjectSafe(raw, "LibreTranslate").optString("translatedText", "")
        val decoded = decodeHtmlEntities(text)
        require(decoded.isNotBlank()) { "أعاد خادم LibreTranslate استجابة فارغة." }
        return decoded
    }
}

class MyMemoryProvider(
    private val urlOverride: String? = null
) : MachineTranslationProvider {

    companion object {
        const val DEFAULT_MYMEMORY_BASE = "https://api.mymemory.translated.net/get"
    }

    override val engine: TranslationEngine = TranslationEngine.MYMEMORY
    override val maxCharsPerSegment: Int = 380
    override val supportsBatchDelimiter: Boolean = false

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val baseUrl = config.endpointFor(TranslationEngine.MYMEMORY)
            .ifBlank { urlOverride ?: DEFAULT_MYMEMORY_BASE }
        val src = if (srcLang.isBlank() || srcLang.equals("auto", ignoreCase = true)) "en" else srcLang
        val dst = dstLang.ifBlank { "ar" }
        val url = baseUrl.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", payload)
            .addQueryParameter("langpair", "$src|$dst")
            .build()
        val request = Request.Builder()
            .url(url)
            .addHeader("User-Agent", GoogleTranslateProvider.USER_AGENT)
            .get()
            .build()
        val response = awaitHttpCall(client, request)
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val obj = parseJsonObjectSafe(raw, "MyMemory")
        val status = obj.optInt("responseStatus", 200)
        if (status != 200) {
            throw ApiHttpException(status, obj.optString("responseDetails", "خطأ من MyMemory"))
        }
        val rawText = obj.optJSONObject("responseData")?.optString("translatedText", "").orEmpty()
        val decoded = decodeHtmlEntities(rawText)
        require(decoded.isNotBlank()) { "أعاد MyMemory نصاً فارغاً." }
        return decoded
    }
}

class OpenAiCompatibleProvider : MachineTranslationProvider {

    companion object {
        const val DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions"
    }

    override val engine: TranslationEngine = TranslationEngine.OPENAI_COMPATIBLE
    override val maxCharsPerSegment: Int = 1400
    override val supportsBatchDelimiter: Boolean = false
    override val supportsNativeJsonBatch: Boolean = true
    override val maxNativeBatchItems: Int = 12

    // Supports both API-key cloud services (OpenAI/OpenRouter/Groq) AND keyless local open-source endpoints (Ollama/LM Studio/vLLM)
    override fun isRunnable(config: EngineConfig): Boolean =
        config.apiKeyFor(TranslationEngine.OPENAI_COMPATIBLE).isNotBlank() ||
            config.endpointFor(TranslationEngine.OPENAI_COMPATIBLE).isNotBlank()

    override suspend fun translateBatchPayloads(
        client: OkHttpClient,
        payloads: List<String>,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        retryAttempt: Int
    ): List<String> {
        if (payloads.isEmpty()) return emptyList()
        if (payloads.size == 1) {
            return listOf(translatePayload(client, payloads[0], srcLang, dstLang, config, false, retryAttempt))
        }
        val apiKey = config.apiKeyFor(TranslationEngine.OPENAI_COMPATIBLE)
        val endpointUrl = config.endpointFor(TranslationEngine.OPENAI_COMPATIBLE)
            .ifBlank { DEFAULT_OPENAI_ENDPOINT }
        validateSafeEndpoint(endpointUrl, "OpenAI/Open-Source AI")
        val model = config.modelFor(TranslationEngine.OPENAI_COMPATIBLE)

        val numberedList = JSONArray().apply {
            payloads.forEachIndexed { idx, text ->
                put(JSONObject().put("id", idx).put("text", text))
            }
        }
        val reqJson = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(
                    JSONObject().put("role", "system").put(
                        "content",
                        "Translate every game string in the JSON array from $srcLang to $dstLang using natural Arabic (${config.arabicStyleMode.labelAr}). " +
                            "Preserve [PH_x], %s, %1\$s, %d, {0}, and tags verbatim. Return ONLY a JSON array of objects [{\"id\":0,\"ar\":\"...\"},...]."
                    )
                )
                put(JSONObject().put("role", "user").put("content", numberedList.toString()))
            })
        }
        val reqBuilder = Request.Builder()
            .url(endpointUrl)
            .post(reqJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        val response = awaitHttpCall(client, reqBuilder.build())
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val content = parseJsonObjectSafe(raw, "OpenAI/Open-Source AI")
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            .orEmpty()
            .trim()
        val jsonSlice = content
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val parsedMap = runCatching {
            val arr = if (jsonSlice.startsWith("[")) JSONArray(jsonSlice) else JSONObject(jsonSlice).optJSONArray("items")
            val map = HashMap<Int, String>(payloads.size)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    if (o != null) {
                        val id = o.optInt("id", o.optInt("index", i))
                        val tr = o.optString("ar", o.optString("translatedArabic", "")).trim()
                        if (tr.isNotBlank()) map[id] = tr
                    } else if (arr.length() == payloads.size) {
                        val tr = arr.optString(i, "").trim()
                        if (tr.isNotBlank()) map[i] = tr
                    }
                }
            }
            map
        }.getOrDefault(emptyMap())

        if (parsedMap.size == payloads.size) {
            return payloads.indices.map { i -> parsedMap[i]!! }
        }

        // Fallback gracefully to bounded parallel single calls if an open-source model didn't return strict JSON array
        val sem = Semaphore(4)
        return coroutineScope {
            payloads.map { single ->
                async {
                    sem.withPermit {
                        translatePayload(client, single, srcLang, dstLang, config, false, retryAttempt)
                    }
                }
            }.awaitAll()
        }
    }

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val apiKey = config.apiKeyFor(TranslationEngine.OPENAI_COMPATIBLE)
        val endpointUrl = config.endpointFor(TranslationEngine.OPENAI_COMPATIBLE)
            .ifBlank { DEFAULT_OPENAI_ENDPOINT }
        require(apiKey.isNotBlank() || config.endpointFor(TranslationEngine.OPENAI_COMPATIBLE).isNotBlank()) {
            "محرك OpenAI/Open-Source يحتاج مفتاح API أو رابط خادم محلي (مثل Ollama)."
        }
        validateSafeEndpoint(endpointUrl, "OpenAI/Open-Source AI")
        val model = config.modelFor(TranslationEngine.OPENAI_COMPATIBLE)

        val reqJson = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(
                    JSONObject().put("role", "system").put(
                        "content",
                        "Translate game text naturally from $srcLang to $dstLang (${config.arabicStyleMode.labelAr}). Preserve [PH_x], %s, %1\$s, {0}, and tags verbatim. Return ONLY the translated text."
                    )
                )
                put(JSONObject().put("role", "user").put("content", payload))
            })
        }
        val reqBuilder = Request.Builder()
            .url(endpointUrl)
            .post(reqJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        val response = awaitHttpCall(client, reqBuilder.build())
        val raw = response.bodyText
        if (!response.isSuccessful) {
            throw ApiHttpException(response.code, raw.take(220).ifBlank { response.message }, response.retryAfterSeconds)
        }
        val text = parseJsonObjectSafe(raw, "OpenAI/Open-Source AI")
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            .orEmpty()
        require(text.isNotBlank()) { "أعاد الخادم استجابة فارغة." }
        return text
    }
}

class GeminiAiProvider : MachineTranslationProvider {
    override val engine: TranslationEngine = TranslationEngine.GEMINI_AI
    override val maxCharsPerSegment: Int = 2400
    override val supportsBatchDelimiter: Boolean = false
    override val supportsNativeJsonBatch: Boolean = true
    override val maxNativeBatchItems: Int = 12

    override fun isRunnable(config: EngineConfig): Boolean =
        TranslationEngine.GEMINI_AI in config.enabledEngines

    override suspend fun translateBatchPayloads(
        client: OkHttpClient,
        payloads: List<String>,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        retryAttempt: Int
    ): List<String> {
        if (payloads.isEmpty()) return emptyList()
        if (payloads.size == 1) {
            return listOf(translatePayload(client, payloads[0], srcLang, dstLang, config, false, retryAttempt))
        }
        val res = com.example.core.ai.FirebaseAiService.translateBatchStructured(
            payloads = payloads,
            srcLang = srcLang,
            dstLang = dstLang,
            styleLabel = config.arabicStyleMode.labelAr,
            modelOption = config.geminiModelMode
        )
        return res.getOrElse { ex ->
            throw IllegalStateException(ex.message ?: "تعذر تنفيذ الدفعة عبر Gemini.", ex)
        }.translations
    }

    override suspend fun translatePayload(
        client: OkHttpClient,
        payload: String,
        srcLang: String,
        dstLang: String,
        config: EngineConfig,
        preferFallback: Boolean,
        retryAttempt: Int
    ): String {
        val result = com.example.core.ai.FirebaseAiService.translateWithSemanticPipeline(
            sourceText = payload,
            filePath = "mod_text",
            textTypeHint = if (payload.length > 65 || payload.contains('?')) "DIALOGUE" else "GENERAL",
            contextSummary = "Translate from $srcLang to $dstLang preserving all [PH_x] markers verbatim.",
            fewShotExamples = emptyList(),
            feedbackRules = emptyList(),
            protectedTokens = emptyList(),
            styleLabel = config.arabicStyleMode.labelAr,
            modelOption = config.geminiModelMode
        )
        val out = result.getOrNull()?.translatedArabic?.trim()
        if (!out.isNullOrBlank()) return out
        val err = result.exceptionOrNull()?.message ?: "تعذر الاتصال بنموذج Gemini عبر Firebase AI Logic."
        throw IllegalStateException(err)
    }
}

class TranslationProviderRegistry(
    endpointOverrides: EngineEndpointOverrides = EngineEndpointOverrides(),
    primaryUrl: String? = null,
    fallbackUrl: String? = null
) {
    private val providers = linkedMapOf<TranslationEngine, MachineTranslationProvider>()

    init {
        register(GeminiAiProvider())
        register(
            GoogleTranslateProvider(
                primaryUrl = endpointOverrides.googlePrimaryUrl ?: primaryUrl,
                fallbackUrl = endpointOverrides.googleFallbackUrl ?: fallbackUrl
            )
        )
        register(
            MicrosoftTranslatorProvider(
                authUrlOverride = endpointOverrides.microsoftAuthUrl,
                translateUrlOverride = endpointOverrides.microsoftTranslateUrl
            )
        )
        register(DeepLProvider(urlOverride = endpointOverrides.deeplUrl))
        register(LibreTranslateProvider(urlOverride = endpointOverrides.libreTranslateUrl))
        register(MyMemoryProvider(urlOverride = endpointOverrides.myMemoryUrl))
        register(OpenAiCompatibleProvider())
    }

    fun register(provider: MachineTranslationProvider) {
        providers[provider.engine] = provider
    }

    fun get(engine: TranslationEngine): MachineTranslationProvider =
        providers[engine] ?: error("لا يوجد مزود مسجل للمحرك ${engine.name}")

    fun runnableEngines(config: EngineConfig): List<MachineTranslationProvider> =
        config.orderedActiveEngines()
            .mapNotNull { providers[it] }
            .filter { it.isRunnable(config) }
}
