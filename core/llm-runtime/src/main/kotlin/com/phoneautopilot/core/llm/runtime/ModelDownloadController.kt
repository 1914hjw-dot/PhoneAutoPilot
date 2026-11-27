package com.phoneautopilot.core.llm.runtime

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.phoneautopilot.core.common.DispatcherProvider
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates user-initiated cancellation markers across ViewModels and [ModelDownloadWorker].
 */
@Singleton
class ModelDownloadCancelTracker @Inject constructor() {
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    fun markUserCancel(modelId: String) {
        cancelledIds.add(modelId)
    }

    fun clearUserCancel(modelId: String) {
        cancelledIds.remove(modelId)
    }

    fun isUserCancelled(modelId: String): Boolean = cancelledIds.contains(modelId)

    fun consumeUserCancel(modelId: String): Boolean = cancelledIds.remove(modelId)
}

/**
 * UI-facing orchestrator for one-click in-app model downloads, cancellation, and deletion.
 */
interface ModelDownloadController {
    fun observeDownloads(): Flow<Map<String, ModelDownloadSnapshot>>

    suspend fun startDownload(modelId: String): ModelDownloadStartResult

    suspend fun cancelDownload(modelId: String)

    suspend fun deleteModel(modelId: String)
}

/**
 * Production [ModelDownloadController] backed by WorkManager + [ModelManager].
 */
@Singleton
class WorkManagerModelDownloadController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelManager: ModelManager,
    private val cancelTracker: ModelDownloadCancelTracker,
    private val dispatchers: DispatcherProvider,
) : ModelDownloadController {

    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    override fun observeDownloads(): Flow<Map<String, ModelDownloadSnapshot>> =
        combine(
            modelManager.observeModels(),
            workManager.getWorkInfosByTagFlow(ModelDownloadWorker.WORK_TAG),
        ) { registeredModels, workInfos ->
            buildSnapshotMap(registeredModels, workInfos)
        }.flowOn(dispatchers.io)

    override suspend fun startDownload(modelId: String): ModelDownloadStartResult =
        withContext(dispatchers.io) {
            val spec = KnownModelCatalog.findById(modelId) ?: return@withContext ModelDownloadStartResult.InvalidModel
            if (isAlreadyInstalledAndValid(spec)) {
                return@withContext ModelDownloadStartResult.AlreadyInstalled
            }

            val partFile = modelManager.partialFileFor(spec)
            val existingPartial = if (partFile.exists() && partFile.length() <= spec.expectedSizeBytes) partFile.length() else 0L
            val requiredBytes = (spec.expectedSizeBytes - existingPartial).coerceAtLeast(0L) + ModelDownloadEngine.SAFETY_HEADROOM_BYTES
            val availableBytes = modelManager.getAvailableStorageBytes()
            if (availableBytes < requiredBytes) {
                return@withContext ModelDownloadStartResult.InsufficientStorage(
                    requiredMb = (requiredBytes / ModelDownloadEngine.BYTES_PER_MIB).coerceAtLeast(1L),
                    availableMb = (availableBytes / ModelDownloadEngine.BYTES_PER_MIB).coerceAtLeast(0L),
                )
            }

            cancelTracker.clearUserCancel(modelId)
            val request =
                OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                    .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to spec.id))
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    )
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_SECONDS, TimeUnit.SECONDS)
                    .addTag(ModelDownloadWorker.WORK_TAG)
                    .addTag(ModelDownloadWorker.modelTag(spec.id))
                    .build()

            workManager.enqueueUniqueWork(
                ModelDownloadWorker.uniqueWorkName(spec.id),
                ExistingWorkPolicy.KEEP,
                request,
            )
            ModelDownloadStartResult.Started
        }

    override suspend fun cancelDownload(modelId: String) =
        withContext(dispatchers.io) {
            cancelTracker.markUserCancel(modelId)
            workManager.cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(modelId))
            KnownModelCatalog.findById(modelId)?.let { spec ->
                modelManager.partialFileFor(spec).delete()
            }
            workManager.pruneWork()
            Unit
        }

    override suspend fun deleteModel(modelId: String) =
        withContext(dispatchers.io) {
            cancelTracker.markUserCancel(modelId)
            workManager.cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(modelId))
            modelManager.deleteModel(modelId)
            workManager.pruneWork()
            Unit
        }

    private suspend fun isAlreadyInstalledAndValid(spec: KnownModelSpec): Boolean {
        val target = modelManager.targetFileFor(spec)
        if (!target.isFile || target.length() != spec.expectedSizeBytes) return false
        val registered = modelManager.getRegisteredModel(spec.id)
        if (registered != null && registered.sha256.equals(spec.sha256, ignoreCase = true)) {
            return true
        }
        val sha = modelManager.computeSha256WithCancel(target)
        if (sha.equals(spec.sha256, ignoreCase = true)) {
            modelManager.registerDownloadedModel(spec, target, sha)
            return true
        }
        return false
    }

    private fun buildSnapshotMap(
        registeredModels: List<ModelInfoEntity>,
        workInfos: List<WorkInfo>,
    ): Map<String, ModelDownloadSnapshot> =
        KnownModelCatalog.models.associate { spec ->
            val entity = registeredModels.firstOrNull { it.id == spec.id }?.takeIf { File(it.localPath).exists() }
            val workInfo = selectWorkInfoForModel(workInfos, spec.id)
            spec.id to toSnapshot(spec, entity, workInfo)
        }

    private fun selectWorkInfoForModel(
        workInfos: List<WorkInfo>,
        modelId: String,
    ): WorkInfo? {
        val matching = workInfos.filter { ModelDownloadWorker.modelTag(modelId) in it.tags }
        return matching.firstOrNull { !it.state.isFinished } ?: matching.lastOrNull()
    }

    private fun toSnapshot(
        spec: KnownModelSpec,
        entity: ModelInfoEntity?,
        workInfo: WorkInfo?,
    ): ModelDownloadSnapshot {
        if (entity != null) {
            return ModelDownloadSnapshot(
                modelId = spec.id,
                status = ModelInstallStatus.INSTALLED,
                downloadedBytes = entity.sizeBytes,
                totalBytes = entity.sizeBytes,
                progressPercent = 100,
                installedEntity = entity,
            )
        }
        val partFile = modelManager.partialFileFor(spec)
        val partBytes = if (partFile.exists()) partFile.length().coerceAtMost(spec.expectedSizeBytes) else 0L
        val hasPartial = partBytes > 0L

        if (workInfo == null || workInfo.state == WorkInfo.State.CANCELLED || workInfo.state == WorkInfo.State.SUCCEEDED) {
            return ModelDownloadSnapshot(
                modelId = spec.id,
                status = ModelInstallStatus.NOT_INSTALLED,
                downloadedBytes = partBytes,
                totalBytes = spec.expectedSizeBytes,
                progressPercent = ModelDownloadEngine.computePercent(partBytes, spec.expectedSizeBytes),
                hasPartialFile = hasPartial,
            )
        }
        if (workInfo.state == WorkInfo.State.FAILED) {
            return ModelDownloadSnapshot(
                modelId = spec.id,
                status = ModelInstallStatus.FAILED,
                downloadedBytes = partBytes,
                totalBytes = spec.expectedSizeBytes,
                progressPercent = ModelDownloadEngine.computePercent(partBytes, spec.expectedSizeBytes),
                errorMessage = workInfo.outputData.getString(ModelDownloadWorker.KEY_ERROR_MESSAGE)
                    ?: "다운로드에 실패했어요. 다시 시도해 주세요.",
                hasPartialFile = hasPartial,
            )
        }
        val phase = workInfo.progress.getString(ModelDownloadWorker.KEY_PHASE)
        val status = if (phase == ModelDownloadWorker.PHASE_VERIFYING) {
            ModelInstallStatus.VERIFYING
        } else {
            ModelInstallStatus.DOWNLOADING
        }
        val reportedDownloaded = workInfo.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, -1L)
        val downloaded = if (reportedDownloaded >= 0L) reportedDownloaded else partBytes
        val total = workInfo.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, spec.expectedSizeBytes)
            .coerceAtLeast(spec.expectedSizeBytes)
        val pct = workInfo.progress.getInt(
            ModelDownloadWorker.KEY_PROGRESS_PCT,
            ModelDownloadEngine.computePercent(downloaded, total),
        )
        return ModelDownloadSnapshot(
            modelId = spec.id,
            status = status,
            downloadedBytes = downloaded,
            totalBytes = total,
            progressPercent = pct.coerceIn(0, 100),
            hasPartialFile = hasPartial,
        )
    }

    private companion object {
        const val BACKOFF_DELAY_SECONDS = 15L
    }
}
