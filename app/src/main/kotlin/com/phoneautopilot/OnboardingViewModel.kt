package com.phoneautopilot

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.ModelDownloadController
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelDownloadStartResult
import com.phoneautopilot.core.llm.runtime.ModelImportProgress
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.llm.runtime.ModelManager
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * State & actions for the 9-step PhoneAutoPilot onboarding wizard (P9-2).
 */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val modelManager: ModelManager,
    private val modelDownloadController: ModelDownloadController,
    private val clock: AppClock,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UserSettings(),
    )

    val models: StateFlow<List<ModelInfoEntity>> = modelManager.observeModels().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList(),
    )

    val downloadStates: StateFlow<Map<String, ModelDownloadSnapshot>> =
        modelDownloadController.observeDownloads().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = KnownModelCatalog.models.associate { spec ->
                spec.id to ModelDownloadSnapshot(
                    modelId = spec.id,
                    status = ModelInstallStatus.NOT_INSTALLED,
                    totalBytes = spec.expectedSizeBytes,
                )
            },
        )

    private val downloadMessageState = MutableStateFlow<String?>(null)
    val downloadMessage: StateFlow<String?> = downloadMessageState.asStateFlow()

    private val importProgressState = MutableStateFlow<ModelImportProgress?>(null)
    val importProgress: StateFlow<ModelImportProgress?> = importProgressState.asStateFlow()

    fun setR1PolicyMode(mode: R1PolicyMode) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(r1PolicyMode = mode) }
        }
    }

    fun setRetentionTtl(ttl: RetentionTtl) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(retentionTtl = ttl) }
        }
    }

    fun acceptKakaoRiskConsent(accepted: Boolean) {
        val now = clock.nowMillis()
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(
                    kakaoRiskConsentAccepted = accepted,
                    kakaoRiskConsentTimestampMs = if (accepted) now else 0L,
                )
            }
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(wakeWordEnabled = enabled) }
        }
    }

    fun startModelDownload(modelId: String) {
        viewModelScope.launch {
            downloadMessageState.value = when (val result = modelDownloadController.startDownload(modelId)) {
                ModelDownloadStartResult.Started -> {
                    settingsRepository.update { it.copy(selectedModelId = modelId) }
                    "모델 자동 다운로드를 시작했어요. '다음'을 눌러 설정을 계속 진행해도 백그라운드에서 완료돼요."
                }
                ModelDownloadStartResult.AlreadyInstalled -> {
                    settingsRepository.update { it.copy(selectedModelId = modelId) }
                    "이미 검증된 모델이 설치되어 있어요."
                }
                is ModelDownloadStartResult.InsufficientStorage ->
                    "저장 공간이 부족해요. 최소 ${result.requiredMb}MB 여유 공간이 필요해요. (현재 ${result.availableMb}MB)"
                ModelDownloadStartResult.InvalidModel ->
                    "지원하지 않는 모델입니다."
            }
        }
    }

    fun cancelModelDownload(modelId: String) {
        viewModelScope.launch {
            modelDownloadController.cancelDownload(modelId)
            downloadMessageState.value = "다운로드를 취소했어요."
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            modelDownloadController.deleteModel(modelId)
            downloadMessageState.value = "설치된 모델을 삭제했어요."
        }
    }

    fun scanModels() {
        viewModelScope.launch {
            modelManager.scanLocalModels()
        }
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch {
            modelManager.importFromUri(uri).collect { progress ->
                importProgressState.value = progress
            }
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            val now = clock.nowMillis()
            settingsRepository.update { current ->
                val consentTs =
                    if (current.kakaoRiskConsentTimestampMs == 0L) now else current.kakaoRiskConsentTimestampMs
                current.copy(
                    onboardingCompleted = true,
                    kakaoRiskConsentAccepted = true,
                    kakaoRiskConsentTimestampMs = consentTs,
                )
            }
        }
    }
}
