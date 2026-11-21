package com.phoneautopilot

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.runtime.ModelImportProgress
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
