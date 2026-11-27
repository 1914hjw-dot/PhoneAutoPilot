package com.phoneautopilot.core.llm.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Foreground WorkManager worker executing resilient background `.litertlm` downloads.
 * Survives screen-off and transient network drops with HTTP Range resume and SHA-256 validation.
 */
@HiltWorker
class ModelDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val downloadEngine: ModelDownloadEngine,
    private val cancelTracker: ModelDownloadCancelTracker,
    private val modelManager: ModelManager,
) : CoroutineWorker(appContext, params) {

    private var lastNotificationUpdateMs = 0L
    private var lastNotificationPct = -1

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val modelId = inputData.getString(KEY_MODEL_ID) ?: KnownModelCatalog.DEFAULT_MODEL_ID
        val spec = KnownModelCatalog.findById(modelId) ?: KnownModelCatalog.defaultModel
        return createForegroundInfo(spec, progressPct = 0, indeterminate = true, subtitle = "다운로드 준비 중...")
    }

    override suspend fun doWork(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID)
        val spec = modelId?.let { KnownModelCatalog.findById(it) }
            ?: return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "알 수 없는 모델 ID입니다."))

        ensureChannel()
        trySetForeground(createForegroundInfo(spec, progressPct = 0, indeterminate = true, subtitle = "다운로드 준비 중..."))

        return try {
            val outcome =
                downloadEngine.download(
                    spec = spec,
                    isCancelled = { isStopped || cancelTracker.isUserCancelled(spec.id) },
                    onProgress = { downloaded, total, pct -> reportProgress(spec, downloaded, total, pct) },
                    onVerifying = { reportVerifying(spec) },
                )
            mapOutcomeToWorkResult(spec, outcome)
        } catch (ce: CancellationException) {
            if (cancelTracker.consumeUserCancel(spec.id)) {
                modelManager.partialFileFor(spec).delete()
            }
            throw ce
        }
    }

    private suspend fun reportProgress(
        spec: KnownModelSpec,
        downloaded: Long,
        total: Long,
        pct: Int,
    ) {
        setProgress(
            workDataOf(
                KEY_MODEL_ID to spec.id,
                KEY_PHASE to PHASE_DOWNLOADING,
                KEY_DOWNLOADED_BYTES to downloaded,
                KEY_TOTAL_BYTES to total,
                KEY_PROGRESS_PCT to pct,
            ),
        )
        val now = SystemClock.elapsedRealtime()
        if (pct - lastNotificationPct >= NOTIFY_STEP_PCT || now - lastNotificationUpdateMs >= NOTIFY_INTERVAL_MS) {
            lastNotificationPct = pct
            lastNotificationUpdateMs = now
            val downloadedMb = downloaded / ModelDownloadEngine.BYTES_PER_MIB
            val totalMb = total / ModelDownloadEngine.BYTES_PER_MIB
            trySetForeground(
                createForegroundInfo(
                    spec = spec,
                    progressPct = pct,
                    indeterminate = false,
                    subtitle = "$pct% (${downloadedMb}MB / ${totalMb}MB)",
                ),
            )
        }
    }

    private suspend fun reportVerifying(spec: KnownModelSpec) {
        setProgress(
            workDataOf(
                KEY_MODEL_ID to spec.id,
                KEY_PHASE to PHASE_VERIFYING,
                KEY_DOWNLOADED_BYTES to spec.expectedSizeBytes,
                KEY_TOTAL_BYTES to spec.expectedSizeBytes,
                KEY_PROGRESS_PCT to 100,
            ),
        )
        trySetForeground(
            createForegroundInfo(
                spec = spec,
                progressPct = 100,
                indeterminate = true,
                subtitle = "SHA-256 무결성 검증 중...",
            ),
        )
    }

    private fun mapOutcomeToWorkResult(
        spec: KnownModelSpec,
        outcome: ModelDownloadOutcome,
    ): Result =
        when (outcome) {
            is ModelDownloadOutcome.Completed,
            is ModelDownloadOutcome.AlreadyInstalled,
            -> Result.success(workDataOf(KEY_MODEL_ID to spec.id, KEY_PHASE to PHASE_INSTALLED))

            is ModelDownloadOutcome.RetryableFailure ->
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_MODEL_ID to spec.id, KEY_ERROR_MESSAGE to outcome.message))
                }

            is ModelDownloadOutcome.Failed ->
                Result.failure(workDataOf(KEY_MODEL_ID to spec.id, KEY_ERROR_MESSAGE to outcome.message))
        }

    private suspend fun trySetForeground(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ise: IllegalStateException) {
            Timber.d(ise, "Skipping foreground promotion in headless or restricted context")
        }
    }

    private fun ensureChannel() {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "온디바이스 AI 모델 다운로드",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Gemma 4 온디바이스 모델 다운로드 진행 상태를 표시합니다."
                setShowBadge(false)
            }
        manager.createNotificationChannel(channel)
    }

    private fun createForegroundInfo(
        spec: KnownModelSpec,
        progressPct: Int,
        indeterminate: Boolean,
        subtitle: String,
    ): ForegroundInfo {
        val notification: Notification =
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("${spec.displayName} 다운로드")
                .setContentText(subtitle)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, progressPct.coerceIn(0, 100), indeterminate)
                .build()
        return ForegroundInfo(
            notificationIdFor(spec.id),
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        const val WORK_TAG = "autopilot_model_download"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_PHASE = "phase"
        const val KEY_DOWNLOADED_BYTES = "downloaded_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_PROGRESS_PCT = "progress_pct"
        const val KEY_ERROR_MESSAGE = "error_message"

        const val PHASE_DOWNLOADING = "DOWNLOADING"
        const val PHASE_VERIFYING = "VERIFYING"
        const val PHASE_INSTALLED = "INSTALLED"

        private const val CHANNEL_ID = "autopilot_model_downloads"
        private const val BASE_NOTIFICATION_ID = 4100
        private const val MAX_RETRY_ATTEMPTS = 5
        private const val NOTIFY_STEP_PCT = 2
        private const val NOTIFY_INTERVAL_MS = 750L

        fun uniqueWorkName(modelId: String): String = "model_download_$modelId"

        fun modelTag(modelId: String): String = "model_tag_$modelId"

        private fun notificationIdFor(modelId: String): Int =
            BASE_NOTIFICATION_ID + (modelId.hashCode() and 0x0FFF)
    }
}
