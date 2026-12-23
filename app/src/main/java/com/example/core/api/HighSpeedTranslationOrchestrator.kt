package com.example.core.api

import android.app.ActivityManager
import android.content.Context
import com.example.core.advanced.ContextAndConstraintEngine
import com.example.core.ai.FirebaseAiService
import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.data.local.TranslationEntryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

data class PreloadedTranslationCache(
    val memoryByHash: Map<String, String>,
    val feedbackByNormalizedSource: Map<String, String>
) {
    fun findCachedTranslation(sourceText: String, hashFn: (String) -> String): Pair<String, String>? {
        val norm = sourceText.trim().lowercase()
        val fb = feedbackByNormalizedSource[norm]
        if (!fb.isNullOrBlank() && !PlaceholderProtector.hasMismatch(sourceText, fb)) {
            return fb to "FEEDBACK_MEMORY"
        }
        val mem = memoryByHash[hashFn(sourceText)]
        if (!mem.isNullOrBlank() && !PlaceholderProtector.hasMismatch(sourceText, mem)) {
            return mem to "MEMORY"
        }
        return null
    }
}

data class BatchEntryPersistUpdate(
    val entry: TranslationEntryEntity,
    val newTranslation: String,
    val newStatus: TranslationStatus,
    val lastError: String?,
    val engineName: String
)

data class HighSpeedProgressSnapshot(
    val totalQueued: Int,
    val processedCount: Int,
    val fetchedCount: Int,
    val succeededCount: Int,
    val needsReviewCount: Int,
    val failedCount: Int,
    val memoryHitsCount: Int,
    val activeWorkersCount: Int,
    val batchIndex: Int,
    val totalBatches: Int,
    val stringsPerMinute: Double,
    val stringsPerSecond: Double,
    val estimatedRemainingSeconds: Long,
    val rateLimited: Boolean,
    val fastestEngine: TranslationEngine?,
    val statusMessage: String,
    val lastError: String? = null,
    val elapsedMs: Long = 0L,
    val avgMsPerString: Double = 0.0,
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val activeEngineName: String = "",
    val activeModelName: String = "",
    val ewmaLatencyMs: Double = 0.0,
    val slowServerDetected: Boolean = false,
    val currentDynamicBatchSize: Int = 16,
    val networkStatusLabelAr: String = ""
)

data class HighSpeedRunSummary(
    val totalQueued: Int,
    val processedCount: Int,
    val fetchedCount: Int,
    val succeededCount: Int,
    val needsReviewCount: Int,
    val failedCount: Int,
    val memoryHitsCount: Int,
    val retriedFailedCount: Int,
    val recoveredOnRetryCount: Int,
    val stringsPerMinute: Double,
    val stringsPerSecond: Double,
    val workerCountUsed: Int,
    val elapsedMs: Long,
    val statusMessage: String,
    val lastError: String? = null,
    val avgMsPerString: Double = 0.0,
    val successfulRequests: Int = 0,
    val failedRequests: Int = 0,
    val activeEngineName: String = "",
    val activeModelName: String = "",
    val ewmaLatencyMs: Double = 0.0,
    val slowServerDetected: Boolean = false,
    val finalDynamicBatchSize: Int = 16,
    val suppressedDuplicatesCount: Int = 0
)

/**
 * High-Speed Adaptive Parallel Translation Orchestrator:
 * 1. Resolves cache/feedback hits in O(1) via preloaded in-memory map + single batch DB write.
 * 2. Deduplicates identical source strings across the mod so each unique phrase is translated once.
 * 3. Prioritizes critical UI/tooltip/JSON/XML files ahead of secondary lore files.
 * 4. Adapts concurrency dynamically at runtime (scaling up on fast healthy responses, scaling down on 429/errors).
 * 5. Runs a post-batch Quality + Terminology Consistency Gate (and Gemini AI repair pass when active)
 *    before persisting via batched Room transactions and retrying failed entries across alternate engines.
 */
object HighSpeedTranslationOrchestrator {

    private const val OPTIMAL_BATCH_CHAR_BUDGET = 4200

    fun computeOptimalConcurrency(
        context: Context?,
        totalBatches: Int,
        requestedMode: MultiEngineMode
    ): Int {
        if (totalBatches <= 1) return 1
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val isLowRam = if (context != null) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(mi)
                val availMb = mi.availMem / (1024L * 1024L)
                mi.lowMemory || availMb < 320L
            }.getOrDefault(false)
        } else {
            false
        }

        val hardwareCap = when {
            isLowRam -> 2
            cores >= 8 -> 6
            cores >= 4 -> 5
            else -> 3
        }
        val modeCap = when (requestedMode) {
            MultiEngineMode.FAST_PARALLEL -> hardwareCap
            MultiEngineMode.FALLBACK_PRIORITY -> min(4, hardwareCap)
            MultiEngineMode.SMART_COMPARE -> min(3, hardwareCap)
        }
        return min(totalBatches, modeCap).coerceAtLeast(1)
    }

    internal fun filePriorityScore(entry: TranslationEntryEntity): Int {
        val p = entry.filePath.lowercase()
        val k = entry.keyName.orEmpty().lowercase()
        return when {
            p.endsWith("mod.info") || p.contains("/ui_") || p.startsWith("ui_") || k.startsWith("ui_") -> 100
            p.contains("ig_ui") || p.contains("tooltip") || p.contains("hud") -> 90
            p.contains("itemname") || p.contains("sandbox") || p.contains("contextmenu") -> 80
            p.endsWith(".json") || p.endsWith(".xml") || p.endsWith(".ini") || p.endsWith(".properties") -> 70
            p.contains("recipes") || p.contains("evolvedrecipe") || p.contains("moodles") -> 60
            entry.sourceText.length <= 45 -> 50
            p.contains("radio") || p.contains("recorded_media") || p.contains("lore") -> 20
            else -> 35
        }
    }

    internal fun buildPriorityBatches(
        representatives: List<TranslationEntryEntity>,
        maxItemsPerBatch: Int,
        maxCharsPerBatch: Int = OPTIMAL_BATCH_CHAR_BUDGET
    ): List<List<TranslationEntryEntity>> {
        if (representatives.isEmpty()) return emptyList()
        val sorted = representatives.sortedWith(
            compareByDescending<TranslationEntryEntity> { filePriorityScore(it) }
                .thenBy { it.filePath }
                .thenBy { it.id }
        )
        val batches = mutableListOf<List<TranslationEntryEntity>>()
        var current = mutableListOf<TranslationEntryEntity>()
        var chars = 0
        val cap = maxItemsPerBatch.coerceIn(1, 60)

        for (entry in sorted) {
            val estChars = entry.sourceText.length + 14
            if (current.isNotEmpty() && (current.size >= cap || chars + estChars > maxCharsPerBatch)) {
                batches.add(current)
                current = mutableListOf()
                chars = 0
            }
            current.add(entry)
            chars += estChars
        }
        if (current.isNotEmpty()) batches.add(current)
        return batches
    }

    suspend fun runParallelTranslation(
        context: Context?,
        projectId: String,
        workspaceDirPath: String,
        candidates: List<TranslationEntryEntity>,
        cache: PreloadedTranslationCache,
        hashFn: (String) -> String,
        apiClient: TranslationApiClient,
        engineConfig: EngineConfig,
        batchSizeSetting: Int,
        delayBetweenBatchesMs: Int,
        timeoutSeconds: Int,
        maxRetries: Int,
        protectedProperNouns: List<String> = TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS,
        isStopRequested: suspend () -> Boolean = { false },
        persistBatch: suspend (List<BatchEntryPersistUpdate>, List<EngineAttemptRecord>, Collection<TranslationEngine>) -> Unit,
        onProgress: suspend (HighSpeedProgressSnapshot) -> Unit = {},
        allProjectEntries: List<TranslationEntryEntity> = emptyList()
    ): HighSpeedRunSummary = withContext(Dispatchers.IO) {
        val runStartMs = System.currentTimeMillis()
        val defaultEngineName = engineConfig.engine.shortName
        val defaultModelName = engineConfig.activeModelDisplayFor(engineConfig.engine, false)

        if (candidates.isEmpty()) {
            return@withContext HighSpeedRunSummary(
                totalQueued = 0,
                processedCount = 0,
                fetchedCount = 0,
                succeededCount = 0,
                needsReviewCount = 0,
                failedCount = 0,
                memoryHitsCount = 0,
                retriedFailedCount = 0,
                recoveredOnRetryCount = 0,
                stringsPerMinute = 0.0,
                stringsPerSecond = 0.0,
                workerCountUsed = 1,
                elapsedMs = 0L,
                statusMessage = "جميع النصوص المستهدفة مترجمة بالفعل.",
                avgMsPerString = 0.0,
                successfulRequests = 0,
                failedRequests = 0,
                activeEngineName = defaultEngineName,
                activeModelName = defaultModelName
            )
        }

        val total = candidates.size
        val memoryUpdates = mutableListOf<BatchEntryPersistUpdate>()
        val remainingForEngine = mutableListOf<TranslationEntryEntity>()

        for (item in candidates) {
            currentCoroutineContext().ensureActive()
            val cached = cache.findCachedTranslation(item.sourceText, hashFn)
            if (cached != null) {
                val (cachedText, originTag) = cached
                val qa = evaluateTranslationWithQa(item, cachedText, TranslationStatus.AUTO_TRANSLATED, protectedProperNouns)
                memoryUpdates.add(
                    BatchEntryPersistUpdate(
                        entry = item,
                        newTranslation = cachedText,
                        newStatus = qa.first,
                        lastError = qa.second,
                        engineName = originTag
                    )
                )
            } else {
                remainingForEngine.add(item)
            }
        }

        if (memoryUpdates.isNotEmpty()) {
            persistBatch(memoryUpdates, emptyList(), emptyList())
        }

        val memHits = memoryUpdates.size
        val memSucceeded = memoryUpdates.count { it.newStatus == TranslationStatus.AUTO_TRANSLATED }
        val memReview = memoryUpdates.count { it.newStatus == TranslationStatus.NEEDS_REVIEW }

        val processedCounter = AtomicInteger(memHits)
        val fetchedCounter = AtomicInteger(0)
        val succeededCounter = AtomicInteger(memSucceeded)
        val reviewCounter = AtomicInteger(memReview)
        val failedCounter = AtomicInteger(0)
        val reqSuccessTotal = AtomicInteger(0)
        val reqFailureTotal = AtomicInteger(0)
        val currentActiveEngine = AtomicReference(defaultEngineName)
        val currentActiveModel = AtomicReference(defaultModelName)

        if (remainingForEngine.isEmpty()) {
            val elapsed = maxOf(1L, System.currentTimeMillis() - runStartMs)
            val sps = memHits / (elapsed / 1000.0)
            val spm = sps * 60.0
            val avgMs = elapsed.toDouble() / maxOf(1, memHits)
            val msg = "اكتملت الترجمة فوراً من الذاكرة المؤقتة ($memHits نصاً)."
            onProgress(
                HighSpeedProgressSnapshot(
                    totalQueued = total,
                    processedCount = total,
                    fetchedCount = 0,
                    succeededCount = memSucceeded,
                    needsReviewCount = memReview,
                    failedCount = 0,
                    memoryHitsCount = memHits,
                    activeWorkersCount = 0,
                    batchIndex = 0,
                    totalBatches = 0,
                    stringsPerMinute = spm,
                    stringsPerSecond = sps,
                    estimatedRemainingSeconds = 0L,
                    rateLimited = false,
                    fastestEngine = null,
                    statusMessage = msg,
                    elapsedMs = elapsed,
                    avgMsPerString = avgMs,
                    successfulRequests = 0,
                    failedRequests = 0,
                    activeEngineName = "ذاكرة الترجمة",
                    activeModelName = "O(1) Cache"
                )
            )
            return@withContext HighSpeedRunSummary(
                totalQueued = total,
                processedCount = total,
                fetchedCount = 0,
                succeededCount = memSucceeded,
                needsReviewCount = memReview,
                failedCount = 0,
                memoryHitsCount = memHits,
                retriedFailedCount = 0,
                recoveredOnRetryCount = 0,
                stringsPerMinute = spm,
                stringsPerSecond = sps,
                workerCountUsed = 1,
                elapsedMs = elapsed,
                statusMessage = msg,
                avgMsPerString = avgMs,
                successfulRequests = 0,
                failedRequests = 0,
                activeEngineName = "ذاكرة الترجمة",
                activeModelName = "O(1) Cache"
            )
        }

        val glossarySeed = if (allProjectEntries.isNotEmpty()) allProjectEntries else candidates
        val canonicalGlossary = ConcurrentHashMap(SmartAiTranslationEngine.buildCanonicalGlossary(glossarySeed))
        val glossaryHints = canonicalGlossary.entries.take(12).map { it.key to it.value }

        val groupedBySource = remainingForEngine.groupBy { it.sourceText }
        val representativeEntries = groupedBySource.values.map { it.first() }
        val contextByEntryId = runCatching {
            ContextAndConstraintEngine.reconstructContextForProject(
                workspaceDir = File(workspaceDirPath),
                entries = representativeEntries
            )
        }.getOrDefault(emptyMap())

        val sortedRepresentatives = representativeEntries.sortedWith(
            compareByDescending<TranslationEntryEntity> { filePriorityScore(it) }
                .thenBy { it.filePath }
                .thenBy { it.id }
        )
        val effectiveBatchSize = batchSizeSetting.coerceIn(1, 60)
        val estimatedTotalBatches = maxOf(1, (sortedRepresentatives.size + effectiveBatchSize - 1) / effectiveBatchSize)
        val maxWorkers = computeOptimalConcurrency(context, estimatedTotalBatches, engineConfig.multiEngineMode)
        val adaptiveCtrl = AdaptiveTranslationController(effectiveBatchSize, maxWorkers)
        val initialAdaptiveCap = when {
            maxWorkers <= 1 -> 1
            engineConfig.multiEngineMode == MultiEngineMode.FAST_PARALLEL -> maxOf(2, maxWorkers - 1)
            else -> min(maxWorkers, 3)
        }

        onProgress(
            HighSpeedProgressSnapshot(
                totalQueued = total,
                processedCount = memHits,
                fetchedCount = 0,
                succeededCount = memSucceeded,
                needsReviewCount = memReview,
                failedCount = 0,
                memoryHitsCount = memHits,
                activeWorkersCount = initialAdaptiveCap,
                batchIndex = 0,
                totalBatches = estimatedTotalBatches,
                stringsPerMinute = 0.0,
                stringsPerSecond = 0.0,
                estimatedRemainingSeconds = 0L,
                rateLimited = false,
                fastestEngine = null,
                statusMessage = "بدء الترجمة المتوازية التكيفية ($initialAdaptiveCap..$maxWorkers مسارات · دفعة تفاعلية ${adaptiveCtrl.currentBatchSize()})…",
                avgMsPerString = 0.0,
                successfulRequests = 0,
                failedRequests = 0,
                activeEngineName = defaultEngineName,
                activeModelName = defaultModelName,
                ewmaLatencyMs = adaptiveCtrl.currentEwmaLatencyMs(),
                slowServerDetected = false,
                currentDynamicBatchSize = adaptiveCtrl.currentBatchSize(),
                networkStatusLabelAr = "تهيئة الاتصال..."
            )
        )

        val pendingQueue = ConcurrentLinkedQueue<TranslationEntryEntity>(sortedRepresentatives)
        val pollMutex = Mutex()
        val failedReps = ConcurrentLinkedQueue<TranslationEntryEntity>()
        val persistMutex = Mutex()
        val batchDoneCounter = AtomicInteger(0)
        val adaptiveConcurrencyCap = AtomicInteger(initialAdaptiveCap)
        val inFlightWorkers = AtomicInteger(0)
        val peakConcurrencyUsed = AtomicInteger(initialAdaptiveCap)
        val fastHealthyStreak = AtomicInteger(0)
        val consecutiveRateLimits = AtomicInteger(0)
        val cooldownUntilMs = AtomicLong(0L)
        val stopFlag = AtomicBoolean(false)
        val lastErrorMsg = AtomicReference<String?>(null)
        val sawRateLimitAny = AtomicBoolean(false)

        coroutineScope {
            val workers = (0 until maxWorkers).map {
                async(Dispatchers.IO) {
                    while (!stopFlag.get()) {
                        currentCoroutineContext().ensureActive()
                        if (isStopRequested()) {
                            stopFlag.set(true)
                            break
                        }

                        // Adaptive runtime concurrency admission gate
                        var acquired = false
                        while (!stopFlag.get()) {
                            if (pendingQueue.isEmpty()) break
                            val capNow = min(adaptiveConcurrencyCap.get(), adaptiveCtrl.currentConcurrencyCap())
                            val curInFlight = inFlightWorkers.get()
                            if (curInFlight < capNow) {
                                if (inFlightWorkers.compareAndSet(curInFlight, curInFlight + 1)) {
                                    acquired = true
                                    break
                                }
                            } else {
                                delay(25L)
                            }
                        }
                        if (!acquired) break

                        val repBatch = mutableListOf<TranslationEntryEntity>()
                        try {
                            // Dynamic batch pull according to live AdaptiveTranslationController size & char budget
                            pollMutex.withLock {
                                val targetBatchCap = adaptiveCtrl.currentBatchSize().coerceIn(1, 60)
                                var charsBudget = 0
                                val deferredVariants = mutableListOf<TranslationEntryEntity>()
                                val maxScan = maxOf(targetBatchCap * 3, pendingQueue.size)
                                var scanned = 0
                                while (repBatch.size < targetBatchCap && scanned < maxScan) {
                                    val peeked = pendingQueue.peek() ?: break
                                    val estChars = peeked.sourceText.length + 14
                                    if (repBatch.isNotEmpty() && charsBudget + estChars > OPTIMAL_BATCH_CHAR_BUDGET) {
                                        break
                                    }
                                    val polled = pendingQueue.poll() ?: break
                                    scanned++
                                    val normKey = polled.sourceText.trim().lowercase()
                                    if (adaptiveCtrl.tryClaimInFlight(normKey)) {
                                        repBatch.add(polled)
                                        charsBudget += estChars
                                    } else {
                                        // Never discard case/whitespace variants: defer until the in-flight key finishes
                                        deferredVariants.add(polled)
                                    }
                                }
                                if (deferredVariants.isNotEmpty()) {
                                    deferredVariants.forEach { pendingQueue.offer(it) }
                                }
                            }
                            if (repBatch.isEmpty()) {
                                delay(35L)
                                continue
                            }

                            val waitUntil = cooldownUntilMs.get()
                            val now = System.currentTimeMillis()
                            if (waitUntil > now) {
                                delay(min(waitUntil - now, 12_000L))
                            }

                            if (isStopRequested()) {
                                stopFlag.set(true)
                                break
                            }

                            val batchItems = repBatch.map { rep ->
                                val ctx = contextByEntryId[rep.id]
                                TranslationBatchItem(
                                    entryId = rep.id,
                                    entryUid = rep.entryUid,
                                    filePath = rep.filePath,
                                    sourceText = rep.sourceText,
                                    contextHint = ctx?.semanticHintForEngine.orEmpty(),
                                    uiRoleHint = ctx?.uiRole?.name.orEmpty()
                                )
                            }

                            val smartBatchConfig = adaptiveCtrl.selectEngineConfigForBatch(
                                baseConfig = engineConfig,
                                sourcesInBatch = repBatch.map { it.sourceText },
                                filePaths = repBatch.map { it.filePath }
                            )
                            val slotEng = smartBatchConfig.engine
                            adaptiveCtrl.tryAcquireEngineSlot(slotEng)
                            val outcome = try {
                                apiClient.translateBatchWithRetry(
                                    batch = batchItems,
                                    timeoutSeconds = timeoutSeconds,
                                    maxRetries = maxRetries,
                                    engineConfig = smartBatchConfig,
                                    protectedProperNouns = protectedProperNouns
                                )
                            } finally {
                                adaptiveCtrl.releaseEngineSlot(slotEng)
                                repBatch.forEach { adaptiveCtrl.releaseInFlight(it.sourceText.trim().lowercase()) }
                            }

                            reqSuccessTotal.addAndGet(outcome.successfulRequests)
                            reqFailureTotal.addAndGet(outcome.failedRequests)

                            val winEng = outcome.fastestEngineUsed ?: smartBatchConfig.engine
                            currentActiveEngine.set(winEng.shortName)
                            if (outcome.activeModelName.isNotBlank()) {
                                currentActiveModel.set(outcome.activeModelName)
                            } else {
                                currentActiveModel.set(smartBatchConfig.activeModelDisplayFor(winEng, false))
                            }

                            val transportSucceeded = outcome.accepted.isNotEmpty() || outcome.needsReview.isNotEmpty()
                            adaptiveCtrl.recordOutcome(
                                engine = winEng,
                                latencyMs = outcome.durationMs,
                                itemsCount = repBatch.size,
                                rateLimited = outcome.rateLimited,
                                succeeded = transportSucceeded
                            )

                            // Adaptive concurrency tuning from real batch outcome & latency
                            if (outcome.rateLimited || (!transportSucceeded && outcome.failedIds.isNotEmpty())) {
                                if (outcome.rateLimited) sawRateLimitAny.set(true)
                                fastHealthyStreak.set(0)
                                val streak = consecutiveRateLimits.incrementAndGet()
                                val pauseMs = if (outcome.rateLimited) (1800L * streak).coerceAtMost(10_000L) else 450L
                                cooldownUntilMs.set(System.currentTimeMillis() + pauseMs)
                                adaptiveConcurrencyCap.updateAndGet { cur -> (cur - 1).coerceAtLeast(1) }
                            } else if (transportSucceeded) {
                                consecutiveRateLimits.set(0)
                                val streak = fastHealthyStreak.incrementAndGet()
                                if (outcome.durationMs < 900L || streak >= 2) {
                                    val newCap = adaptiveConcurrencyCap.updateAndGet { cur -> (cur + 1).coerceAtMost(maxWorkers) }
                                    peakConcurrencyUsed.updateAndGet { maxOf(it, newCap) }
                                }
                            }
                            if (!outcome.errorMessage.isNullOrBlank()) {
                                lastErrorMsg.set(outcome.errorMessage)
                            }

                            // Pre-check Arabic quality, literal calques, and terminology consistency
                            val repairedTexts = HashMap<Long, String>(repBatch.size)
                            val preCheckFlags = HashMap<Long, MutableList<String>>(repBatch.size)
                            val flaggedForAi = mutableListOf<TranslationEntryEntity>()

                            for (rep in repBatch) {
                                val rawCandidate = outcome.accepted[rep.id] ?: outcome.needsReview[rep.id]?.first ?: continue
                                val (defectNotes, repairedAr, hasBlockingDefect) =
                                    SmartAiTranslationEngine.detectAndRepairArabicDefects(rep.sourceText, rawCandidate)
                                val literalReport = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(rep.sourceText, repairedAr)
                                val afterLit = if (literalReport.refinedSuggestionAr != null &&
                                    PlaceholderProtector.verify(rep.sourceText, literalReport.refinedSuggestionAr).isValid
                                ) {
                                    literalReport.refinedSuggestionAr
                                } else {
                                    repairedAr
                                }
                                val termConflict = SmartAiTranslationEngine.detectTermInconsistency(rep.sourceText, afterLit, canonicalGlossary)

                                repairedTexts[rep.id] = afterLit
                                val notes = mutableListOf<String>()
                                if (hasBlockingDefect) notes.addAll(defectNotes)
                                if (literalReport.detectedLiteralRisk && afterLit == repairedAr) notes.addAll(literalReport.reasonsAr)
                                if (termConflict != null) {
                                    notes.add("تفاوت مصطلح '${termConflict.englishTerm}': المتفق '${termConflict.canonicalArabic}'")
                                }
                                outcome.needsReview[rep.id]?.second?.let { notes.add(it) }

                                if (notes.isNotEmpty()) {
                                    preCheckFlags[rep.id] = notes.distinct().toMutableList()
                                    flaggedForAi.add(rep)
                                }
                            }

                            // Optional Gemini AI post-translation quality review & repair on flagged items ONLY
                            if (flaggedForAi.isNotEmpty() &&
                                engineConfig.aiQualityReviewEnabled &&
                                TranslationEngine.GEMINI_AI in engineConfig.enabledEngines
                            ) {
                                val reviewInputs = flaggedForAi.map { it.sourceText to (repairedTexts[it.id] ?: "") }
                                val aiReviewRes = FirebaseAiService.reviewAndRepairBatch(
                                    items = reviewInputs,
                                    modelOption = engineConfig.geminiModelMode,
                                    glossaryHints = glossaryHints
                                )
                                val aiReviews = aiReviewRes.getOrNull()
                                if (aiReviews != null) {
                                    reqSuccessTotal.incrementAndGet()
                                    aiReviews.firstOrNull()?.modelUsed?.takeIf { it.isNotBlank() }?.let {
                                        currentActiveModel.set(it)
                                    }
                                    aiReviews.forEachIndexed { idx, rv ->
                                        val rep = flaggedForAi.getOrNull(idx) ?: return@forEachIndexed
                                        val fixed = rv.correctedArabic.trim()
                                        if (fixed.isNotBlank() &&
                                            PlaceholderProtector.verify(rep.sourceText, fixed).isValid &&
                                            !PlaceholderProtector.hasMismatch(rep.sourceText, fixed)
                                        ) {
                                            repairedTexts[rep.id] = fixed
                                            val (_, rechecked, stillBroken) =
                                                SmartAiTranslationEngine.detectAndRepairArabicDefects(rep.sourceText, fixed)
                                            repairedTexts[rep.id] = rechecked
                                            val newLit = SmartAiTranslationEngine.detectLiteralAndMeaningRisks(rep.sourceText, rechecked)
                                            if (!stillBroken && !newLit.detectedLiteralRisk) {
                                                preCheckFlags.remove(rep.id)
                                            }
                                        }
                                    }
                                } else if (aiReviewRes.isFailure) {
                                    reqFailureTotal.incrementAndGet()
                                }
                            }

                            val batchUpdates = ArrayList<BatchEntryPersistUpdate>(repBatch.size * 2)
                            var localFetched = 0
                            var localSucc = 0
                            var localRev = 0
                            var localFail = 0
                            var localDone = 0

                            for (rep in repBatch) {
                                val duplicates = groupedBySource[rep.sourceText].orEmpty()
                                val finalCandidate = repairedTexts[rep.id]
                                val rawAccepted = outcome.accepted[rep.id]
                                val reviewPair = outcome.needsReview[rep.id]
                                val flags = preCheckFlags[rep.id].orEmpty()
                                val usedEngine = (outcome.winningEngines[rep.id]
                                    ?: outcome.reviewEngines[rep.id]
                                    ?: engineConfig.engine).name

                                when {
                                    finalCandidate != null && (rawAccepted != null || flags.isEmpty()) && flags.isEmpty() -> {
                                        localFetched += duplicates.size
                                        // Seed canonical glossary dynamically so later batches stay consistent
                                        if (rep.sourceText.trim().length in 3..28) {
                                            canonicalGlossary.putIfAbsent(rep.sourceText.trim().lowercase(), finalCandidate.trim())
                                        }
                                        for (dup in duplicates) {
                                            val qa = evaluateTranslationWithQa(dup, finalCandidate, TranslationStatus.AUTO_TRANSLATED, protectedProperNouns)
                                            batchUpdates.add(
                                                BatchEntryPersistUpdate(
                                                    entry = dup,
                                                    newTranslation = finalCandidate,
                                                    newStatus = qa.first,
                                                    lastError = qa.second,
                                                    engineName = usedEngine
                                                )
                                            )
                                            if (qa.first == TranslationStatus.AUTO_TRANSLATED) localSucc++ else localRev++
                                        }
                                    }
                                    finalCandidate != null || reviewPair != null -> {
                                        val txt = finalCandidate ?: reviewPair?.first.orEmpty()
                                        val reason = flags.joinToString(" · ").ifBlank {
                                            reviewPair?.second ?: "تحتاج مراجعة جودة لغوية"
                                        }
                                        localFetched += duplicates.size
                                        for (dup in duplicates) {
                                            batchUpdates.add(
                                                BatchEntryPersistUpdate(
                                                    entry = dup,
                                                    newTranslation = txt,
                                                    newStatus = TranslationStatus.NEEDS_REVIEW,
                                                    lastError = reason,
                                                    engineName = usedEngine
                                                )
                                            )
                                            localRev++
                                        }
                                    }
                                    else -> {
                                        val errText = outcome.errorMessage ?: "فشلت ترجمة النص عبر ${engineConfig.engine.labelAr}."
                                        failedReps.add(rep)
                                        for (dup in duplicates) {
                                            batchUpdates.add(
                                                BatchEntryPersistUpdate(
                                                    entry = dup,
                                                    newTranslation = dup.translatedText,
                                                    newStatus = TranslationStatus.FAILED,
                                                    lastError = errText,
                                                    engineName = usedEngine
                                                )
                                            )
                                            localFail++
                                        }
                                    }
                                }
                                localDone += duplicates.size
                            }

                            persistMutex.withLock {
                                persistBatch(batchUpdates, outcome.engineAttemptStats, outcome.winningEngines.values)
                                val procNow = processedCounter.addAndGet(localDone)
                                val fetchedNow = fetchedCounter.addAndGet(localFetched)
                                val succNow = succeededCounter.addAndGet(localSucc)
                                val revNow = reviewCounter.addAndGet(localRev)
                                val failNow = failedCounter.addAndGet(localFail)
                                val doneBatches = batchDoneCounter.incrementAndGet()

                                val elapsedMs = maxOf(1L, System.currentTimeMillis() - runStartMs)
                                val elapsedSec = maxOf(0.05, elapsedMs / 1000.0)
                                val sps = procNow / elapsedSec
                                val spm = sps * 60.0
                                val avgMs = if (procNow > 0) elapsedMs.toDouble() / procNow else 0.0
                                val rem = maxOf(0, total - procNow)
                                val eta = if (sps > 0.05 && rem > 0) (rem / sps).toLong() else 0L
                                val capNow = adaptiveConcurrencyCap.get()
                                val engNow = currentActiveEngine.get()
                                val modNow = currentActiveModel.get()

                                val netSnap = adaptiveCtrl.snapshot(sps)
                                val msg = if (outcome.rateLimited) {
                                    "تهدئة تلقائية 429 ($capNow مسارات · دفعة ${netSnap.recommendedBatchSize}) · ${"%.0f".format(spm)}/د"
                                } else {
                                    "تكيفي ($capNow/$maxWorkers مسارات · دفعة ${netSnap.recommendedBatchSize} · $engNow) · ${"%.0f".format(spm)}/د"
                                }

                                onProgress(
                                    HighSpeedProgressSnapshot(
                                        totalQueued = total,
                                        processedCount = procNow,
                                        fetchedCount = fetchedNow,
                                        succeededCount = succNow,
                                        needsReviewCount = revNow,
                                        failedCount = failNow,
                                        memoryHitsCount = memHits,
                                        activeWorkersCount = capNow,
                                        batchIndex = doneBatches,
                                        totalBatches = maxOf(doneBatches, estimatedTotalBatches),
                                        stringsPerMinute = spm,
                                        stringsPerSecond = sps,
                                        estimatedRemainingSeconds = eta,
                                        rateLimited = outcome.rateLimited,
                                        fastestEngine = outcome.fastestEngineUsed,
                                        statusMessage = msg,
                                        lastError = outcome.errorMessage,
                                        elapsedMs = elapsedMs,
                                        avgMsPerString = avgMs,
                                        successfulRequests = reqSuccessTotal.get(),
                                        failedRequests = reqFailureTotal.get(),
                                        activeEngineName = engNow,
                                        activeModelName = modNow,
                                        ewmaLatencyMs = netSnap.ewmaLatencyMs,
                                        slowServerDetected = netSnap.slowServerDetected,
                                        currentDynamicBatchSize = netSnap.recommendedBatchSize,
                                        networkStatusLabelAr = netSnap.networkStatusLabelAr
                                    )
                                )
                            }

                            if (delayBetweenBatchesMs > 0 && pendingQueue.isNotEmpty() && !stopFlag.get()) {
                                delay(delayBetweenBatchesMs.toLong())
                            }
                        } finally {
                            repBatch.forEach { adaptiveCtrl.releaseInFlight(it.sourceText.trim().lowercase()) }
                            inFlightWorkers.decrementAndGet()
                        }
                    }
                }
            }
            workers.awaitAll()
        }

        // Automatic Failed-Entry Recovery Pass (retains all succeeded entries; retries ONLY failed entries via alternate engines)
        var retriedCount = 0
        var recoveredCount = 0
        val failedToRetry = mutableListOf<TranslationEntryEntity>()
        while (true) {
            val item = failedReps.poll() ?: break
            failedToRetry.add(item)
        }

        if (failedToRetry.isNotEmpty() && !isStopRequested()) {
            val activeAlternates = engineConfig.orderedActiveEngines()
            if (activeAlternates.isNotEmpty()) {
                val retryBatches = buildPriorityBatches(failedToRetry, min(effectiveBatchSize, 24))
                val recoveryConfig = engineConfig.copy(
                    multiEngineMode = MultiEngineMode.FALLBACK_PRIORITY,
                    enabledEngines = activeAlternates.toSet()
                )
                for (rBatch in retryBatches) {
                    currentCoroutineContext().ensureActive()
                    if (isStopRequested()) break
                    val retryItems = rBatch.map { rep ->
                        val ctx = contextByEntryId[rep.id]
                        TranslationBatchItem(
                            entryId = rep.id,
                            entryUid = rep.entryUid,
                            filePath = rep.filePath,
                            sourceText = rep.sourceText,
                            contextHint = ctx?.semanticHintForEngine.orEmpty(),
                            uiRoleHint = ctx?.uiRole?.name.orEmpty()
                        )
                    }
                    val retryOutcome = apiClient.translateBatchWithRetry(
                        batch = retryItems,
                        timeoutSeconds = timeoutSeconds,
                        maxRetries = maxOf(1, min(2, maxRetries)),
                        engineConfig = recoveryConfig,
                        protectedProperNouns = protectedProperNouns
                    )
                    reqSuccessTotal.addAndGet(retryOutcome.successfulRequests)
                    reqFailureTotal.addAndGet(retryOutcome.failedRequests)
                    retryOutcome.fastestEngineUsed?.let { currentActiveEngine.set(it.shortName) }
                    if (retryOutcome.activeModelName.isNotBlank()) currentActiveModel.set(retryOutcome.activeModelName)

                    val recUpdates = mutableListOf<BatchEntryPersistUpdate>()
                    for (rep in rBatch) {
                        val duplicates = groupedBySource[rep.sourceText].orEmpty()
                        retriedCount += duplicates.size
                        val acc = retryOutcome.accepted[rep.id]
                        val rev = retryOutcome.needsReview[rep.id]
                        val eng = (retryOutcome.winningEngines[rep.id]
                            ?: retryOutcome.reviewEngines[rep.id]
                            ?: engineConfig.engine).name
                        when {
                            acc != null -> {
                                val (_, repairedAcc, _) = SmartAiTranslationEngine.detectAndRepairArabicDefects(rep.sourceText, acc)
                                for (dup in duplicates) {
                                    val qa = evaluateTranslationWithQa(dup, repairedAcc, TranslationStatus.AUTO_TRANSLATED, protectedProperNouns)
                                    recUpdates.add(BatchEntryPersistUpdate(dup, repairedAcc, qa.first, qa.second, eng))
                                    failedCounter.updateAndGet { maxOf(0, it - 1) }
                                    if (qa.first == TranslationStatus.AUTO_TRANSLATED) {
                                        succeededCounter.incrementAndGet()
                                        recoveredCount++
                                    } else {
                                        reviewCounter.incrementAndGet()
                                        recoveredCount++
                                    }
                                    fetchedCounter.incrementAndGet()
                                }
                            }
                            rev != null -> {
                                for (dup in duplicates) {
                                    recUpdates.add(BatchEntryPersistUpdate(dup, rev.first, TranslationStatus.NEEDS_REVIEW, rev.second, eng))
                                    failedCounter.updateAndGet { maxOf(0, it - 1) }
                                    reviewCounter.incrementAndGet()
                                    recoveredCount++
                                    fetchedCounter.incrementAndGet()
                                }
                            }
                        }
                    }
                    if (recUpdates.isNotEmpty()) {
                        persistMutex.withLock {
                            persistBatch(recUpdates, retryOutcome.engineAttemptStats, retryOutcome.winningEngines.values)
                        }
                    }
                }
            }
        }

        val totalElapsedMs = maxOf(1L, System.currentTimeMillis() - runStartMs)
        val finalProcessed = processedCounter.get()
        val finalSucceeded = succeededCounter.get()
        val finalReview = reviewCounter.get()
        val finalFailed = failedCounter.get()
        val finalFetched = fetchedCounter.get()
        val finalSps = finalProcessed / maxOf(0.05, totalElapsedMs / 1000.0)
        val finalSpm = finalSps * 60.0
        val finalAvgMs = if (finalProcessed > 0) totalElapsedMs.toDouble() / finalProcessed else 0.0
        val finalReqSucc = reqSuccessTotal.get()
        val finalReqFail = reqFailureTotal.get()
        val finalEngineName = currentActiveEngine.get()
        val finalModelName = currentActiveModel.get()
        val usedWorkers = peakConcurrencyUsed.get().coerceAtLeast(1)

        val finalMsg = buildString {
            append("اكتملت في ${"%.2f".format(totalElapsedMs / 1000.0)}ث (${"%.1f".format(finalSpm)} نص/د · ${"%.1f".format(finalAvgMs)} ms/نص): ")
            append("نجاح $finalSucceeded")
            if (memHits > 0) append(" (ذاكرة $memHits)")
            if (recoveredCount > 0) append(" · تعافٍ تلقائي $recoveredCount")
            append(" · مراجعة $finalReview · فشل $finalFailed")
        }

        val finalNet = adaptiveCtrl.snapshot(finalSps)
        onProgress(
            HighSpeedProgressSnapshot(
                totalQueued = total,
                processedCount = finalProcessed,
                fetchedCount = finalFetched,
                succeededCount = finalSucceeded,
                needsReviewCount = finalReview,
                failedCount = finalFailed,
                memoryHitsCount = memHits,
                activeWorkersCount = 0,
                batchIndex = batchDoneCounter.get(),
                totalBatches = maxOf(batchDoneCounter.get(), estimatedTotalBatches),
                stringsPerMinute = finalSpm,
                stringsPerSecond = finalSps,
                estimatedRemainingSeconds = 0L,
                rateLimited = sawRateLimitAny.get(),
                fastestEngine = null,
                statusMessage = finalMsg,
                lastError = lastErrorMsg.get(),
                elapsedMs = totalElapsedMs,
                avgMsPerString = finalAvgMs,
                successfulRequests = finalReqSucc,
                failedRequests = finalReqFail,
                activeEngineName = finalEngineName,
                activeModelName = finalModelName,
                ewmaLatencyMs = finalNet.ewmaLatencyMs,
                slowServerDetected = finalNet.slowServerDetected,
                currentDynamicBatchSize = finalNet.recommendedBatchSize,
                networkStatusLabelAr = finalNet.networkStatusLabelAr
            )
        )

        HighSpeedRunSummary(
            totalQueued = total,
            processedCount = finalProcessed,
            fetchedCount = finalFetched,
            succeededCount = finalSucceeded,
            needsReviewCount = finalReview,
            failedCount = finalFailed,
            memoryHitsCount = memHits,
            retriedFailedCount = retriedCount,
            recoveredOnRetryCount = recoveredCount,
            stringsPerMinute = finalSpm,
            stringsPerSecond = finalSps,
            workerCountUsed = usedWorkers,
            elapsedMs = totalElapsedMs,
            statusMessage = finalMsg,
            lastError = lastErrorMsg.get(),
            avgMsPerString = finalAvgMs,
            successfulRequests = finalReqSucc,
            failedRequests = finalReqFail,
            activeEngineName = finalEngineName,
            activeModelName = finalModelName,
            ewmaLatencyMs = finalNet.ewmaLatencyMs,
            slowServerDetected = finalNet.slowServerDetected,
            finalDynamicBatchSize = finalNet.recommendedBatchSize,
            suppressedDuplicatesCount = finalNet.suppressedDuplicatesCount
        )
    }

    internal fun evaluateTranslationWithQa(
        entry: TranslationEntryEntity,
        translation: String,
        explicitStatus: TranslationStatus,
        protectedProperNouns: List<String>
    ): Pair<TranslationStatus, String?> {
        if (translation.isBlank()) return TranslationStatus.PENDING to null
        val eval = QualityAssuranceEngine.evaluateEntryQuality(
            item = QaInputItem(
                id = entry.id,
                entryUid = entry.entryUid,
                filePath = entry.filePath,
                sourceText = entry.sourceText,
                translatedText = translation,
                status = explicitStatus
            ),
            keepUntranslatedTerms = protectedProperNouns.toSet()
        )
        return if (eval.passed) {
            explicitStatus to null
        } else {
            TranslationStatus.NEEDS_REVIEW to (eval.primaryReason ?: "يحتاج مراجعة جودة الترجمة")
        }
    }
}

