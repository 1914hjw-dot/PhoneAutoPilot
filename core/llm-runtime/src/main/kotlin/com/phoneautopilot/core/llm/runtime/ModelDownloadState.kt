package com.phoneautopilot.core.llm.runtime

import com.phoneautopilot.core.database.entity.ModelInfoEntity

/**
 * User-visible lifecycle state for an on-device catalog model.
 */
enum class ModelInstallStatus(val labelKo: String) {
    NOT_INSTALLED("미설치"),
    DOWNLOADING("다운로드 중"),
    VERIFYING("무결성 검증 중"),
    INSTALLED("설치 완료"),
    FAILED("실패"),
}

/**
 * UI-ready snapshot combining DB registration, WorkManager download progress, and partial file state.
 */
data class ModelDownloadSnapshot(
    val modelId: String,
    val status: ModelInstallStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val errorMessage: String? = null,
    val hasPartialFile: Boolean = false,
    val installedEntity: ModelInfoEntity? = null,
)

/**
 * Pre-flight result returned immediately when requesting an in-app model download.
 */
sealed interface ModelDownloadStartResult {
    data object Started : ModelDownloadStartResult

    data object AlreadyInstalled : ModelDownloadStartResult

    data class InsufficientStorage(val requiredMb: Long, val availableMb: Long) : ModelDownloadStartResult

    data object InvalidModel : ModelDownloadStartResult
}
