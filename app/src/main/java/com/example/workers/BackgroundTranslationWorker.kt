package com.example.workers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MainActivity
import com.example.R
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.UnifiedMissionState
import com.example.data.local.AppDatabase
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.repository.ModTranslatorRepository
import com.example.data.repository.runUnifiedAutonomousMission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

object TranslationCheckpointStatus {
    const val IDLE = "IDLE"
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val CANCELLED = "CANCELLED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
}

class TranslationControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val projectId = intent.getStringExtra(EXTRA_PROJECT_ID) ?: return
        val action = intent.action ?: return
        val db = AppDatabase.getInstance(context)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_PAUSE -> BackgroundTranslationController.pause(context, db, projectId)
                    ACTION_CANCEL -> BackgroundTranslationController.cancel(context, db, projectId)
                    ACTION_RESUME -> BackgroundTranslationController.resume(context, db, projectId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.example.action.TRANSLATION_PAUSE"
        const val ACTION_RESUME = "com.example.action.TRANSLATION_RESUME"
        const val ACTION_CANCEL = "com.example.action.TRANSLATION_CANCEL"
        const val EXTRA_PROJECT_ID = "extra_project_id"
    }
}

object BackgroundTranslationController {
    internal fun uniqueWorkName(projectId: String) = "bg_translate_$projectId"

    fun cancelWork(context: Context, projectId: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueWorkName(projectId))
    }

    fun enqueueTranslation(
        context: Context,
        projectId: String,
        retryFailedOnly: Boolean = false,
        targetEntryIds: Set<Long>? = null
    ) {
        val data = Data.Builder()
            .putString(BackgroundTranslationWorker.KEY_PROJECT_ID, projectId)
            .putBoolean(BackgroundTranslationWorker.KEY_RETRY_FAILED_ONLY, retryFailedOnly)
            .putString(
                BackgroundTranslationWorker.KEY_TARGET_IDS_CSV,
                targetEntryIds?.joinToString(",").orEmpty()
            )
            .putBoolean(BackgroundTranslationWorker.KEY_FULL_AUTONOMOUS_MISSION, false)
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<BackgroundTranslationWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .addTag("translation_worker")
            .build()

        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(uniqueWorkName(projectId), ExistingWorkPolicy.REPLACE, request)
    }

    fun enqueueUnifiedMission(
        context: Context,
        projectId: String
    ): Boolean {
        val data = Data.Builder()
            .putString(BackgroundTranslationWorker.KEY_PROJECT_ID, projectId)
            .putBoolean(BackgroundTranslationWorker.KEY_FULL_AUTONOMOUS_MISSION, true)
            .putString(
                BackgroundTranslationWorker.KEY_TARGET_IDS_CSV,
                BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER
            )
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .build()

        val request = OneTimeWorkRequestBuilder<BackgroundTranslationWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .addTag("translation_worker")
            .addTag("unified_autonomous_worker")
            .build()

        return runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(uniqueWorkName(projectId), ExistingWorkPolicy.REPLACE, request)
            true
        }.getOrDefault(false)
    }

    suspend fun seedQueuedCheckpoint(
        db: AppDatabase,
        projectId: String,
        retryFailedOnly: Boolean,
        targetEntryIds: Set<Long>?
    ) {
        val now = System.currentTimeMillis()
        val existing = db.translationCheckpointDao().getCheckpoint(projectId)
        if (existing?.status != TranslationCheckpointStatus.RUNNING) {
            db.translationCheckpointDao().upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = TranslationCheckpointStatus.RUNNING,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIdsCsv = targetEntryIds?.joinToString(",").orEmpty(),
                    totalQueued = existing?.totalQueued ?: 0,
                    processedCount = existing?.processedCount ?: 0,
                    succeededCount = existing?.succeededCount ?: 0,
                    failedCount = existing?.failedCount ?: 0,
                    needsReviewCount = existing?.needsReviewCount ?: 0,
                    memoryHitsCount = existing?.memoryHitsCount ?: 0,
                    statusMessage = "تمت جدولة الترجمة بالخلفية — بانتظار بدء التنفيذ…",
                    startedAtMillis = existing?.startedAtMillis ?: now,
                    updatedAtMillis = now
                )
            )
        }
    }

    suspend fun seedUnifiedQueuedCheckpoint(
        db: AppDatabase,
        projectId: String
    ) {
        val now = System.currentTimeMillis()
        db.translationCheckpointDao().upsertCheckpoint(
            TranslationCheckpointEntity(
                projectId = projectId,
                status = TranslationCheckpointStatus.RUNNING,
                retryFailedOnly = false,
                targetEntryIdsCsv = BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER,
                totalQueued = 100,
                processedCount = 2,
                statusMessage = "بدء المهمة الذكية الشاملة بالخلفية (فحص، إصلاح، ترجمة، مراجعة، وتصدير)…",
                startedAtMillis = now,
                updatedAtMillis = now
            )
        )
    }

    suspend fun pause(context: Context, db: AppDatabase, projectId: String) {
        db.translationCheckpointDao().updateStatus(
            projectId = projectId,
            status = TranslationCheckpointStatus.PAUSED,
            statusMessage = "تم إيقاف المهمة مؤقتاً — يمكنك الاستكمال من نفس النقطة."
        )
        cancelWork(context, projectId)
    }

    suspend fun cancel(context: Context, db: AppDatabase, projectId: String) {
        db.translationCheckpointDao().updateStatus(
            projectId = projectId,
            status = TranslationCheckpointStatus.CANCELLED,
            statusMessage = "تم إلغاء الدفعة مع حفظ جميع الترجمات والإصلاحات المنجزة."
        )
        cancelWork(context, projectId)
    }

    suspend fun resume(context: Context, db: AppDatabase, projectId: String) {
        val cp = db.translationCheckpointDao().getCheckpoint(projectId)
        if (cp?.targetEntryIdsCsv == BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER) {
            seedUnifiedQueuedCheckpoint(db, projectId)
            enqueueUnifiedMission(context, projectId)
            return
        }
        val ids = cp?.targetEntryIdsCsv
            ?.split(',')
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
        enqueueTranslation(
            context = context,
            projectId = projectId,
            retryFailedOnly = cp?.retryFailedOnly ?: false,
            targetEntryIds = ids
        )
    }

    suspend fun resumeActiveWorkersIfNeeded(context: Context, db: AppDatabase) {
        val active = db.translationCheckpointDao().getActiveCheckpoints()
        val running = active.firstOrNull { it.status == TranslationCheckpointStatus.RUNNING } ?: return
        val isUnified = running.targetEntryIdsCsv == BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER
        val ids = if (isUnified) null else running.targetEntryIdsCsv
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .toSet()
            .takeIf { it.isNotEmpty() }
        val data = Data.Builder()
            .putString(BackgroundTranslationWorker.KEY_PROJECT_ID, running.projectId)
            .putBoolean(BackgroundTranslationWorker.KEY_RETRY_FAILED_ONLY, running.retryFailedOnly)
            .putString(
                BackgroundTranslationWorker.KEY_TARGET_IDS_CSV,
                if (isUnified) BackgroundTranslationWorker.AUTONOMOUS_MODE_MARKER else ids?.joinToString(",").orEmpty()
            )
            .putBoolean(BackgroundTranslationWorker.KEY_FULL_AUTONOMOUS_MISSION, isUnified)
            .build()
        val netType = if (isUnified) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED
        val request = OneTimeWorkRequestBuilder<BackgroundTranslationWorker>()
            .setInputData(data)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(netType).build())
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(uniqueWorkName(running.projectId), ExistingWorkPolicy.KEEP, request)
    }
}

class BackgroundTranslationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val db = AppDatabase.getInstance(appContext)
    private val repository = ModTranslatorRepository(appContext, db)
    private val checkpointDao = db.translationCheckpointDao()

    override suspend fun doWork(): Result {
        val projectId = inputData.getString(KEY_PROJECT_ID) ?: return Result.failure()
        val retryFailedOnly = inputData.getBoolean(KEY_RETRY_FAILED_ONLY, false)
        val targetIdsCsv = inputData.getString(KEY_TARGET_IDS_CSV).orEmpty()
        val targetIds = targetIdsCsv
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .toSet()
            .takeIf { it.isNotEmpty() }

        val project = db.modProjectDao().getProjectById(projectId) ?: return Result.failure()
        val modTitle = project.modDisplayName.ifBlank { project.archiveName }

        ensureChannel()
        try {
            setForeground(createForegroundInfo(projectId, modTitle, 0, 1, "جاري تحضير الترجمة بالخلفية…"))
        } catch (_: Throwable) {
            // Foreground promotion may be unavailable in headless unit test runners or restricted OS states
        }

        val settings = repository.settingsFlow.first()
        val initialHealth = com.example.core.pz.DeviceHealthMonitor.capture(applicationContext)
        val effectiveSettings = if (initialHealth.isLowMemory || initialHealth.lowBatteryConservationActive) {
            settings.copy(batchSize = minOf(settings.batchSize, initialHealth.recommendedBatchCap))
        } else {
            settings
        }

        val fullAutonomous = inputData.getBoolean(KEY_FULL_AUTONOMOUS_MISSION, false)
        if (fullAutonomous) {
            return runUnifiedAutonomousWork(projectId, modTitle, effectiveSettings)
        }

        val engineCfg = effectiveSettings.toEngineConfig()
        val allEntries = db.translationEntryDao().getEntriesForProject(projectId)

        val baseCandidates = allEntries.filter { e ->
            if (targetIds != null) {
                e.id in targetIds && e.status != TranslationStatus.APPROVED.name && e.status != TranslationStatus.AUTO_TRANSLATED.name
            } else if (e.status == TranslationStatus.APPROVED.name || e.status == TranslationStatus.SKIPPED.name) {
                false
            } else if (retryFailedOnly) {
                e.status == TranslationStatus.FAILED.name || e.status == TranslationStatus.NEEDS_REVIEW.name
            } else {
                e.translatedText.isBlank() || e.status == TranslationStatus.FAILED.name
            }
        }
        val candidates = if (targetIds == null && !retryFailedOnly && effectiveSettings.onlyChangedFilesOnBatch) {
            repository.filterChangedFilesCandidates(projectId, baseCandidates, onlyChangedFiles = true)
        } else {
            baseCandidates
        }

        if (candidates.isEmpty()) {
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = TranslationCheckpointStatus.COMPLETED,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIdsCsv = targetIdsCsv,
                    totalQueued = 0,
                    processedCount = 0,
                    statusMessage = "جميع النصوص المستهدفة مترجمة بالفعل.",
                    startedAtMillis = System.currentTimeMillis(),
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            return Result.success()
        }

        val startedAt = System.currentTimeMillis()
        val total = candidates.size
        var latestProcessed = 0
        var latestSucceeded = 0
        var latestFailed = 0
        var latestNeedsReview = 0
        var latestMemHits = 0
        val pausedRequested = AtomicBoolean(false)
        val cancelledRequested = AtomicBoolean(false)
        var lastNotifMs = 0L

        val healthNotice = if (initialHealth.isLowMemory || initialHealth.lowBatteryConservationActive) {
            " | وضع حماية الجهاز (${initialHealth.summaryAr})"
        } else ""

        checkpointDao.upsertCheckpoint(
            TranslationCheckpointEntity(
                projectId = projectId,
                status = TranslationCheckpointStatus.RUNNING,
                retryFailedOnly = retryFailedOnly,
                targetEntryIdsCsv = targetIdsCsv,
                totalQueued = total,
                processedCount = 0,
                statusMessage = "بدء الترجمة السريعة بالخلفية ($total نصاً)$healthNotice…",
                startedAtMillis = startedAt,
                updatedAtMillis = startedAt
            )
        )

        try {
            val summary = repository.translateEntriesHighSpeed(
                projectId = projectId,
                candidates = candidates,
                settings = effectiveSettings,
                engineConfig = engineCfg,
                isStopRequested = {
                    val cp = checkpointDao.getCheckpoint(projectId)
                    when {
                        cp?.status == TranslationCheckpointStatus.CANCELLED -> {
                            cancelledRequested.set(true)
                            true
                        }
                        cp?.status == TranslationCheckpointStatus.PAUSED -> {
                            pausedRequested.set(true)
                            true
                        }
                        isStopped || !kotlinx.coroutines.currentCoroutineContext().isActive -> {
                            pausedRequested.set(true)
                            true
                        }
                        else -> false
                    }
                },
                onProgress = { snap ->
                    latestProcessed = snap.processedCount
                    latestSucceeded = snap.succeededCount
                    latestFailed = snap.failedCount
                    latestNeedsReview = snap.needsReviewCount
                    latestMemHits = snap.memoryHitsCount

                    val cpNow = checkpointDao.getCheckpoint(projectId)
                    if (cpNow?.status != TranslationCheckpointStatus.PAUSED &&
                        cpNow?.status != TranslationCheckpointStatus.CANCELLED
                    ) {
                        checkpointDao.upsertCheckpoint(
                            TranslationCheckpointEntity(
                                projectId = projectId,
                                status = TranslationCheckpointStatus.RUNNING,
                                retryFailedOnly = retryFailedOnly,
                                targetEntryIdsCsv = targetIdsCsv,
                                totalQueued = snap.totalQueued,
                                processedCount = snap.processedCount,
                                succeededCount = snap.succeededCount,
                                failedCount = snap.failedCount,
                                needsReviewCount = snap.needsReviewCount,
                                memoryHitsCount = snap.memoryHitsCount,
                                stringsPerMinute = snap.stringsPerMinute,
                                estimatedRemainingSeconds = snap.estimatedRemainingSeconds,
                                statusMessage = snap.statusMessage,
                                lastError = snap.lastError,
                                startedAtMillis = startedAt,
                                updatedAtMillis = System.currentTimeMillis()
                            )
                        )
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastNotifMs >= 450L) {
                            lastNotifMs = nowMs
                            try {
                                setForeground(
                                    createForegroundInfo(
                                        projectId,
                                        modTitle,
                                        snap.processedCount,
                                        snap.totalQueued,
                                        snap.statusMessage
                                    )
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            )

            latestProcessed = summary.processedCount
            latestSucceeded = summary.succeededCount
            latestFailed = summary.failedCount
            latestNeedsReview = summary.needsReviewCount
            latestMemHits = summary.memoryHitsCount

            if (cancelledRequested.get()) {
                checkpointDao.upsertCheckpoint(
                    TranslationCheckpointEntity(
                        projectId = projectId,
                        status = TranslationCheckpointStatus.CANCELLED,
                        retryFailedOnly = retryFailedOnly,
                        targetEntryIdsCsv = targetIdsCsv,
                        totalQueued = total,
                        processedCount = latestProcessed,
                        succeededCount = latestSucceeded,
                        failedCount = latestFailed,
                        needsReviewCount = latestNeedsReview,
                        memoryHitsCount = latestMemHits,
                        statusMessage = "تم إلغاء الدفعة مع حفظ جميع الترجمات المنجزة ($latestProcessed/$total).",
                        startedAtMillis = startedAt,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                )
                return Result.success()
            }

            if (pausedRequested.get()) {
                checkpointDao.upsertCheckpoint(
                    TranslationCheckpointEntity(
                        projectId = projectId,
                        status = TranslationCheckpointStatus.PAUSED,
                        retryFailedOnly = retryFailedOnly,
                        targetEntryIdsCsv = targetIdsCsv,
                        totalQueued = total,
                        processedCount = latestProcessed,
                        succeededCount = latestSucceeded,
                        failedCount = latestFailed,
                        needsReviewCount = latestNeedsReview,
                        memoryHitsCount = latestMemHits,
                        statusMessage = "توقفت الترجمة مؤقتاً عند $latestProcessed/$total — التقدم محفوظ بالكامل.",
                        startedAtMillis = startedAt,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                )
                return Result.success()
            }

            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = TranslationCheckpointStatus.COMPLETED,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIdsCsv = targetIdsCsv,
                    totalQueued = total,
                    processedCount = summary.processedCount,
                    succeededCount = summary.succeededCount,
                    failedCount = summary.failedCount,
                    needsReviewCount = summary.needsReviewCount,
                    memoryHitsCount = summary.memoryHitsCount,
                    stringsPerMinute = summary.stringsPerMinute,
                    estimatedRemainingSeconds = 0L,
                    statusMessage = summary.statusMessage,
                    lastError = summary.lastError,
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            postCompletionNotification(modTitle, summary.succeededCount, summary.failedCount)
            return Result.success()
        } catch (_: CancellationException) {
            val current = checkpointDao.getCheckpoint(projectId)
            val finalStatus = if (current?.status == TranslationCheckpointStatus.CANCELLED || cancelledRequested.get()) {
                TranslationCheckpointStatus.CANCELLED
            } else {
                TranslationCheckpointStatus.PAUSED
            }
            val msg = if (finalStatus == TranslationCheckpointStatus.CANCELLED) {
                "تم إلغاء الدفعة مع حفظ جميع الترجمات المنجزة ($latestProcessed/$total)."
            } else {
                "توقفت الترجمة مؤقتاً عند $latestProcessed/$total — التقدم محفوظ بالكامل."
            }
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = finalStatus,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIdsCsv = targetIdsCsv,
                    totalQueued = total,
                    processedCount = latestProcessed,
                    succeededCount = latestSucceeded,
                    failedCount = latestFailed,
                    needsReviewCount = latestNeedsReview,
                    memoryHitsCount = latestMemHits,
                    stringsPerMinute = 0.0,
                    estimatedRemainingSeconds = 0L,
                    statusMessage = msg,
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            return Result.success()
        } catch (e: Exception) {
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = TranslationCheckpointStatus.FAILED,
                    retryFailedOnly = retryFailedOnly,
                    targetEntryIdsCsv = targetIdsCsv,
                    totalQueued = total,
                    processedCount = latestProcessed,
                    succeededCount = latestSucceeded,
                    failedCount = latestFailed,
                    needsReviewCount = latestNeedsReview,
                    memoryHitsCount = latestMemHits,
                    stringsPerMinute = 0.0,
                    estimatedRemainingSeconds = 0L,
                    statusMessage = "تعذرت المتابعة: ${e.message} (المنجز محفوظ)",
                    lastError = e.message,
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            return Result.retry()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "تقدم ترجمة المودات",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "يعرض تقدم الترجمة بالخلفية وإمكانية الإيقاف المؤقت أو الإلغاء."
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun createForegroundInfo(
        projectId: String,
        modTitle: String,
        processed: Int,
        total: Int,
        detail: String
    ): ForegroundInfo {
        val notification = buildProgressNotification(projectId, modTitle, processed, total, detail)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun buildProgressNotification(
        projectId: String,
        modTitle: String,
        processed: Int,
        total: Int,
        detail: String
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            applicationContext,
            100,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = PendingIntent.getBroadcast(
            applicationContext,
            101,
            Intent(applicationContext, TranslationControlReceiver::class.java).apply {
                action = TranslationControlReceiver.ACTION_PAUSE
                putExtra(TranslationControlReceiver.EXTRA_PROJECT_ID, projectId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getBroadcast(
            applicationContext,
            102,
            Intent(applicationContext, TranslationControlReceiver::class.java).apply {
                action = TranslationControlReceiver.ACTION_CANCEL
                putExtra(TranslationControlReceiver.EXTRA_PROJECT_ID, projectId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val safeTotal = maxOf(1, total)
        val pct = ((processed.toFloat() / safeTotal) * 100).toInt().coerceIn(0, 100)

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("تعريب: $modTitle ($pct%)")
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(safeTotal, processed.coerceIn(0, safeTotal), total <= 0)
            .setContentIntent(openAppIntent)
            .addAction(0, "إيقاف مؤقت", pauseIntent)
            .addAction(0, "إلغاء", cancelIntent)
            .build()
    }

    private fun postCompletionNotification(modTitle: String, succeeded: Int, failed: Int) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openAppIntent = PendingIntent.getActivity(
            applicationContext,
            103,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val note = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("انتهت ترجمة $modTitle")
            .setContentText("نجاح: $succeeded نصاً · فشل: $failed")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()
        runCatching { nm.notify(COMPLETION_NOTIFICATION_ID, note) }
    }

    private suspend fun runUnifiedAutonomousWork(
        projectId: String,
        modTitle: String,
        effectiveSettings: com.example.data.security.TranslatorSettings
    ): Result {
        val startedAt = System.currentTimeMillis()
        val pausedRequested = AtomicBoolean(false)
        val cancelledRequested = AtomicBoolean(false)
        var lastNotifMs = 0L
        var latestState = UnifiedMissionState(projectId = projectId)

        return try {
            val finalState = repository.runUnifiedAutonomousMission(
                projectId = projectId,
                settings = effectiveSettings,
                isStopRequested = {
                    val cp = checkpointDao.getCheckpoint(projectId)
                    when {
                        cp?.status == TranslationCheckpointStatus.CANCELLED -> {
                            cancelledRequested.set(true)
                            true
                        }
                        cp?.status == TranslationCheckpointStatus.PAUSED -> {
                            pausedRequested.set(true)
                            true
                        }
                        isStopped || !kotlinx.coroutines.currentCoroutineContext().isActive -> {
                            pausedRequested.set(true)
                            true
                        }
                        else -> false
                    }
                },
                onStateUpdate = { st ->
                    latestState = st
                    val cpNow = checkpointDao.getCheckpoint(projectId)
                    if (cpNow?.status != TranslationCheckpointStatus.PAUSED &&
                        cpNow?.status != TranslationCheckpointStatus.CANCELLED &&
                        st.isRunning
                    ) {
                        checkpointDao.upsertCheckpoint(
                            TranslationCheckpointEntity(
                                projectId = projectId,
                                status = TranslationCheckpointStatus.RUNNING,
                                retryFailedOnly = false,
                                targetEntryIdsCsv = AUTONOMOUS_MODE_MARKER,
                                totalQueued = 100,
                                processedCount = st.overallPercent.coerceIn(0, 100),
                                succeededCount = st.succeededTranslations,
                                failedCount = st.failedTranslations,
                                needsReviewCount = st.needsInterventionErrors.size,
                                statusMessage = "${st.currentStageLabelAr} — ${st.projectStatusAr}",
                                startedAtMillis = startedAt,
                                updatedAtMillis = System.currentTimeMillis()
                            )
                        )
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastNotifMs >= 450L) {
                            lastNotifMs = nowMs
                            try {
                                setForeground(
                                    createForegroundInfo(
                                        projectId,
                                        modTitle,
                                        st.overallPercent,
                                        100,
                                        st.currentStageLabelAr
                                    )
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            )
            latestState = finalState

            val finalStatus = when {
                cancelledRequested.get() -> TranslationCheckpointStatus.CANCELLED
                pausedRequested.get() || finalState.isPaused -> TranslationCheckpointStatus.PAUSED
                else -> TranslationCheckpointStatus.COMPLETED
            }
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = finalStatus,
                    retryFailedOnly = false,
                    targetEntryIdsCsv = AUTONOMOUS_MODE_MARKER,
                    totalQueued = 100,
                    processedCount = finalState.overallPercent.coerceIn(0, 100),
                    succeededCount = finalState.succeededTranslations,
                    failedCount = finalState.failedTranslations,
                    needsReviewCount = finalState.needsInterventionErrors.size,
                    lastError = finalState.needsInterventionErrors.firstOrNull(),
                    statusMessage = finalState.projectStatusAr,
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            if (finalStatus == TranslationCheckpointStatus.COMPLETED) {
                postCompletionNotification(modTitle, finalState.succeededTranslations, finalState.failedTranslations)
            }
            Result.success()
        } catch (_: CancellationException) {
            val current = checkpointDao.getCheckpoint(projectId)
            val status = if (current?.status == TranslationCheckpointStatus.CANCELLED || cancelledRequested.get()) {
                TranslationCheckpointStatus.CANCELLED
            } else {
                TranslationCheckpointStatus.PAUSED
            }
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = status,
                    retryFailedOnly = false,
                    targetEntryIdsCsv = AUTONOMOUS_MODE_MARKER,
                    totalQueued = 100,
                    processedCount = latestState.overallPercent.coerceIn(0, 100),
                    succeededCount = latestState.succeededTranslations,
                    failedCount = latestState.failedTranslations,
                    needsReviewCount = latestState.needsInterventionErrors.size,
                    statusMessage = "تم حفظ المنجز عند ${latestState.overallPercent}% — يمكنك الاستكمال.",
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            Result.success()
        } catch (e: Exception) {
            checkpointDao.upsertCheckpoint(
                TranslationCheckpointEntity(
                    projectId = projectId,
                    status = TranslationCheckpointStatus.FAILED,
                    retryFailedOnly = false,
                    targetEntryIdsCsv = AUTONOMOUS_MODE_MARKER,
                    totalQueued = 100,
                    processedCount = latestState.overallPercent.coerceIn(0, 100),
                    succeededCount = latestState.succeededTranslations,
                    failedCount = latestState.failedTranslations,
                    needsReviewCount = latestState.needsInterventionErrors.size,
                    lastError = e.message,
                    statusMessage = "توقفت المهمة الشاملة: ${e.message}",
                    startedAtMillis = startedAt,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            Result.retry()
        }
    }

    companion object {
        const val KEY_PROJECT_ID = "project_id"
        const val KEY_RETRY_FAILED_ONLY = "retry_failed_only"
        const val KEY_TARGET_IDS_CSV = "target_ids_csv"
        const val KEY_FULL_AUTONOMOUS_MISSION = "full_autonomous_mission"
        const val AUTONOMOUS_MODE_MARKER = "__UNIFIED_AUTONOMOUS__"
        const val CHANNEL_ID = "ai_mod_translation_progress"
        const val NOTIFICATION_ID = 4101
        const val COMPLETION_NOTIFICATION_ID = 4102
    }
}
