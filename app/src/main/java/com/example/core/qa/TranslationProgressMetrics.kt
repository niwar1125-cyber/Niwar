package com.example.core.qa

import com.example.core.code.CodeAnalysisReport
import com.example.core.parsers.TranslationStatus
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.local.TranslationEntryEntity
import java.io.File

data class StageProgressMetrics(
    val analysisRatio: Float,
    val translationRatio: Float,
    val codeRepairRatio: Float,
    val qualityRatio: Float,
    val exportZipRatio: Float
)

data class LiveTranslationMetrics(
    val totalStrings: Int,
    val translatableStrings: Int,
    val translatedSuccessCount: Int,
    val inProgressCount: Int,
    val untranslatedCount: Int,
    val failedCount: Int,
    val needsReviewCount: Int,
    val skippedCount: Int,
    val completionPercent: Float,
    val successRatePercent: Float,
    val estimatedRemainingSeconds: Long,
    val stringsPerMinute: Double,
    val totalFilesCount: Int,
    val analyzedFilesCount: Int,
    val modifiedFilesCount: Int,
    val stages: StageProgressMetrics
)

object TranslationProgressCalculator {

    fun calculate(
        project: ModProjectEntity?,
        files: List<ModFileEntity>,
        entries: List<TranslationEntryEntity>,
        checkpoint: TranslationCheckpointEntity?,
        codeAnalysis: CodeAnalysisReport? = null,
        patchesAppliedCount: Int = 0
    ): LiveTranslationMetrics {
        val total = entries.size
        val skipped = entries.count { it.status == TranslationStatus.SKIPPED.name }
        val translatable = maxOf(0, total - skipped)
        val failed = entries.count { it.status == TranslationStatus.FAILED.name }
        val needsReview = entries.count { it.status == TranslationStatus.NEEDS_REVIEW.name }
        val translatedSuccess = entries.count {
            it.translatedText.isNotBlank() &&
                it.status != TranslationStatus.FAILED.name &&
                it.status != TranslationStatus.NEEDS_REVIEW.name &&
                it.status != TranslationStatus.REJECTED.name &&
                it.status != TranslationStatus.SKIPPED.name &&
                it.status != TranslationStatus.PENDING.name
        }
        val untranslated = entries.count {
            it.status != TranslationStatus.FAILED.name &&
                it.status != TranslationStatus.SKIPPED.name &&
                (it.translatedText.isBlank() || it.status == TranslationStatus.PENDING.name || it.status == TranslationStatus.REJECTED.name)
        }

        val isRunning = checkpoint?.status == "RUNNING"
        val inProgress = if (checkpoint != null && isRunning) {
            maxOf(0, checkpoint.totalQueued - checkpoint.processedCount)
        } else 0

        // Exact completion formula: (translatedSuccess / translatable) * 100
        val completionPct = if (translatable > 0) {
            ((translatedSuccess.toFloat() / translatable.toFloat()) * 100f).coerceIn(0f, 100f)
        } else 0f

        val attempted = translatedSuccess + failed + needsReview
        val successRatePct = if (attempted > 0) {
            ((translatedSuccess.toFloat() / attempted.toFloat()) * 100f).coerceIn(0f, 100f)
        } else if (translatedSuccess > 0) 100f else 0f

        val speed = checkpoint?.stringsPerMinute ?: 0.0
        val etaSec = when {
            checkpoint != null && isRunning && checkpoint.estimatedRemainingSeconds > 0L -> checkpoint.estimatedRemainingSeconds
            speed > 0.1 && (untranslated + failed) > 0 -> (((untranslated + failed) / speed) * 60.0).toLong()
            else -> 0L
        }

        val modifiedFiles = entries.filter { it.translatedText.isNotBlank() }.map { it.filePath }.distinct().size
        val analyzedFiles = files.count { it.statusLabel != "متجاهل" }

        val analysisRatio = if (project != null && files.isNotEmpty()) 1f else 0f
        val translationRatio = (completionPct / 100f).coerceIn(0f, 1f)
        val codeRepairRatio = when {
            project == null -> 0f
            codeAnalysis == null -> if (patchesAppliedCount > 0) 0.8f else 0.5f
            codeAnalysis.issues.isEmpty() || codeAnalysis.autoFixableCount == 0 -> 1f
            else -> {
                val totalSignals = codeAnalysis.issues.size + patchesAppliedCount
                if (totalSignals <= 0) 1f else (patchesAppliedCount.toFloat() / totalSignals.toFloat()).coerceIn(0.15f, 0.95f)
            }
        }
        val qualityRatio = if (translatable > 0) {
            (translatedSuccess.toFloat() / maxOf(1, translatable).toFloat()).coerceIn(0f, 1f)
        } else 0f
        val exportZipRatio = if (project?.lastExportedPath != null && File(project.lastExportedPath).exists()) 1f else 0f

        return LiveTranslationMetrics(
            totalStrings = total,
            translatableStrings = translatable,
            translatedSuccessCount = translatedSuccess,
            inProgressCount = inProgress,
            untranslatedCount = untranslated,
            failedCount = failed,
            needsReviewCount = needsReview,
            skippedCount = skipped,
            completionPercent = completionPct,
            successRatePercent = successRatePct,
            estimatedRemainingSeconds = etaSec,
            stringsPerMinute = speed,
            totalFilesCount = project?.totalFiles ?: files.size,
            analyzedFilesCount = analyzedFiles,
            modifiedFilesCount = modifiedFiles,
            stages = StageProgressMetrics(
                analysisRatio = analysisRatio,
                translationRatio = translationRatio,
                codeRepairRatio = codeRepairRatio,
                qualityRatio = qualityRatio,
                exportZipRatio = exportZipRatio
            )
        )
    }

    fun formatDurationAr(seconds: Long): String {
        if (seconds <= 0L) return "—"
        val mins = seconds / 60
        val remSec = seconds % 60
        return when {
            mins >= 60 -> "${mins / 60} س ${mins % 60} د"
            mins > 0 -> "$mins د $remSec ث"
            else -> "$remSec ث"
        }
    }
}
