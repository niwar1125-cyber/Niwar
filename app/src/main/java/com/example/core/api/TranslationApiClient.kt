package com.example.core.api

import com.example.core.arabic.ArabicPzShaper
import com.example.core.qa.PlaceholderProtector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.pow

/**
 * Live per-engine latency & circuit-breaker telemetry so concurrent translation runs
 * prefer the fastest healthy engine and automatically bypass throttled or failing endpoints.
 */
class EnginePerformanceTracker {
    data class Metrics(
        val ewmaLatencyMs: Double = 350.0,
        val successCount: Long = 0L,
        val failureCount: Long = 0L,
        val consecutiveFailures: Int = 0,
        val cooldownUntilMs: Long = 0L
    )

    private val stats = ConcurrentHashMap<TranslationEngine, Metrics>()
    private val roundRobinCounter = AtomicInteger(0)

    fun snapshot(): Map<TranslationEngine, Metrics> = stats.toMap()

    fun isInCooldown(engine: TranslationEngine, nowMs: Long = System.currentTimeMillis()): Boolean {
        val m = stats[engine] ?: return false
        return m.cooldownUntilMs > nowMs
    }

    fun recordSuccess(engine: TranslationEngine, latencyMs: Long) {
        val clampedLat = latencyMs.coerceIn(1L, 30_000L).toDouble()
        stats.compute(engine) { _, prev ->
            if (prev == null) {
                Metrics(ewmaLatencyMs = clampedLat, successCount = 1L)
            } else {
                val updatedEwma = if (prev.successCount == 0L) clampedLat else (prev.ewmaLatencyMs * 0.65) + (clampedLat * 0.35)
                prev.copy(
                    ewmaLatencyMs = updatedEwma,
                    successCount = prev.successCount + 1L,
                    consecutiveFailures = 0,
                    cooldownUntilMs = 0L
                )
            }
        }
    }

    fun recordFailure(engine: TranslationEngine, isRateLimit: Boolean, nowMs: Long = System.currentTimeMillis()) {
        stats.compute(engine) { _, prev ->
            val current = prev ?: Metrics()
            val streak = current.consecutiveFailures + 1
            val cooldownMs = when {
                isRateLimit -> (10_000L * min(3, streak))
                streak >= 2 -> 8_000L * min(3, streak - 1)
                else -> 0L
            }
            current.copy(
                failureCount = current.failureCount + 1L,
                consecutiveFailures = streak,
                cooldownUntilMs = if (cooldownMs > 0L) nowMs + cooldownMs else current.cooldownUntilMs
            )
        }
    }

    fun rankProvidersForFastParallel(
        providers: List<MachineTranslationProvider>,
        primaryEngine: TranslationEngine,
        rotateAmongTopFast: Boolean = true
    ): List<MachineTranslationProvider> {
        if (providers.size <= 1) return providers
        val now = System.currentTimeMillis()
        val sorted = providers.sortedWith(
            compareBy<MachineTranslationProvider>(
                { if (isInCooldown(it.engine, now)) 1 else 0 },
                { if (it.supportsBatchDelimiter || it.supportsNativeJsonBatch) 0 else 1 },
                {
                    val m = stats[it.engine]
                    val base = m?.ewmaLatencyMs ?: when (it.engine) {
                        TranslationEngine.GOOGLE_TRANSLATE -> 160.0
                        TranslationEngine.MICROSOFT_TRANSLATOR -> 180.0
                        TranslationEngine.DEEPL -> 210.0
                        TranslationEngine.GEMINI_AI -> 320.0
                        TranslationEngine.MYMEMORY -> 450.0
                        TranslationEngine.LIBRE_TRANSLATE -> 550.0
                        TranslationEngine.OPENAI_COMPATIBLE -> 420.0
                    }
                    if (it.engine == primaryEngine && (m?.consecutiveFailures ?: 0) == 0) base * 0.9 else base
                }
            )
        )
        if (!rotateAmongTopFast || sorted.size < 2) return sorted

        // Distribute parallel batch load between top-2 fast batch-capable healthy engines
        val topFastBatched = sorted.take(2).filter {
            !isInCooldown(it.engine, now) && (it.supportsBatchDelimiter || it.supportsNativeJsonBatch)
        }
        if (topFastBatched.size == 2) {
            val pick = roundRobinCounter.getAndIncrement() % 2
            if (pick == 1) {
                return listOf(sorted[1], sorted[0]) + sorted.drop(2)
            }
        }
        return sorted
    }

    fun reset() {
        stats.clear()
        roundRobinCounter.set(0)
    }
}

/**
 * Multi-engine translation client supporting:
 * - Google Translate (free keyless GTX + mirror + fallback)
 * - Microsoft Translator (free keyless Edge/Bing JWT + native v3 JSON array batching)
 * - DeepL Translator (native array batching with API key or DeepLX)
 * - LibreTranslate / MyMemory / OpenAI-compatible / Gemini AI
 *
 * Uses a persistent shared OkHttp ConnectionPool + Dispatcher, native multi-item batching,
 * EWMA engine speed tracking with cooldown circuit breakers, and bounded parallel chunking.
 */
class TranslationApiClient(
    private val baseClient: OkHttpClient = SHARED_POOL_CLIENT,
    private val primaryUrl: String? = null,
    private val fallbackUrl: String? = null,
    private val endpointOverrides: EngineEndpointOverrides = EngineEndpointOverrides()
) {

    companion object {
        const val DEFAULT_PRIMARY_BASE = GoogleTranslateProvider.DEFAULT_PRIMARY_BASE
        const val DEFAULT_MIRROR_BASE = GoogleTranslateProvider.DEFAULT_MIRROR_BASE
        const val DEFAULT_FALLBACK_BASE = GoogleTranslateProvider.DEFAULT_FALLBACK_BASE
        const val DEFAULT_MYMEMORY_BASE = MyMemoryProvider.DEFAULT_MYMEMORY_BASE
        const val DEFAULT_LIBRE_ENDPOINT = LibreTranslateProvider.DEFAULT_LIBRE_ENDPOINT
        const val DEFAULT_OPENAI_ENDPOINT = OpenAiCompatibleProvider.DEFAULT_OPENAI_ENDPOINT

        val DEFAULT_PROTECTED_PROPER_NOUNS = listOf("Project Zomboid")

        private const val BATCH_SEP_TOKEN = "[[91820]]"
        private const val MAX_BATCH_CHARS = 4600

        private val SHARED_POOL_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(20, 5, TimeUnit.MINUTES))
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 64
                        maxRequestsPerHost = 16
                    }
                )
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        private val ARABIC_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]""")
        private val LATIN_WORD_REGEX = Regex("""[A-Za-z]{3,}""")
        private val ANY_LATIN_REGEX = Regex("""[A-Za-z]""")
        private val BATCH_SPLIT_REGEX = Regex("""\s*\[\s*\[?\s*[9٩]\s*[1١]\s*[8٨]\s*[2٢]\s*[0٠]\s*\]?\s*\]\s*""")
        private val STRAY_SEP_ARTIFACT_REGEX = Regex(
            """<\s*PZ_9182_[^>]*>|\[\s*\[\s*[9٩]\s*[1١]\s*[8٨]\s*[2٢]\s*[0٠]\s*\]\s*\]|PZ_9182_SEP""",
            RegexOption.IGNORE_CASE
        )
        private val PH_MASK_ONLY_REGEX = Regex("""(?:\[\[?\s*|\b)P\s*H[\s_\-]*\d+(?:\s*\]?\]|\b)""", RegexOption.IGNORE_CASE)
        private val INVISIBLE_OR_FORMAT_REGEX = Regex("""[\u061C\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD\uFFFD]""")
        private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2000-\u200A\u202F\u205F]""")

        internal fun sanitizeEngineText(raw: String): String {
            if (raw.isEmpty()) return raw
            return raw
                .replace(STRAY_SEP_ARTIFACT_REGEX, " ")
                .replace(UNICODE_SPACE_REGEX, " ")
                .replace(INVISIBLE_OR_FORMAT_REGEX, "")
        }
    }

    val performanceTracker = EnginePerformanceTracker()
    private val clientsByTimeout = ConcurrentHashMap<Int, OkHttpClient>()

    private fun clientForTimeout(timeoutSeconds: Int): OkHttpClient {
        return clientsByTimeout.computeIfAbsent(timeoutSeconds.coerceIn(5, 120)) { t ->
            baseClient.newBuilder()
                .connectTimeout(t.toLong(), TimeUnit.SECONDS)
                .readTimeout(t.toLong(), TimeUnit.SECONDS)
                .writeTimeout(t.toLong(), TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }

    private val registry = TranslationProviderRegistry(
        endpointOverrides = endpointOverrides,
        primaryUrl = primaryUrl,
        fallbackUrl = fallbackUrl
    )

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    private data class ProtectedItem(
        val item: TranslationBatchItem,
        val leadingWs: String,
        val trailingWs: String,
        val maskedPayload: String,
        val markers: List<String>,
        val hasTranslatableLatinWords: Boolean
    )

    suspend fun testEngineConnection(
        config: EngineConfig = EngineConfig(),
        timeoutSeconds: Int = 15
    ): EngineTestResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val sample = "Wooden Plank"
        val singleEngineConfig = config.copy(
            multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
            enabledEngines = setOf(config.engine)
        )
        val res = translateBatchWithRetry(
            batch = listOf(TranslationBatchItem(1L, "probe", "probe.txt", sample)),
            timeoutSeconds = timeoutSeconds,
            maxRetries = 1,
            engineConfig = singleEngineConfig
        )
        val latency = System.currentTimeMillis() - started
        val translated = res.accepted[1L] ?: res.needsReview[1L]?.first
        val usedModel = res.activeModelName.ifBlank {
            config.activeModelDisplayFor(config.engine, isComplexTask = false)
        }
        if (!translated.isNullOrBlank()) {
            EngineTestResult(
                success = true,
                engineLabel = config.engine.labelAr,
                latencyMs = latency,
                sampleOutput = translated,
                detailMessage = "الاتصال ناجح (${latency} ms · $usedModel): \"$sample\" ⇢ \"$translated\"",
                engine = config.engine,
                modelUsed = usedModel
            )
        } else {
            EngineTestResult(
                success = false,
                engineLabel = config.engine.labelAr,
                latencyMs = latency,
                detailMessage = res.errorMessage ?: "تعذر الحصول على استجابة من محرك ${config.engine.labelAr}.",
                engine = config.engine,
                modelUsed = usedModel
            )
        }
    }

    suspend fun translateBatchWithRetry(
        batch: List<TranslationBatchItem>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig = EngineConfig(),
        protectedProperNouns: List<String> = DEFAULT_PROTECTED_PROPER_NOUNS,
        onRetryStatus: (String) -> Unit = {}
    ): BatchTranslationOutcome = withContext(Dispatchers.IO) {
        val batchStartMs = System.currentTimeMillis()
        if (batch.isEmpty()) {
            return@withContext BatchTranslationOutcome(emptyMap(), emptyMap(), emptyList())
        }

        val client = clientForTimeout(timeoutSeconds)

        val accepted = LinkedHashMap<Long, String>()
        val needsReview = LinkedHashMap<Long, Pair<String, String>>()
        val failedIds = mutableListOf<Long>()
        val winningEngines = LinkedHashMap<Long, TranslationEngine>()
        val reviewEngines = LinkedHashMap<Long, TranslationEngine>()
        val attemptStats = mutableListOf<EngineAttemptRecord>()

        val toTranslate = mutableListOf<ProtectedItem>()
        val isTargetArabic = engineConfig.targetLang.equals("ar", ignoreCase = true)
        val protectedSet = protectedProperNouns.toSet()

        for (item in batch) {
            currentCoroutineContext().ensureActive()
            if (item.sourceText.isBlank()) {
                failedIds.add(item.entryId)
                continue
            }

            if (isTargetArabic &&
                ARABIC_REGEX.containsMatchIn(item.sourceText) &&
                !LATIN_WORD_REGEX.containsMatchIn(item.sourceText.replace(Regex("""<[^>]+>"""), ""))
            ) {
                accepted[item.entryId] = ArabicPzShaper.unshapeToStandardArabic(item.sourceText)
                continue
            }

            val raw = item.sourceText
            val trimmedStart = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
            val trimmedEnd = raw.indexOfLast { !it.isWhitespace() }.let { if (it < 0) raw.length else it + 1 }
            val leadingWs = raw.substring(0, trimmedStart)
            val core = raw.substring(trimmedStart, trimmedEnd)
            val trailingWs = raw.substring(trimmedEnd)

            val (masked, markers) = PlaceholderProtector.protectWithMarkers(core, protectedProperNouns)
            val withoutMarkers = masked.replace(PH_MASK_ONLY_REGEX, "")

            if (!ANY_LATIN_REGEX.containsMatchIn(withoutMarkers) && !ARABIC_REGEX.containsMatchIn(withoutMarkers)) {
                accepted[item.entryId] = raw
                continue
            }

            toTranslate.add(
                ProtectedItem(
                    item = item,
                    leadingWs = leadingWs,
                    trailingWs = trailingWs,
                    maskedPayload = masked,
                    markers = markers,
                    hasTranslatableLatinWords = LATIN_WORD_REGEX.containsMatchIn(withoutMarkers)
                )
            )
        }

        if (toTranslate.isEmpty()) {
            return@withContext BatchTranslationOutcome(
                accepted = accepted,
                needsReview = needsReview,
                failedIds = failedIds,
                durationMs = System.currentTimeMillis() - batchStartMs
            )
        }

        val runnableProviders = registry.runnableEngines(engineConfig)
        if (runnableProviders.isEmpty()) {
            val primaryProvider = registry.get(engineConfig.engine)
            val errMsg = when (engineConfig.engine) {
                TranslationEngine.LIBRE_TRANSLATE ->
                    "محرك LibreTranslate يتطلب إدخال رابط خادم خاص أو مفتاح API في الإعدادات (أو فعّل Google/Microsoft)."
                TranslationEngine.DEEPL ->
                    "محرك DeepL يتطلب مفتاح DeepL API أو رابط خادم DeepLX في الإعدادات."
                TranslationEngine.OPENAI_COMPATIBLE ->
                    "محرك OpenAI/الخادم المتوافق يتطلب رابط Endpoint (مثل Ollama محلي) أو مفتاح API."
                else ->
                    "لا يوجد محرك ترجمة جاهز ومفعل؛ تحقق من الإعدادات أو فعّل Google/Microsoft/MyMemory."
            }
            toTranslate.forEach { p ->
                failedIds.add(p.item.entryId)
                attemptStats.add(
                    EngineAttemptRecord(
                        engine = primaryProvider.engine,
                        succeeded = false,
                        acceptedQuality = false,
                        latencyMs = 0L,
                        errorMessage = errMsg
                    )
                )
            }
            return@withContext BatchTranslationOutcome(
                accepted = accepted,
                needsReview = needsReview,
                failedIds = failedIds,
                errorMessage = errMsg,
                engineAttemptStats = attemptStats,
                durationMs = System.currentTimeMillis() - batchStartMs
            )
        }

        val reqSuccessCounter = AtomicInteger(0)
        val reqFailureCounter = AtomicInteger(0)

        when {
            engineConfig.multiEngineMode == MultiEngineMode.SMART_COMPARE && runnableProviders.size > 1 -> {
                executeSmartCompareBatch(
                    client = client,
                    items = toTranslate,
                    providers = runnableProviders,
                    timeoutSeconds = timeoutSeconds,
                    maxRetries = maxRetries,
                    engineConfig = engineConfig,
                    isTargetArabic = isTargetArabic,
                    protectedSet = protectedSet,
                    onRetryStatus = onRetryStatus,
                    accepted = accepted,
                    needsReview = needsReview,
                    failedIds = failedIds,
                    winningEngines = winningEngines,
                    reviewEngines = reviewEngines,
                    attemptStats = attemptStats,
                    reqSuccessCounter = reqSuccessCounter,
                    reqFailureCounter = reqFailureCounter
                )
            }
            engineConfig.multiEngineMode == MultiEngineMode.FAST_PARALLEL -> {
                val speedRanked = performanceTracker.rankProvidersForFastParallel(
                    providers = runnableProviders,
                    primaryEngine = engineConfig.engine,
                    rotateAmongTopFast = true
                )
                executeFallbackPriorityBatch(
                    client = client,
                    items = toTranslate,
                    providers = speedRanked,
                    timeoutSeconds = timeoutSeconds,
                    maxRetries = maxRetries,
                    engineConfig = engineConfig,
                    isTargetArabic = isTargetArabic,
                    protectedSet = protectedSet,
                    onRetryStatus = onRetryStatus,
                    accepted = accepted,
                    needsReview = needsReview,
                    failedIds = failedIds,
                    winningEngines = winningEngines,
                    reviewEngines = reviewEngines,
                    attemptStats = attemptStats,
                    reqSuccessCounter = reqSuccessCounter,
                    reqFailureCounter = reqFailureCounter
                )
            }
            else -> {
                executeFallbackPriorityBatch(
                    client = client,
                    items = toTranslate,
                    providers = runnableProviders,
                    timeoutSeconds = timeoutSeconds,
                    maxRetries = maxRetries,
                    engineConfig = engineConfig,
                    isTargetArabic = isTargetArabic,
                    protectedSet = protectedSet,
                    onRetryStatus = onRetryStatus,
                    accepted = accepted,
                    needsReview = needsReview,
                    failedIds = failedIds,
                    winningEngines = winningEngines,
                    reviewEngines = reviewEngines,
                    attemptStats = attemptStats,
                    reqSuccessCounter = reqSuccessCounter,
                    reqFailureCounter = reqFailureCounter
                )
            }
        }

        val sawRateLimit = attemptStats.any {
            val msg = it.errorMessage.orEmpty()
            !it.succeeded && (msg.contains("429") || msg.contains("403"))
        }
        val lastError = attemptStats.lastOrNull { !it.succeeded && !it.errorMessage.isNullOrBlank() }?.errorMessage
        val fastestWin = winningEngines.values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: reviewEngines.values.firstOrNull()
        val hasComplex = toTranslate.any { it.item.sourceText.length > 65 || it.item.sourceText.contains('?') }
        val activeModel = attemptStats.firstOrNull { it.succeeded && it.modelUsed.isNotBlank() }?.modelUsed
            ?: engineConfig.activeModelDisplayFor(fastestWin ?: runnableProviders.first().engine, hasComplex)

        BatchTranslationOutcome(
            accepted = accepted,
            needsReview = needsReview,
            failedIds = failedIds,
            errorMessage = lastError,
            rateLimited = sawRateLimit,
            winningEngines = winningEngines,
            reviewEngines = reviewEngines,
            engineAttemptStats = attemptStats,
            fastestEngineUsed = fastestWin,
            activeModelName = activeModel,
            successfulRequests = reqSuccessCounter.get(),
            failedRequests = reqFailureCounter.get(),
            durationMs = System.currentTimeMillis() - batchStartMs
        )
    }

    private suspend fun executeSmartCompareBatch(
        client: OkHttpClient,
        items: List<ProtectedItem>,
        providers: List<MachineTranslationProvider>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        isTargetArabic: Boolean,
        protectedSet: Set<String>,
        onRetryStatus: (String) -> Unit,
        accepted: MutableMap<Long, String>,
        needsReview: MutableMap<Long, Pair<String, String>>,
        failedIds: MutableList<Long>,
        winningEngines: MutableMap<Long, TranslationEngine>,
        reviewEngines: MutableMap<Long, TranslationEngine>,
        attemptStats: MutableList<EngineAttemptRecord>,
        reqSuccessCounter: AtomicInteger,
        reqFailureCounter: AtomicInteger
    ) {
        val perItemCandidates = LinkedHashMap<Long, MutableList<EvaluatedCandidate>>()
        items.forEach { perItemCandidates[it.item.entryId] = mutableListOf() }

        val providerSem = Semaphore(min(4, providers.size.coerceAtLeast(1)))
        val providerResults = coroutineScope {
            providers.map { provider ->
                async {
                    providerSem.withPermit {
                        currentCoroutineContext().ensureActive()
                        runProviderOverItems(
                            client = client,
                            provider = provider,
                            items = items,
                            timeoutSeconds = timeoutSeconds,
                            maxRetries = min(2, maxRetries),
                            engineConfig = engineConfig,
                            onRetryStatus = onRetryStatus
                        )
                    }
                }
            }.awaitAll()
        }

        for (pRes in providerResults) {
            val provider = pRes.provider
            val itemMap = pRes.outputs
            val errorMap = pRes.errors
            val latencyMap = pRes.latencies
            reqSuccessCounter.addAndGet(pRes.requestSuccessCount)
            reqFailureCounter.addAndGet(pRes.requestFailureCount)
            for (p in items) {
                val id = p.item.entryId
                val rawOut = itemMap[id]
                val err = errorMap[id]
                val lat = latencyMap[id] ?: 0L
                val isComplex = p.item.sourceText.length > 65 || p.item.sourceText.contains('?')
                val usedModel = engineConfig.activeModelDisplayFor(provider.engine, isComplex)
                if (rawOut == null) {
                    attemptStats.add(
                        EngineAttemptRecord(
                            engine = provider.engine,
                            succeeded = false,
                            acceptedQuality = false,
                            latencyMs = lat,
                            errorMessage = err ?: "فشل ${provider.engine.labelAr}",
                            modelUsed = usedModel
                        )
                    )
                    continue
                }
                val cleaned = TranslationQualityJudge.cleanCandidate(
                    sourceText = p.item.sourceText,
                    rawCandidateCore = rawOut,
                    leadingWs = p.leadingWs,
                    trailingWs = p.trailingWs,
                    markers = p.markers,
                    filePath = p.item.filePath,
                    isTargetArabic = isTargetArabic,
                    styleMode = engineConfig.arabicStyleMode,
                    uiRoleHint = p.item.uiRoleHint
                )
                val evaluated = TranslationQualityJudge.evaluateCandidate(
                    engine = provider.engine,
                    item = p.item,
                    cleanedText = cleaned,
                    rawText = rawOut,
                    hasTranslatableLatinWords = p.hasTranslatableLatinWords,
                    isTargetArabic = isTargetArabic,
                    protectedTerms = protectedSet
                )
                perItemCandidates[id]?.add(evaluated)
                attemptStats.add(
                    EngineAttemptRecord(
                        engine = provider.engine,
                        succeeded = evaluated.finalText.isNotBlank(),
                        acceptedQuality = evaluated.passedQa,
                        latencyMs = lat,
                        score = evaluated.score,
                        modelUsed = usedModel
                    )
                )
            }
        }

        for (p in items) {
            val id = p.item.entryId
            val candidates = perItemCandidates[id].orEmpty()
            val decision = TranslationQualityJudge.selectBestCandidate(candidates)
            val winner = decision.winner
            when {
                winner == null || winner.finalText.isBlank() -> failedIds.add(id)
                decision.accepted -> {
                    accepted[id] = winner.finalText
                    winningEngines[id] = winner.engine
                }
                else -> {
                    val reason = if (candidates.size > 1) {
                        "${decision.needsReviewReason ?: "تحتاج مراجعة"} (أفضل مرشح من ${winner.engine.shortName})"
                    } else {
                        decision.needsReviewReason ?: "تحتاج مراجعة جودة لغوية"
                    }
                    needsReview[id] = winner.finalText to reason
                    reviewEngines[id] = winner.engine
                }
            }
        }
    }

    private suspend fun executeFallbackPriorityBatch(
        client: OkHttpClient,
        items: List<ProtectedItem>,
        providers: List<MachineTranslationProvider>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        isTargetArabic: Boolean,
        protectedSet: Set<String>,
        onRetryStatus: (String) -> Unit,
        accepted: MutableMap<Long, String>,
        needsReview: MutableMap<Long, Pair<String, String>>,
        failedIds: MutableList<Long>,
        winningEngines: MutableMap<Long, TranslationEngine>,
        reviewEngines: MutableMap<Long, TranslationEngine>,
        attemptStats: MutableList<EngineAttemptRecord>,
        reqSuccessCounter: AtomicInteger,
        reqFailureCounter: AtomicInteger
    ) {
        val pendingItems = items.toMutableList()
        val collectedCandidates = LinkedHashMap<Long, MutableList<EvaluatedCandidate>>()
        items.forEach { collectedCandidates[it.item.entryId] = mutableListOf() }

        for ((providerIdx, provider) in providers.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (pendingItems.isEmpty()) break

            if (providerIdx > 0) {
                onRetryStatus("التبديل التلقائي إلى ${provider.engine.labelAr} لترجمة ${pendingItems.size} نصاً متبقياً…")
            }

            val pRes = runProviderOverItems(
                client = client,
                provider = provider,
                items = pendingItems,
                timeoutSeconds = timeoutSeconds,
                maxRetries = maxRetries,
                engineConfig = engineConfig,
                onRetryStatus = onRetryStatus
            )
            reqSuccessCounter.addAndGet(pRes.requestSuccessCount)
            reqFailureCounter.addAndGet(pRes.requestFailureCount)
            val itemMap = pRes.outputs
            val errorMap = pRes.errors
            val latencyMap = pRes.latencies

            val stillNeedingFallback = mutableListOf<ProtectedItem>()
            for (p in pendingItems) {
                val id = p.item.entryId
                val rawOut = itemMap[id]
                val err = errorMap[id]
                val lat = latencyMap[id] ?: 0L
                val isComplex = p.item.sourceText.length > 65 || p.item.sourceText.contains('?')
                val usedModel = engineConfig.activeModelDisplayFor(provider.engine, isComplex)
                if (rawOut == null) {
                    attemptStats.add(
                        EngineAttemptRecord(
                            engine = provider.engine,
                            succeeded = false,
                            acceptedQuality = false,
                            latencyMs = lat,
                            errorMessage = err,
                            modelUsed = usedModel
                        )
                    )
                    stillNeedingFallback.add(p)
                    continue
                }

                val cleaned = TranslationQualityJudge.cleanCandidate(
                    sourceText = p.item.sourceText,
                    rawCandidateCore = rawOut,
                    leadingWs = p.leadingWs,
                    trailingWs = p.trailingWs,
                    markers = p.markers,
                    filePath = p.item.filePath,
                    isTargetArabic = isTargetArabic,
                    styleMode = engineConfig.arabicStyleMode,
                    uiRoleHint = p.item.uiRoleHint
                )
                val evaluated = TranslationQualityJudge.evaluateCandidate(
                    engine = provider.engine,
                    item = p.item,
                    cleanedText = cleaned,
                    rawText = rawOut,
                    hasTranslatableLatinWords = p.hasTranslatableLatinWords,
                    isTargetArabic = isTargetArabic,
                    protectedTerms = protectedSet
                )
                collectedCandidates[id]?.add(evaluated)
                attemptStats.add(
                    EngineAttemptRecord(
                        engine = provider.engine,
                        succeeded = evaluated.finalText.isNotBlank(),
                        acceptedQuality = evaluated.passedQa,
                        latencyMs = lat,
                        score = evaluated.score,
                        modelUsed = usedModel
                    )
                )

                if (!evaluated.passedQa && providerIdx < providers.lastIndex) {
                    stillNeedingFallback.add(p)
                }
            }

            pendingItems.clear()
            pendingItems.addAll(stillNeedingFallback)
        }

        for (p in items) {
            val id = p.item.entryId
            val candidates = collectedCandidates[id].orEmpty()
            val decision = TranslationQualityJudge.selectBestCandidate(candidates)
            val winner = decision.winner
            when {
                winner == null || winner.finalText.isBlank() -> failedIds.add(id)
                decision.accepted -> {
                    accepted[id] = winner.finalText
                    winningEngines[id] = winner.engine
                }
                else -> {
                    needsReview[id] = winner.finalText to (decision.needsReviewReason ?: "تحتاج مراجعة جودة لغوية")
                    reviewEngines[id] = winner.engine
                }
            }
        }
    }

    private data class ProviderBatchResult(
        val provider: MachineTranslationProvider,
        val outputs: Map<Long, String>,
        val errors: Map<Long, String>,
        val latencies: Map<Long, Long>,
        val requestSuccessCount: Int,
        val requestFailureCount: Int
    )

    private suspend fun runProviderOverItems(
        client: OkHttpClient,
        provider: MachineTranslationProvider,
        items: List<ProtectedItem>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        onRetryStatus: (String) -> Unit
    ): ProviderBatchResult {
        val outputs = LinkedHashMap<Long, String>()
        val errors = LinkedHashMap<Long, String>()
        val latencies = LinkedHashMap<Long, Long>()
        if (items.isEmpty()) return ProviderBatchResult(provider, outputs, errors, latencies, 0, 0)

        // Intra-batch deduplication on maskedPayload to avoid redundant HTTP payloads
        val groupedByMasked = items.groupBy { it.maskedPayload }
        val uniqueItems = groupedByMasked.values.map { it.first() }

        val uniqueOutputs = LinkedHashMap<String, String>()
        val uniqueErrors = LinkedHashMap<String, String>()
        val uniqueLatencies = LinkedHashMap<String, Long>()
        val reqSuccess = AtomicInteger(0)
        val reqFailure = AtomicInteger(0)

        when {
            provider.supportsNativeJsonBatch && uniqueItems.size > 1 -> {
                val chunks = chunkForNativeJsonBatch(uniqueItems, provider.maxNativeBatchItems)
                val chunkSem = Semaphore(min(4, chunks.size))
                val chunkResults = coroutineScope {
                    chunks.map { chunk ->
                        async {
                            chunkSem.withPermit {
                                currentCoroutineContext().ensureActive()
                                val startMs = System.currentTimeMillis()
                                val res = runCatchingCancellable {
                                    translateNativeJsonChunkWithProvider(
                                        client = client,
                                        provider = provider,
                                        chunk = chunk,
                                        timeoutSeconds = timeoutSeconds,
                                        maxRetries = maxRetries,
                                        engineConfig = engineConfig,
                                        onRetryStatus = onRetryStatus
                                    )
                                }
                                val elapsed = maxOf(1L, System.currentTimeMillis() - startMs)
                                Triple(chunk, elapsed, res)
                            }
                        }
                    }.awaitAll()
                }
                for ((chunk, elapsed, res) in chunkResults) {
                    val perItemLat = maxOf(1L, elapsed / maxOf(1, chunk.size))
                    val list = res.getOrNull()
                    if (list == null) {
                        reqFailure.incrementAndGet()
                        val msg = res.exceptionOrNull()?.message ?: "تعذر الاتصال بمحرك ${provider.engine.labelAr}"
                        val is429 = msg.contains("429") || msg.contains("403")
                        performanceTracker.recordFailure(provider.engine, is429)
                        chunk.forEach {
                            uniqueErrors[it.maskedPayload] = msg
                            uniqueLatencies[it.maskedPayload] = perItemLat
                        }
                    } else {
                        reqSuccess.incrementAndGet()
                        performanceTracker.recordSuccess(provider.engine, elapsed)
                        chunk.forEachIndexed { idx, p ->
                            uniqueLatencies[p.maskedPayload] = perItemLat
                            val text = list.getOrNull(idx)?.trim().orEmpty()
                            if (text.isNotBlank()) {
                                uniqueOutputs[p.maskedPayload] = text
                            } else {
                                uniqueErrors[p.maskedPayload] = "استجابة فارغة من ${provider.engine.labelAr}"
                            }
                        }
                    }
                }
            }
            provider.supportsBatchDelimiter && uniqueItems.size > 1 -> {
                val chunks = chunkByCharacterBudget(uniqueItems)
                val chunkSem = Semaphore(min(4, chunks.size))
                val chunkResults = coroutineScope {
                    chunks.map { chunk ->
                        async {
                            chunkSem.withPermit {
                                currentCoroutineContext().ensureActive()
                                val startMs = System.currentTimeMillis()
                                val res = runCatchingCancellable {
                                    translateChunkWithProvider(
                                        client = client,
                                        provider = provider,
                                        chunk = chunk,
                                        timeoutSeconds = timeoutSeconds,
                                        maxRetries = maxRetries,
                                        engineConfig = engineConfig,
                                        onRetryStatus = onRetryStatus
                                    )
                                }
                                val elapsed = maxOf(1L, System.currentTimeMillis() - startMs)
                                Triple(chunk, elapsed, res)
                            }
                        }
                    }.awaitAll()
                }
                for ((chunk, elapsed, res) in chunkResults) {
                    val perItemLat = maxOf(1L, elapsed / maxOf(1, chunk.size))
                    val list = res.getOrNull()
                    if (list == null) {
                        reqFailure.incrementAndGet()
                        val msg = res.exceptionOrNull()?.message ?: "تعذر الاتصال بمحرك ${provider.engine.labelAr}"
                        val is429 = msg.contains("429") || msg.contains("403")
                        performanceTracker.recordFailure(provider.engine, is429)
                        chunk.forEach {
                            uniqueErrors[it.maskedPayload] = msg
                            uniqueLatencies[it.maskedPayload] = perItemLat
                        }
                    } else {
                        reqSuccess.incrementAndGet()
                        performanceTracker.recordSuccess(provider.engine, elapsed)
                        chunk.forEachIndexed { idx, p ->
                            uniqueLatencies[p.maskedPayload] = perItemLat
                            val text = list.getOrNull(idx)?.trim().orEmpty()
                            val isCorruptedQmark = text.contains("??") && !ARABIC_REGEX.containsMatchIn(text)
                            if (text.isNotBlank() && !isCorruptedQmark) {
                                uniqueOutputs[p.maskedPayload] = text
                            } else {
                                val singleStart = System.currentTimeMillis()
                                val singleRes = runCatchingCancellable {
                                    translateSingleWithProvider(
                                        client = client,
                                        provider = provider,
                                        payload = p.maskedPayload,
                                        timeoutSeconds = timeoutSeconds,
                                        maxRetries = min(1, maxRetries),
                                        engineConfig = engineConfig,
                                        preferFallback = true,
                                        onRetryStatus = onRetryStatus
                                    )
                                }
                                uniqueLatencies[p.maskedPayload] = maxOf(1L, System.currentTimeMillis() - singleStart)
                                val singleText = singleRes.getOrNull()?.trim().orEmpty()
                                if (singleText.isNotBlank()) {
                                    reqSuccess.incrementAndGet()
                                    uniqueOutputs[p.maskedPayload] = singleText
                                } else if (text.isNotBlank()) {
                                    reqFailure.incrementAndGet()
                                    uniqueOutputs[p.maskedPayload] = text
                                } else {
                                    reqFailure.incrementAndGet()
                                    uniqueErrors[p.maskedPayload] = singleRes.exceptionOrNull()?.message
                                        ?: "استجابة فارغة من ${provider.engine.labelAr}"
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                // Single-item endpoints run concurrently (up to 6 parallel keep-alive requests)
                val itemSem = Semaphore(min(6, uniqueItems.size))
                val itemResults = coroutineScope {
                    uniqueItems.map { p ->
                        async {
                            itemSem.withPermit {
                                currentCoroutineContext().ensureActive()
                                val startMs = System.currentTimeMillis()
                                val res = runCatchingCancellable {
                                    translateSingleWithProvider(
                                        client = client,
                                        provider = provider,
                                        payload = p.maskedPayload,
                                        timeoutSeconds = timeoutSeconds,
                                        maxRetries = maxRetries,
                                        engineConfig = engineConfig,
                                        preferFallback = false,
                                        onRetryStatus = onRetryStatus
                                    )
                                }
                                val elapsed = maxOf(1L, System.currentTimeMillis() - startMs)
                                Triple(p.maskedPayload, elapsed, res)
                            }
                        }
                    }.awaitAll()
                }
                for ((maskedKey, elapsed, res) in itemResults) {
                    uniqueLatencies[maskedKey] = elapsed
                    val out = res.getOrNull()?.trim().orEmpty()
                    if (out.isNotBlank()) {
                        reqSuccess.incrementAndGet()
                        performanceTracker.recordSuccess(provider.engine, elapsed)
                        uniqueOutputs[maskedKey] = out
                    } else {
                        reqFailure.incrementAndGet()
                        val err = res.exceptionOrNull()?.message ?: "تعذر الاتصال بمحرك ${provider.engine.labelAr}"
                        performanceTracker.recordFailure(provider.engine, err.contains("429") || err.contains("403"))
                        uniqueErrors[maskedKey] = err
                    }
                }
            }
        }

        // Fan out unique results to all duplicate ProtectedItems in the batch
        for (p in items) {
            val id = p.item.entryId
            uniqueLatencies[p.maskedPayload]?.let { latencies[id] = it }
            val out = uniqueOutputs[p.maskedPayload]
            if (out != null) {
                outputs[id] = out
            } else {
                errors[id] = uniqueErrors[p.maskedPayload] ?: "فشل ${provider.engine.labelAr}"
            }
        }
        return ProviderBatchResult(provider, outputs, errors, latencies, reqSuccess.get(), reqFailure.get())
    }

    private fun chunkForNativeJsonBatch(
        items: List<ProtectedItem>,
        maxItemsPerReq: Int
    ): List<List<ProtectedItem>> {
        val result = mutableListOf<List<ProtectedItem>>()
        var current = mutableListOf<ProtectedItem>()
        var currentChars = 0
        for (p in items) {
            val addition = p.maskedPayload.length + 12
            if (current.isNotEmpty() && (current.size >= maxItemsPerReq || currentChars + addition > MAX_BATCH_CHARS)) {
                result.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(p)
            currentChars += addition
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    private fun chunkByCharacterBudget(items: List<ProtectedItem>): List<List<ProtectedItem>> {
        val result = mutableListOf<List<ProtectedItem>>()
        var current = mutableListOf<ProtectedItem>()
        var currentChars = 0

        for (p in items) {
            val addition = p.maskedPayload.length + BATCH_SEP_TOKEN.length + 2
            if (current.isNotEmpty() && currentChars + addition > MAX_BATCH_CHARS) {
                result.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(p)
            currentChars += addition
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    private suspend fun translateNativeJsonChunkWithProvider(
        client: OkHttpClient,
        provider: MachineTranslationProvider,
        chunk: List<ProtectedItem>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        onRetryStatus: (String) -> Unit
    ): List<String> {
        val src = engineConfig.sourceLang.ifBlank { "en" }
        val dst = engineConfig.targetLang.ifBlank { "ar" }
        val payloads = chunk.map { it.maskedPayload }
        var lastException: Exception? = null

        for (attempt in 0..maxRetries) {
            currentCoroutineContext().ensureActive()
            try {
                return provider.translateBatchPayloads(
                    client = client,
                    payloads = payloads,
                    srcLang = src,
                    dstLang = dst,
                    config = engineConfig,
                    retryAttempt = attempt
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ApiHttpException) {
                lastException = e
                val transient = e.statusCode in setOf(401, 403, 408, 409, 425, 429, 500, 502, 503, 504)
                if (!transient || attempt >= maxRetries) {
                    throw IllegalStateException("خطأ خادم ${provider.engine.labelAr} (HTTP ${e.statusCode}): ${e.message}", e)
                }
                val baseMs = if (e.statusCode == 429) 1400.0 else 500.0
                val backoffMs = if (e.retryAfterSeconds != null && e.retryAfterSeconds > 0) {
                    min(20_000L, e.retryAfterSeconds * 1000L)
                } else {
                    min(20_000L, (baseMs * 2.0.pow(attempt)).toLong())
                }
                onRetryStatus("استجابة مؤقتة من ${provider.engine.shortName} (HTTP ${e.statusCode}) — إعادة المحاولة ${attempt + 1}/$maxRetries…")
                delay(backoffMs)
            } catch (e: IOException) {
                val diagnostic = when (e) {
                    is UnknownHostException -> "تعذر الوصول إلى خادم ${provider.engine.shortName}؛ تحقق من اتصال الإنترنت."
                    is SocketTimeoutException -> "انتهت مهلة الاتصال بمحرك ${provider.engine.shortName} (${timeoutSeconds}ث)."
                    else -> "انقطاع الشبكة مع ${provider.engine.shortName}: ${e.message ?: "خطأ اتصال"}"
                }
                lastException = IllegalStateException(diagnostic, e)
                if (attempt >= maxRetries) throw lastException
                delay(min(10_000L, (450.0 * 2.0.pow(attempt)).toLong()))
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException(e.message ?: "إعداد غير صالح لمحرك ${provider.engine.labelAr}", e)
            }
        }
        throw lastException ?: IllegalStateException("فشل الاتصال بمحرك ${provider.engine.labelAr}.")
    }

    private suspend fun translateChunkWithProvider(
        client: OkHttpClient,
        provider: MachineTranslationProvider,
        chunk: List<ProtectedItem>,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        onRetryStatus: (String) -> Unit
    ): List<String> {
        if (chunk.size == 1) {
            return listOf(
                translateSingleWithProvider(
                    client = client,
                    provider = provider,
                    payload = chunk[0].maskedPayload,
                    timeoutSeconds = timeoutSeconds,
                    maxRetries = maxRetries,
                    engineConfig = engineConfig,
                    preferFallback = false,
                    onRetryStatus = onRetryStatus
                )
            )
        }

        val joinedPayload = chunk.joinToString("\n$BATCH_SEP_TOKEN\n") { it.maskedPayload }
        val rawCombined = translateSingleWithProvider(
            client = client,
            provider = provider,
            payload = joinedPayload,
            timeoutSeconds = timeoutSeconds,
            maxRetries = maxRetries,
            engineConfig = engineConfig,
            preferFallback = false,
            onRetryStatus = onRetryStatus
        )

        val parts = rawCombined.split(BATCH_SPLIT_REGEX)
        if (parts.size == chunk.size) {
            return parts
        }

        if (chunk.size > 2) {
            val mid = chunk.size / 2
            return coroutineScope {
                val left = async {
                    translateChunkWithProvider(client, provider, chunk.subList(0, mid), timeoutSeconds, maxRetries, engineConfig, onRetryStatus)
                }
                val right = async {
                    translateChunkWithProvider(client, provider, chunk.subList(mid, chunk.size), timeoutSeconds, maxRetries, engineConfig, onRetryStatus)
                }
                left.await() + right.await()
            }
        }

        return coroutineScope {
            chunk.map { item ->
                async {
                    translateSingleWithProvider(
                        client = client,
                        provider = provider,
                        payload = item.maskedPayload,
                        timeoutSeconds = timeoutSeconds,
                        maxRetries = maxRetries,
                        engineConfig = engineConfig,
                        preferFallback = false,
                        onRetryStatus = onRetryStatus
                    )
                }
            }.awaitAll()
        }
    }

    private suspend fun translateSingleWithProvider(
        client: OkHttpClient,
        provider: MachineTranslationProvider,
        payload: String,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        preferFallback: Boolean,
        onRetryStatus: (String) -> Unit
    ): String {
        if (!payload.contains(BATCH_SEP_TOKEN) && !BATCH_SPLIT_REGEX.containsMatchIn(payload)) {
            val segLimit = provider.maxCharsPerSegment
            if (payload.length > segLimit) {
                val segments = splitLongTextSafely(payload, segLimit)
                if (segments.size > 1) {
                    val segSem = Semaphore(4)
                    val translatedSegments = coroutineScope {
                        segments.map { (seg, sep) ->
                            async {
                                if (seg.isBlank()) {
                                    seg to sep
                                } else {
                                    segSem.withPermit {
                                        currentCoroutineContext().ensureActive()
                                        val tr = translateSingleSegmentCore(
                                            client = client,
                                            provider = provider,
                                            payload = seg,
                                            timeoutSeconds = timeoutSeconds,
                                            maxRetries = maxRetries,
                                            engineConfig = engineConfig,
                                            preferFallback = preferFallback,
                                            onRetryStatus = onRetryStatus
                                        )
                                        tr to sep
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    val assembled = StringBuilder(payload.length + 16)
                    for ((tr, sep) in translatedSegments) {
                        assembled.append(tr).append(sep)
                    }
                    return assembled.toString()
                }
            }
        }

        return translateSingleSegmentCore(
            client = client,
            provider = provider,
            payload = payload,
            timeoutSeconds = timeoutSeconds,
            maxRetries = maxRetries,
            engineConfig = engineConfig,
            preferFallback = preferFallback,
            onRetryStatus = onRetryStatus
        )
    }

    private suspend fun translateSingleSegmentCore(
        client: OkHttpClient,
        provider: MachineTranslationProvider,
        payload: String,
        timeoutSeconds: Int,
        maxRetries: Int,
        engineConfig: EngineConfig,
        preferFallback: Boolean,
        onRetryStatus: (String) -> Unit
    ): String {
        val src = engineConfig.sourceLang.ifBlank { "en" }
        val dst = engineConfig.targetLang.ifBlank { "ar" }
        var lastException: Exception? = null

        for (attempt in 0..maxRetries) {
            currentCoroutineContext().ensureActive()
            try {
                return provider.translatePayload(
                    client = client,
                    payload = payload,
                    srcLang = src,
                    dstLang = dst,
                    config = engineConfig,
                    preferFallback = preferFallback,
                    retryAttempt = attempt
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ApiHttpException) {
                lastException = e
                val transient = e.statusCode in setOf(401, 403, 408, 409, 425, 429, 500, 502, 503, 504)
                if (!transient || attempt >= maxRetries) {
                    throw IllegalStateException("خطأ خادم ${provider.engine.labelAr} (HTTP ${e.statusCode}): ${e.message}", e)
                }
                val baseMs = if (e.statusCode == 429) 1400.0 else 500.0
                val backoffMs = if (e.retryAfterSeconds != null && e.retryAfterSeconds > 0) {
                    min(20_000L, e.retryAfterSeconds * 1000L)
                } else {
                    min(20_000L, (baseMs * 2.0.pow(attempt)).toLong())
                }
                onRetryStatus(
                    "استجابة مؤقتة من ${provider.engine.shortName} (HTTP ${e.statusCode}) — إعادة المحاولة ${attempt + 1}/$maxRetries…"
                )
                delay(backoffMs)
            } catch (e: IOException) {
                val diagnostic = when (e) {
                    is UnknownHostException -> "تعذر الوصول إلى خادم ${provider.engine.shortName}؛ تحقق من اتصال الإنترنت."
                    is SocketTimeoutException -> "انتهت مهلة الاتصال بمحرك ${provider.engine.shortName} (${timeoutSeconds}ث)."
                    else -> "انقطاع الشبكة مع ${provider.engine.shortName}: ${e.message ?: "خطأ اتصال"}"
                }
                lastException = IllegalStateException(diagnostic, e)
                if (attempt >= maxRetries) throw lastException
                val backoffMs = min(10_000L, (450.0 * 2.0.pow(attempt)).toLong())
                onRetryStatus("$diagnostic — إعادة المحاولة ${attempt + 1}/$maxRetries…")
                delay(backoffMs)
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException(e.message ?: "إعداد غير صالح لمحرك ${provider.engine.labelAr}", e)
            }
        }

        throw lastException ?: IllegalStateException("فشل الاتصال بمحرك ${provider.engine.labelAr}.")
    }

    internal fun splitLongTextSafely(text: String, maxLen: Int): List<Pair<String, String>> {
        if (text.length <= maxLen) return listOf(text to "")

        val parts = mutableListOf<Pair<String, String>>()
        val protectedSpans = Regex("""\[PH_\d+\]""").findAll(text).map { it.range }.toList()
        var start = 0
        val n = text.length

        while (start < n) {
            if (n - start <= maxLen) {
                parts.add(text.substring(start) to "")
                break
            }

            val hardLimit = min(n, start + maxLen)
            var splitIdx = -1

            val minPref = start + (maxLen / 3)
            for (i in hardLimit downTo minPref) {
                if (i < n && text[i - 1] == '\n' && protectedSpans.none { i in it }) {
                    splitIdx = i
                    break
                }
            }

            if (splitIdx < 0) {
                for (i in hardLimit downTo minPref) {
                    if (i > start + 1 && i < n && text[i].isWhitespace() &&
                        text[i - 1] in charArrayOf('.', '!', '?', '؟', ';') &&
                        protectedSpans.none { i in it }
                    ) {
                        splitIdx = i
                        break
                    }
                }
            }

            if (splitIdx < 0) {
                for (i in hardLimit downTo start + 1) {
                    if (i < n && text[i].isWhitespace() && protectedSpans.none { i in it }) {
                        splitIdx = i
                        break
                    }
                }
            }

            if (splitIdx <= start) {
                var cut = hardLimit
                val insideSpan = protectedSpans.firstOrNull { cut in it }
                if (insideSpan != null) {
                    cut = if (insideSpan.first > start) insideSpan.first else insideSpan.last + 1
                }
                splitIdx = cut.coerceAtLeast(start + 1).coerceAtMost(n)
                parts.add(text.substring(start, splitIdx) to "")
                start = splitIdx
                continue
            }

            val segment = text.substring(start, splitIdx)
            var wsEnd = splitIdx
            while (wsEnd < n && text[wsEnd].isWhitespace()) wsEnd++
            val sep = text.substring(splitIdx, wsEnd)
            parts.add(segment to sep)
            start = wsEnd
        }

        return parts
    }

    internal fun parseGoogleTranslateJson(rawJson: String): String =
        GoogleTranslateProvider.parseGoogleTranslateJson(rawJson)
}
