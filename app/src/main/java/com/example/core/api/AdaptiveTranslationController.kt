package com.example.core.api

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

data class NetworkTelemetrySnapshot(
    val ewmaLatencyMs: Double,
    val estimatedStringsPerSec: Double,
    val slowServerDetected: Boolean,
    val recommendedBatchSize: Int,
    val recommendedConcurrency: Int,
    val suppressedDuplicatesCount: Int,
    val networkStatusLabelAr: String
)

enum class TextRoutingTier {
    FAST_TRIVIAL,       // Short UI labels / keys -> Google / Microsoft (never waste Gemini)
    CONTEXTUAL_AI       // Complex dialogue / idioms / multi-line / lore -> Gemini / OpenAI LLM
}

/**
 * Adaptive Runtime Controller for Translation Speed & Resource Optimization:
 * 1. Dynamically resizes batch size based on EWMA server latency & 429 streaks.
 * 2. Detects slow servers and scales concurrency down to prevent request pileup.
 * 3. Enforces per-service cooldown & rate distribution budgets.
 * 4. Suppresses duplicate in-flight source requests via single-flight deduplication.
 * 5. Routes simple UI strings to fast MT and reserves Gemini/LLM for complex context.
 */
class AdaptiveTranslationController(
    private val baseBatchSize: Int,
    private val maxHardwareWorkers: Int
) {
    private val ewmaLatencyBits = AtomicLong(java.lang.Double.doubleToRawLongBits(320.0))
    private val dynamicBatchSize = AtomicInteger(baseBatchSize.coerceIn(4, 60))
    private val dynamicConcurrency = AtomicInteger(maxHardwareWorkers.coerceAtLeast(1))
    private val suppressedDuplicates = AtomicInteger(0)

    private val engineCooldownUntilMs = ConcurrentHashMap<TranslationEngine, Long>()
    private val engineInFlightCounts = ConcurrentHashMap<TranslationEngine, AtomicInteger>()
    private val inFlightUniqueSources = ConcurrentHashMap.newKeySet<String>()

    fun currentEwmaLatencyMs(): Double = java.lang.Double.longBitsToDouble(ewmaLatencyBits.get())

    fun currentBatchSize(): Int = dynamicBatchSize.get()

    fun currentConcurrencyCap(): Int = dynamicConcurrency.get()

    fun currentSuppressedDuplicates(): Int = suppressedDuplicates.get()

    fun isSlowServerDetected(): Boolean = currentEwmaLatencyMs() > 2200.0

    fun classifyTextComplexity(sourceText: String, filePath: String): TextRoutingTier {
        val len = sourceText.trim().length
        val lowerPath = filePath.lowercase()
        val isDialogueOrLore = lowerPath.contains("recorded_media") ||
            lowerPath.contains("dynamicradio") ||
            lowerPath.contains("dialogue") ||
            lowerPath.contains("survivalguide") ||
            lowerPath.contains("stash")
        val hasComplexPunctuation = sourceText.contains('\n') || sourceText.contains('?') || sourceText.contains('!')
        val wordCount = sourceText.trim().split(Regex("""\s+""")).count { it.isNotBlank() }
        return if (isDialogueOrLore || hasComplexPunctuation || len >= 65 || wordCount >= 11) {
            TextRoutingTier.CONTEXTUAL_AI
        } else {
            TextRoutingTier.FAST_TRIVIAL
        }
    }

    fun selectEngineConfigForBatch(
        baseConfig: EngineConfig,
        sourcesInBatch: List<String>,
        filePaths: List<String>
    ): EngineConfig {
        val geminiEnabled = TranslationEngine.GEMINI_AI in baseConfig.enabledEngines
        val openAiEnabled = TranslationEngine.OPENAI_COMPATIBLE in baseConfig.enabledEngines &&
            (baseConfig.apiKeyFor(TranslationEngine.OPENAI_COMPATIBLE).isNotBlank() ||
                baseConfig.endpointFor(TranslationEngine.OPENAI_COMPATIBLE).isNotBlank())

        val hasComplex = sourcesInBatch.zip(filePaths).any { (src, fp) ->
            classifyTextComplexity(src, fp) == TextRoutingTier.CONTEXTUAL_AI
        }

        // Never send purely simple UI strings to Gemini when fast MT engines are enabled
        val now = System.currentTimeMillis()
        val googleHealthy = (engineCooldownUntilMs[TranslationEngine.GOOGLE_TRANSLATE] ?: 0L) <= now
        val msHealthy = (engineCooldownUntilMs[TranslationEngine.MICROSOFT_TRANSLATOR] ?: 0L) <= now

        val chosenPrimary = when {
            hasComplex && geminiEnabled && (engineCooldownUntilMs[TranslationEngine.GEMINI_AI] ?: 0L) <= now ->
                TranslationEngine.GEMINI_AI
            hasComplex && openAiEnabled && (engineCooldownUntilMs[TranslationEngine.OPENAI_COMPATIBLE] ?: 0L) <= now ->
                TranslationEngine.OPENAI_COMPATIBLE
            !hasComplex && baseConfig.engine == TranslationEngine.GEMINI_AI && googleHealthy &&
                TranslationEngine.GOOGLE_TRANSLATE in baseConfig.enabledEngines ->
                TranslationEngine.GOOGLE_TRANSLATE
            baseConfig.engine == TranslationEngine.GOOGLE_TRANSLATE && !googleHealthy && msHealthy &&
                TranslationEngine.MICROSOFT_TRANSLATOR in baseConfig.enabledEngines ->
                TranslationEngine.MICROSOFT_TRANSLATOR
            else -> baseConfig.engine
        }
        return if (chosenPrimary == baseConfig.engine) baseConfig else baseConfig.copy(engine = chosenPrimary)
    }

    fun tryClaimInFlight(normalizedSource: String): Boolean {
        val added = inFlightUniqueSources.add(normalizedSource)
        if (!added) suppressedDuplicates.incrementAndGet()
        return added
    }

    fun releaseInFlight(normalizedSource: String) {
        inFlightUniqueSources.remove(normalizedSource)
    }

    fun engineServiceLimit(engine: TranslationEngine): Int = when (engine) {
        TranslationEngine.GEMINI_AI -> 2
        TranslationEngine.OPENAI_COMPATIBLE -> 3
        TranslationEngine.GOOGLE_TRANSLATE -> maxHardwareWorkers.coerceIn(2, 6)
        TranslationEngine.MICROSOFT_TRANSLATOR -> maxHardwareWorkers.coerceIn(2, 6)
        else -> 3
    }

    fun tryAcquireEngineSlot(engine: TranslationEngine): Boolean {
        val until = engineCooldownUntilMs[engine] ?: 0L
        if (until > System.currentTimeMillis()) return false
        val counter = engineInFlightCounts.computeIfAbsent(engine) { AtomicInteger(0) }
        val limit = engineServiceLimit(engine)
        while (true) {
            val cur = counter.get()
            if (cur >= limit) return false
            if (counter.compareAndSet(cur, cur + 1)) return true
        }
    }

    fun releaseEngineSlot(engine: TranslationEngine) {
        engineInFlightCounts[engine]?.updateAndGet { max(0, it - 1) }
    }

    fun recordOutcome(
        engine: TranslationEngine,
        latencyMs: Long,
        itemsCount: Int,
        rateLimited: Boolean,
        succeeded: Boolean
    ) {
        val safeLat = max(1L, latencyMs).toDouble()
        val perBatchPrev = currentEwmaLatencyMs()
        val updatedEwma = perBatchPrev * 0.7 + safeLat * 0.3
        ewmaLatencyBits.set(java.lang.Double.doubleToRawLongBits(updatedEwma))

        if (rateLimited) {
            engineCooldownUntilMs[engine] = System.currentTimeMillis() + 3000L
            dynamicBatchSize.updateAndGet { cur -> max(4, cur / 2) }
            dynamicConcurrency.updateAndGet { cur -> max(1, cur - 1) }
        } else if (!succeeded) {
            engineCooldownUntilMs[engine] = System.currentTimeMillis() + 800L
            dynamicBatchSize.updateAndGet { cur -> max(4, (cur * 3) / 4) }
        } else {
            if (updatedEwma < 600.0 && itemsCount >= 2) {
                dynamicBatchSize.updateAndGet { cur -> min(60, max(baseBatchSize, cur + 4)) }
                dynamicConcurrency.updateAndGet { cur -> min(maxHardwareWorkers, cur + 1) }
            } else if (updatedEwma > 2400.0) {
                // Slow server detected -> shrink batch & concurrency to avoid timeouts/pileups
                dynamicBatchSize.updateAndGet { cur -> max(4, cur - 3) }
                dynamicConcurrency.updateAndGet { cur -> max(1, min(cur, 2)) }
            }
        }
    }

    fun snapshot(currentStringsPerSec: Double): NetworkTelemetrySnapshot {
        val lat = currentEwmaLatencyMs()
        val slow = lat > 2200.0
        val label = when {
            slow -> "بطيء (${lat.toInt()}ms) — تم خفض حجم الدفعة"
            lat < 500.0 -> "سريع ومستقر (${lat.toInt()}ms)"
            else -> "متوسط طبيعي (${lat.toInt()}ms)"
        }
        return NetworkTelemetrySnapshot(
            ewmaLatencyMs = lat,
            estimatedStringsPerSec = currentStringsPerSec,
            slowServerDetected = slow,
            recommendedBatchSize = dynamicBatchSize.get(),
            recommendedConcurrency = dynamicConcurrency.get(),
            suppressedDuplicatesCount = suppressedDuplicates.get(),
            networkStatusLabelAr = label
        )
    }
}
