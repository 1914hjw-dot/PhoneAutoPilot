package com.phoneautopilot.core.llm.runtime

import com.phoneautopilot.core.database.entity.ModelInfoEntity
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of executing one resumable download + integrity verification pass for a model.
 */
sealed interface ModelDownloadOutcome {
    data class Completed(val entity: ModelInfoEntity) : ModelDownloadOutcome

    data class AlreadyInstalled(val entity: ModelInfoEntity) : ModelDownloadOutcome

    data class RetryableFailure(val message: String) : ModelDownloadOutcome

    data class Failed(val message: String) : ModelDownloadOutcome
}

/**
 * Resumable multi-GB `.litertlm` downloader with StatFs headroom verification and SHA-256 checks.
 */
@Singleton
class ModelDownloadEngine internal constructor(
    private val modelManager: ModelManager,
    private val transport: ModelDownloadTransport,
    private val availableBytesProvider: (File) -> Long,
) {
    @Inject
    constructor(
        modelManager: ModelManager,
        transport: ModelDownloadTransport,
    ) : this(modelManager, transport, { modelManager.getAvailableStorageBytes() })

    suspend fun download(
        spec: KnownModelSpec,
        isCancelled: () -> Boolean,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit,
        onVerifying: suspend () -> Unit,
    ): ModelDownloadOutcome {
        val targetFile = modelManager.targetFileFor(spec)
        checkAlreadyInstalled(spec, targetFile, isCancelled)?.let { installed ->
            return ModelDownloadOutcome.AlreadyInstalled(installed)
        }

        val partFile = preparePartFile(spec)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        checkStorageSpace(spec, existingBytes)?.let { return it }

        if (existingBytes < spec.expectedSizeBytes) {
            val streamOutcome = streamWithResume(spec, partFile, existingBytes, isCancelled, onProgress)
            if (streamOutcome != null) return streamOutcome
        }
        return verifyAndCommit(spec, partFile, targetFile, isCancelled, onVerifying)
    }

    private suspend fun checkAlreadyInstalled(
        spec: KnownModelSpec,
        targetFile: File,
        isCancelled: () -> Boolean,
    ): ModelInfoEntity? {
        if (!targetFile.isFile || targetFile.length() != spec.expectedSizeBytes) return null
        val existing = modelManager.getRegisteredModel(spec.id)
        if (existing != null && isRegisteredMatch(existing, targetFile, spec)) {
            return existing
        }
        val actualSha = modelManager.computeSha256WithCancel(targetFile, isCancelled)
        if (actualSha.equals(spec.sha256, ignoreCase = true)) {
            return modelManager.registerDownloadedModel(spec, targetFile, actualSha)
        }
        targetFile.delete()
        return null
    }

    private fun isRegisteredMatch(
        existing: ModelInfoEntity,
        targetFile: File,
        spec: KnownModelSpec,
    ): Boolean {
        val pathAndSizeMatch = existing.localPath == targetFile.absolutePath &&
            existing.sizeBytes == spec.expectedSizeBytes
        return pathAndSizeMatch && existing.sha256.equals(spec.sha256, ignoreCase = true)
    }

    private fun preparePartFile(spec: KnownModelSpec): File {
        val partFile = modelManager.partialFileFor(spec)
        if (partFile.exists() && partFile.length() > spec.expectedSizeBytes) {
            partFile.delete()
        }
        return partFile
    }

    private fun checkStorageSpace(
        spec: KnownModelSpec,
        existingBytes: Long,
    ): ModelDownloadOutcome.Failed? {
        val remaining = (spec.expectedSizeBytes - existingBytes).coerceAtLeast(0L)
        val requiredBytes = remaining + SAFETY_HEADROOM_BYTES
        val availableBytes = availableBytesProvider(modelManager.modelsDirectory)
        if (availableBytes < requiredBytes) {
            val requiredMb = (requiredBytes / BYTES_PER_MIB).coerceAtLeast(1L)
            val availableMb = (availableBytes / BYTES_PER_MIB).coerceAtLeast(0L)
            return ModelDownloadOutcome.Failed(
                "저장 공간이 부족해요. 최소 ${requiredMb}MB 여유 공간이 필요해요. (현재 ${availableMb}MB)",
            )
        }
        return null
    }

    private suspend fun streamWithResume(
        spec: KnownModelSpec,
        partFile: File,
        initialBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long, Int) -> Unit,
    ): ModelDownloadOutcome? {
        return try {
            val response = openWith416Recovery(spec.downloadUrl, initialBytes, partFile)
            response.use { resp ->
                val isResume = initialBytes > 0L && resp.statusCode == HTTP_PARTIAL
                if (!isResume && initialBytes > 0L) {
                    partFile.delete()
                    checkStorageSpace(spec, 0L)?.let { return it }
                }
                val startOffset = if (isResume) initialBytes else 0L
                val totalBytes = resolveTotalBytes(spec, resp, startOffset)
                copyStream(resp, partFile, isResume, startOffset, totalBytes, isCancelled, onProgress)
            }
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            partFile.delete()
            ModelDownloadOutcome.Failed("허용되지 않은 다운로드 주소가 차단되었어요.")
        } catch (_: IOException) {
            ModelDownloadOutcome.RetryableFailure("네트워크 연결이 불안정해요. 중단된 위치부터 이어받기를 재시도해요.")
        }
    }

    private fun openWith416Recovery(
        url: String,
        initialBytes: Long,
        partFile: File,
    ): DownloadHttpResponse {
        val response = transport.openStream(url, initialBytes)
        if (response.statusCode != HTTP_RANGE_NOT_SATISFIABLE) return response
        response.close()
        partFile.delete()
        return transport.openStream(url, 0L)
    }

    private fun resolveTotalBytes(
        spec: KnownModelSpec,
        response: DownloadHttpResponse,
        startOffset: Long,
    ): Long {
        val fromHeader = response.contentRangeTotal
            ?: response.contentLength.takeIf { it > 0L }?.let { startOffset + it }
        return fromHeader?.coerceAtLeast(spec.expectedSizeBytes) ?: spec.expectedSizeBytes
    }

    private suspend fun copyStream(
        response: DownloadHttpResponse,
        partFile: File,
        append: Boolean,
        startOffset: Long,
        totalBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long, Int) -> Unit,
    ) {
        var downloaded = startOffset
        var lastPercent = computePercent(downloaded, totalBytes)
        var lastNotifyMs = 0L
        onProgress(downloaded, totalBytes, lastPercent)

        FileOutputStream(partFile, append).use { output ->
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                if (isCancelled()) throw CancellationException("Model download cancelled")
                val read = response.inputStream.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                downloaded += read
                val pct = computePercent(downloaded, totalBytes)
                val now = System.currentTimeMillis()
                if (pct > lastPercent || now - lastNotifyMs >= PROGRESS_INTERVAL_MS) {
                    lastPercent = pct
                    lastNotifyMs = now
                    onProgress(downloaded, totalBytes, pct)
                }
            }
            output.fd.sync()
        }
        onProgress(downloaded, totalBytes, computePercent(downloaded, totalBytes))
    }

    private suspend fun verifyAndCommit(
        spec: KnownModelSpec,
        partFile: File,
        targetFile: File,
        isCancelled: () -> Boolean,
        onVerifying: suspend () -> Unit,
    ): ModelDownloadOutcome {
        val actualLength = partFile.length()
        if (actualLength < spec.expectedSizeBytes) {
            return ModelDownloadOutcome.RetryableFailure("다운로드가 중간에 끊겼어요. 이어받기를 재시도해요.")
        }
        if (actualLength > spec.expectedSizeBytes) {
            partFile.delete()
            return ModelDownloadOutcome.Failed("파일 크기가 예상과 달라 임시 파일을 삭제했어요. 다시 시도해 주세요.")
        }

        onVerifying()
        val actualSha = modelManager.computeSha256WithCancel(partFile, isCancelled)
        if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
            partFile.delete()
            return ModelDownloadOutcome.Failed("파일 무결성 검사(SHA-256)에 실패했어요. 다시 다운로드해 주세요.")
        }

        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
        val entity = modelManager.registerDownloadedModel(spec, targetFile, actualSha)
        return ModelDownloadOutcome.Completed(entity)
    }

    internal companion object {
        private const val STREAM_BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val HTTP_PARTIAL = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val BYTES_PER_MIB = 1024L * 1024L
        const val SAFETY_HEADROOM_BYTES = 512L * BYTES_PER_MIB

        fun computePercent(
            downloaded: Long,
            total: Long,
        ): Int {
            if (total <= 0L) return 0
            return ((downloaded.coerceAtMost(total) * 100L) / total).toInt().coerceIn(0, 100)
        }
    }
}
