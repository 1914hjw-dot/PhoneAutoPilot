package com.phoneautopilot.feature.settings

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.RetentionTtl
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Summary of rows purged during a TTL retention cleanup sweep.
 */
data class RetentionCleanupResult(
    val deletedTurns: Int,
    val deletedKakaoMessages: Int,
    val deletedAuditEntries: Int,
    val deletedExpiredUndos: Int,
)

/**
 * Shared cleanup logic shared between [TtlCleanupWorker] and manual Settings triggers.
 */
@Singleton
class RetentionCleanupRunner @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val conversationTurnDao: ConversationTurnDao,
    private val kakaoMessageDao: KakaoMessageDao,
    private val pendingUndoDao: PendingUndoDao,
    private val auditRepository: AuditRepository,
    private val clock: AppClock,
) {
    suspend fun runCleanup(): RetentionCleanupResult {
        val now = clock.nowMillis()
        val settings = settingsRepository.current()
        val cutoff = when (settings.retentionTtl) {
            RetentionTtl.OFF -> now + 1L
            RetentionTtl.HOURS_24,
            RetentionTtl.DAYS_7,
            RetentionTtl.DAYS_30,
            -> now - settings.retentionTtl.durationMs
        }

        val deletedTurns = conversationTurnDao.deleteOlderThan(cutoff)
        val deletedKakao = kakaoMessageDao.deleteOlderThan(cutoff)
        val deletedAudits = auditRepository.deleteOlderThan(cutoff)
        val deletedUndos = pendingUndoDao.deleteExpired(now)

        return RetentionCleanupResult(
            deletedTurns = deletedTurns,
            deletedKakaoMessages = deletedKakao,
            deletedAuditEntries = deletedAudits,
            deletedExpiredUndos = deletedUndos,
        )
    }
}

/**
 * Offline periodic WorkManager worker enforcing user-configured retention TTL (default 24 hours).
 * Strictly sets no network constraint.
 */
@HiltWorker
class TtlCleanupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val cleanupRunner: RetentionCleanupRunner,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result =
        runCatching {
            val outcome = cleanupRunner.runCleanup()
            Timber.i(
                "TTL cleanup removed turns=%d kakao=%d audits=%d undos=%d",
                outcome.deletedTurns,
                outcome.deletedKakaoMessages,
                outcome.deletedAuditEntries,
                outcome.deletedExpiredUndos,
            )
            Result.success()
        }.getOrElse { err ->
            Timber.w(err, "TTL cleanup worker failed")
            Result.retry()
        }

    companion object {
        const val UNIQUE_WORK_NAME = "autopilot_ttl_cleanup"

        /**
         * Schedules periodic offline retention cleanup without any network constraint.
         */
        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<TtlCleanupWorker>(1L, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
