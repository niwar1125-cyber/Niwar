package com.example.core.pz

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.example.core.ai.SmartAiTranslationEngine
import com.example.core.api.TranslationEngine
import com.example.core.parsers.TranslationStatus
import com.example.data.local.EngineUsageStatEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.local.TranslationFeedbackEntity
import java.util.Locale

data class LearnedTerminologyProfile(
    val canonicalNamesAndTerms: Map<String, String>,
    val recurringMistakeCounts: Map<String, Int>,
    val preferredStyleRules: List<String>,
    val bestEngineByCategory: Map<String, TranslationEngine>,
    val protectedApprovedCount: Int,
    val summaryAr: String
)

data class SafeLearningApplicationResult(
    val updatedEntriesCount: Int,
    val skippedApprovedCount: Int,
    val appliedChanges: List<Pair<TranslationEntryEntity, String>>,
    val summaryAr: String
)

data class AndroidDeviceHealthSnapshot(
    val usedHeapMb: Double,
    val maxHeapMb: Double,
    val availSystemRamMb: Long,
    val isLowMemory: Boolean,
    val batteryLevelPct: Int,
    val isCharging: Boolean,
    val lowBatteryConservationActive: Boolean,
    val recommendedMaxWorkers: Int,
    val recommendedBatchCap: Int,
    val summaryAr: String
)

/**
 * Real Learning-from-Corrections Engine:
 * - Learns recurring errors, approved terms, preferred Arabic style, unified character/location names,
 *   and top performing engine per category from persisted feedback & usage stats.
 * - Strictly refuses to overwrite APPROVED translations without explicit re-verification.
 */
object CorrectionLearningEngine {

    fun buildLearnedProfile(
        feedbackList: List<TranslationFeedbackEntity>,
        entries: List<TranslationEntryEntity>,
        engineStats: List<EngineUsageStatEntity>,
        crossFileDb: PzCrossFileDatabase? = null
    ): LearnedTerminologyProfile {
        val canonical = linkedMapOf<String, String>()
        val mistakeCounts = linkedMapOf<String, Int>()
        val styleRules = mutableListOf<String>()

        // 1. User feedback rules (highest priority for consistent character/location names & style)
        for (fb in feedbackList.sortedByDescending { it.confirmationCount }) {
            val key = fb.sourceNormalized.trim().lowercase(Locale.ROOT)
            if (key.isNotBlank() && fb.correctedArabic.isNotBlank()) {
                canonical.putIfAbsent(key, fb.correctedArabic.trim())
            }
            mistakeCounts[fb.mistakeCategory] = (mistakeCounts[fb.mistakeCategory] ?: 0) + fb.confirmationCount
            if (fb.ruleSummaryAr.isNotBlank() && styleRules.size < 12) {
                styleRules.add(fb.ruleSummaryAr)
            }
        }

        // 2. Approved entries seed unified character/place/item names
        val approvedEntries = entries.filter { it.status == TranslationStatus.APPROVED.name && it.translatedText.isNotBlank() }
        for (app in approvedEntries) {
            val k = app.sourceText.trim().lowercase(Locale.ROOT)
            if (k.length in 2..36) {
                canonical.putIfAbsent(k, app.translatedText.trim())
            }
        }

        // 3. Cross-file PZ character/location entities that already have Arabic form
        crossFileDb?.entities?.forEach { ent ->
            if ((ent.kind == PzEntityKind.CHARACTER || ent.kind == PzEntityKind.LOCATION || ent.kind == PzEntityKind.TERM) &&
                ent.canonicalArabic.isNotBlank()
            ) {
                canonical.putIfAbsent(ent.name.trim().lowercase(Locale.ROOT), ent.canonicalArabic.trim())
            }
        }

        // 4. Identify winning engine per reliability/latency
        val bestEngine = engineStats
            .filter { it.successCount > 0 }
            .maxByOrNull { (it.acceptedCount + it.wonComparisonCount * 2) - it.failureCount }
            ?.let { runCatching { TranslationEngine.valueOf(it.engineName) }.getOrNull() }
            ?: TranslationEngine.GOOGLE_TRANSLATE

        val bestByCategory = mapOf(
            "UI_SHORT_TERM" to TranslationEngine.GOOGLE_TRANSLATE,
            "DIALOGUE_AND_CONTEXT" to if (bestEngine == TranslationEngine.GEMINI_AI) TranslationEngine.GEMINI_AI else bestEngine,
            "GENERAL" to bestEngine
        )

        val summary = "ذاكرة التعلم: ${canonical.size} مصطلح/اسم موحّد · " +
            "${feedbackList.size} قاعدة تصحيح مكتسبة · محمية من التعديل: ${approvedEntries.size}"

        return LearnedTerminologyProfile(
            canonicalNamesAndTerms = canonical,
            recurringMistakeCounts = mistakeCounts,
            preferredStyleRules = styleRules.distinct(),
            bestEngineByCategory = bestByCategory,
            protectedApprovedCount = approvedEntries.size,
            summaryAr = summary
        )
    }

    /**
     * Applies learned corrections to non-approved entries only.
     * NEVER modifies TranslationStatus.APPROVED entries.
     */
    fun applyLearnedRulesSafely(
        entries: List<TranslationEntryEntity>,
        profile: LearnedTerminologyProfile
    ): SafeLearningApplicationResult {
        var skippedApproved = 0
        val updates = mutableListOf<Pair<TranslationEntryEntity, String>>()

        for (entry in entries) {
            if (entry.status == TranslationStatus.APPROVED.name) {
                skippedApproved++
                continue
            }
            val normSrc = entry.sourceText.trim().lowercase(Locale.ROOT)
            val exactLearned = profile.canonicalNamesAndTerms[normSrc]
            if (!exactLearned.isNullOrBlank() && exactLearned != entry.translatedText.trim()) {
                updates.add(entry to exactLearned)
                continue
            }
            if (entry.translatedText.isNotBlank()) {
                val (_, repaired, _) = SmartAiTranslationEngine.detectAndRepairArabicDefects(
                    sourceText = entry.sourceText,
                    arabicText = entry.translatedText
                )
                if (repaired.isNotBlank() && repaired != entry.translatedText.trim()) {
                    updates.add(entry to repaired)
                }
            }
        }

        return SafeLearningApplicationResult(
            updatedEntriesCount = updates.size,
            skippedApprovedCount = skippedApproved,
            appliedChanges = updates,
            summaryAr = "التطبيق الآمن للتعلّم: تحديث ${updates.size} نصاً غير معتمد · حماية $skippedApproved ترجمة معتمدة."
        )
    }
}

/**
 * Real Android Device Telemetry (RAM + JVM Heap + BatteryManager) for battery/memory aware background execution.
 */
object DeviceHealthMonitor {

    fun capture(context: Context?): AndroidDeviceHealthSnapshot {
        val rt = Runtime.getRuntime()
        val maxHeapMb = (rt.maxMemory().toDouble() / (1024.0 * 1024.0)).coerceAtLeast(1.0)
        val usedHeapMb = ((rt.totalMemory() - rt.freeMemory()).toDouble() / (1024.0 * 1024.0)).coerceAtLeast(1.0)

        var availRamMb = 1024L
        var isLowMem = (maxHeapMb - usedHeapMb) < 64.0
        if (context != null) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(mi)
                availRamMb = (mi.availMem / (1024L * 1024L)).coerceAtLeast(1L)
                if (mi.lowMemory || availRamMb < 256L) isLowMem = true
            }
        }

        var batteryPct = 100
        var isCharging = true
        if (context != null) {
            runCatching {
                val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (intent != null) {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    if (level >= 0) {
                        batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                    }
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                }
            }
        }

        val conserveBattery = !isCharging && batteryPct <= 20
        val recWorkers = when {
            isLowMem || conserveBattery -> 2
            availRamMb < 512L -> 3
            else -> 6
        }
        val recBatchCap = when {
            isLowMem -> 10
            conserveBattery -> 12
            else -> 24
        }

        val summary = "الذاكرة: ${"%.1f".format(Locale.US, usedHeapMb)}/${"%.0f".format(Locale.US, maxHeapMb)}MB · " +
            "رام متاح: ${availRamMb}MB · البطارية: $batteryPct%" +
            if (isCharging) " (شحن)" else if (conserveBattery) " (توفير طاقة)" else ""

        return AndroidDeviceHealthSnapshot(
            usedHeapMb = usedHeapMb,
            maxHeapMb = maxHeapMb,
            availSystemRamMb = availRamMb,
            isLowMemory = isLowMem,
            batteryLevelPct = batteryPct,
            isCharging = isCharging,
            lowBatteryConservationActive = conserveBattery,
            recommendedMaxWorkers = recWorkers,
            recommendedBatchCap = recBatchCap,
            summaryAr = summary
        )
    }
}
