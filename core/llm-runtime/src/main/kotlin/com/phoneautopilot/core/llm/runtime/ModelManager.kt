package com.phoneautopilot.core.llm.runtime

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DispatcherProvider
import com.phoneautopilot.core.database.dao.ModelInfoDao
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.model.ModelBackend
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Progress states emitted during SAF model import.
 */
sealed interface ModelImportProgress {
    data class Copying(val bytesCopied: Long, val totalBytes: Long) : ModelImportProgress

    data object VerifyingSha256 : ModelImportProgress

    data class Completed(val model: ModelInfoEntity) : ModelImportProgress

    data class Failed(val reason: String) : ModelImportProgress
}

/**
 * Imports, scans, and verifies `.litertlm` model weights stored in app-private external storage.
 */
@Singleton
class ModelManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val modelInfoDao: ModelInfoDao,
    private val clock: AppClock,
    private val dispatchers: DispatcherProvider,
) {
    val modelsDirectory: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }

    fun targetFileFor(spec: KnownModelSpec): File = File(modelsDirectory, spec.fileName)

    fun partialFileFor(spec: KnownModelSpec): File = File(modelsDirectory, "${spec.fileName}.part")

    fun getAvailableStorageBytes(): Long = getAvailableBytes(modelsDirectory)

    fun observeModels(): Flow<List<ModelInfoEntity>> = modelInfoDao.observeAll()

    suspend fun getRegisteredModel(id: String): ModelInfoEntity? =
        withContext(dispatchers.io) { modelInfoDao.getById(id) }

    suspend fun getActiveModel(preferredId: String? = null): ModelInfoEntity? =
        withContext(dispatchers.io) {
            val byId = preferredId?.let { modelInfoDao.getById(it) }
            val target = byId ?: modelInfoDao.getLatest()
            if (target != null && File(target.localPath).exists()) target else null
        }

    /** Scans the app-private models folder for `.litertlm` files pushed via `adb push`. */
    suspend fun scanLocalModels(): List<ModelInfoEntity> =
        withContext(dispatchers.io) {
            val files =
                modelsDirectory.listFiles { file ->
                    file.isFile && file.extension.equals("litertlm", ignoreCase = true)
                }?.toList().orEmpty()

            val result = mutableListOf<ModelInfoEntity>()
            for (file in files) {
                val id = inferModelId(file.name)
                val existing = modelInfoDao.getById(id)
                val sha256 =
                    if (existing != null && existing.sizeBytes == file.length()) {
                        existing.sha256
                    } else {
                        computeSha256(file)
                    }
                val entity =
                    ModelInfoEntity(
                        id = id,
                        fileName = file.name,
                        sha256 = sha256,
                        sizeBytes = file.length(),
                        importedAtEpochMs = existing?.importedAtEpochMs ?: clock.nowMillis(),
                        backend = existing?.backend ?: ModelBackend.GPU.name,
                        benchmarkJson = existing?.benchmarkJson,
                        localPath = file.absolutePath,
                    )
                modelInfoDao.upsert(entity)
                result += entity
            }
            result
        }

    /** Imports a `.litertlm` file selected via Android SAF with space check and SHA-256 verification. */
    fun importFromUri(
        uri: Uri,
        expectedSha256: String? = null,
    ): Flow<ModelImportProgress> =
        flow {
            val meta = queryUriMeta(uri)
            val fileName = meta.first
            val declaredSize = meta.second
            if (!fileName.endsWith(".litertlm", ignoreCase = true)) {
                emit(ModelImportProgress.Failed("지원하지 않는 파일 형식입니다. .litertlm 파일을 선택해 주세요."))
                return@flow
            }

            val requiredSpace = (if (declaredSize > 0) declaredSize else DEFAULT_REQUIRED_BYTES) + SAFETY_HEADROOM_BYTES
            val availableSpace = getAvailableBytes(modelsDirectory)
            if (availableSpace < requiredSpace) {
                emit(ModelImportProgress.Failed("저장 공간이 부족해요. 최소 ${(requiredSpace / (1024 * 1024))}MB가 필요해요."))
                return@flow
            }

            val tempFile = File(modelsDirectory, "$fileName.importing")
            val targetFile = File(modelsDirectory, fileName)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var copied = 0L
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            copied += read
                            emit(ModelImportProgress.Copying(copied, declaredSize.coerceAtLeast(copied)))
                        }
                    }
                } ?: run {
                    emit(ModelImportProgress.Failed("선택한 파일을 열 수 없어요."))
                    return@flow
                }

                emit(ModelImportProgress.VerifyingSha256)
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
                    tempFile.delete()
                    emit(ModelImportProgress.Failed("파일 무결성 검사(SHA-256)에 실패했어요. 다시 내려받아 주세요."))
                    return@flow
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }

                val entity =
                    ModelInfoEntity(
                        id = inferModelId(fileName),
                        fileName = fileName,
                        sha256 = actualSha,
                        sizeBytes = targetFile.length(),
                        importedAtEpochMs = clock.nowMillis(),
                        backend = ModelBackend.GPU.name,
                        benchmarkJson = null,
                        localPath = targetFile.absolutePath,
                    )
                modelInfoDao.upsert(entity)
                emit(ModelImportProgress.Completed(entity))
            } catch (e: Exception) {
                tempFile.delete()
                emit(ModelImportProgress.Failed("모델 가져오기 실패: ${e.message ?: "알 수 없는 오류"}"))
            }
        }.flowOn(dispatchers.io)

    suspend fun registerDownloadedModel(
        spec: KnownModelSpec,
        file: File,
        sha256: String,
    ): ModelInfoEntity =
        withContext(dispatchers.io) {
            val entity =
                ModelInfoEntity(
                    id = spec.id,
                    fileName = file.name,
                    sha256 = sha256,
                    sizeBytes = file.length(),
                    importedAtEpochMs = clock.nowMillis(),
                    backend = spec.defaultBackend.name,
                    benchmarkJson = null,
                    localPath = file.absolutePath,
                )
            modelInfoDao.upsert(entity)
            entity
        }

    suspend fun deleteModel(id: String) =
        withContext(dispatchers.io) {
            val info = modelInfoDao.getById(id)
            if (info != null) {
                File(info.localPath).delete()
                modelInfoDao.deleteById(id)
            }
            KnownModelCatalog.findById(id)?.let { spec ->
                targetFileFor(spec).delete()
                partialFileFor(spec).delete()
            }
        }

    suspend fun saveBenchmark(
        modelId: String,
        benchmarkJson: String,
    ) = withContext(dispatchers.io) {
        val info = modelInfoDao.getById(modelId) ?: return@withContext
        modelInfoDao.upsert(info.copy(benchmarkJson = benchmarkJson))
    }

    fun computeSha256WithCancel(
        file: File,
        isCancelled: () -> Boolean = { false },
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                if (isCancelled()) throw CancellationException("SHA-256 verification cancelled")
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "model.litertlm"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }

    private fun getAvailableBytes(dir: File): Long {
        val stat = StatFs(dir.absolutePath)
        return stat.availableBytes
    }

    private fun computeSha256(file: File): String = computeSha256WithCancel(file)

    private fun inferModelId(fileName: String): String =
        when {
            fileName.contains("e4b", ignoreCase = true) -> "gemma-4-E4B-it"
            fileName.contains("e2b", ignoreCase = true) -> "gemma-4-E2B-it"
            else -> fileName.substringBeforeLast('.')
        }

    private companion object {
        const val COPY_BUFFER_BYTES = 1024 * 1024
        const val DEFAULT_REQUIRED_BYTES = 2_800_000_000L
        const val SAFETY_HEADROOM_BYTES = 512L * 1024L * 1024L
    }
}
