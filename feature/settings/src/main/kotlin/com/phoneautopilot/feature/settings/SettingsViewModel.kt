package com.phoneautopilot.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.database.DatabaseWiper
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.MemoryKind
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.voice.WakeWordForegroundService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for policy, privacy, voice wake-word, memory management, and audit inspection.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val auditRepository: AuditRepository,
    private val memoryRepository: MemoryRepository,
    private val conversationTurnDao: ConversationTurnDao,
    private val kakaoMessageDao: KakaoMessageDao,
    private val databaseWiper: DatabaseWiper,
    private val cleanupRunner: RetentionCleanupRunner,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UserSettings(),
    )

    val memories: StateFlow<List<MemoryFactEntity>> = memoryRepository.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList(),
    )

    val recentAudits: StateFlow<List<AuditEntryEntity>> = auditRepository.observeRecent(100).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList(),
    )

    private val statusMessageState = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = statusMessageState.asStateFlow()

    fun setR1PolicyMode(mode: R1PolicyMode) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(r1PolicyMode = mode) }
        }
    }

    fun setR2ModifyAutoWithUndo(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(r2ModifyAutoWithUndo = enabled) }
        }
    }

    fun setRetentionTtl(ttl: RetentionTtl) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(retentionTtl = ttl) }
            if (ttl == RetentionTtl.OFF) {
                cleanupRunner.runCleanup()
                statusMessageState.value = "저장 안 함으로 변경되어 기존 기록을 정리했어요."
            }
        }
    }

    fun setDeleteKakaoOnRead(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(deleteKakaoCacheImmediatelyOnRead = enabled) }
        }
    }

    fun setKakaoHandoffOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(kakaoHandoffFallbackOnly = enabled) }
        }
    }

    fun setFlagSecure(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(flagSecureEnabled = enabled) }
        }
    }

    fun setTaskCalendarMirror(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(taskCalendarMirrorEnabled = enabled) }
        }
    }

    fun setDefaultDurationMinutes(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(defaultEventDurationMinutes = minutes) }
        }
    }

    fun setDefaultReminderMinutes(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(defaultReminderMinutes = minutes) }
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(ttsEnabled = enabled) }
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && !hasRecordAudioPermission()) {
                statusMessageState.value = "호출어 '쿼츠' 대기를 켜려면 마이크 권한을 먼저 허용해 주세요."
                return@launch
            }
            settingsRepository.update { it.copy(wakeWordEnabled = enabled) }
            val intent = Intent(context, WakeWordForegroundService::class.java)
            if (enabled) {
                ContextCompat.startForegroundService(context, intent)
                statusMessageState.value = "호출어 '쿼츠' 대기 서비스를 켰어요."
            } else {
                intent.action = WakeWordForegroundService.ACTION_STOP
                runCatching { context.startService(intent) }
                statusMessageState.value = "호출어 대기 서비스를 껐어요."
            }
        }
    }

    fun addAlias(key: String, value: String) {
        if (key.isBlank() || value.isBlank()) return
        viewModelScope.launch {
            memoryRepository.remember(key = key.trim(), value = value.trim(), kind = MemoryKind.ALIAS)
            statusMessageState.value = "별칭 '${key.trim()}'을(를) 저장했어요."
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch {
            memoryRepository.deleteById(id)
        }
    }

    fun runManualCleanup() {
        viewModelScope.launch {
            val res = cleanupRunner.runCleanup()
            statusMessageState.value =
                "정리 완료: 대화 ${res.deletedTurns}건, 카톡 캐시 ${res.deletedKakaoMessages}건, 감사 로그 ${res.deletedAuditEntries}건"
        }
    }

    fun clearHistoryAndMemoriesSoft() {
        viewModelScope.launch {
            conversationTurnDao.clearAll()
            kakaoMessageDao.clearAll()
            memoryRepository.clearAll()
            auditRepository.clearAll()
            statusMessageState.value = "모든 대화 기록, 카톡 캐시, 기억, 감사 로그를 삭제했어요."
        }
    }

    fun wipeAllDataCryptographically() {
        viewModelScope.launch {
            databaseWiper.wipeAllData()
            settingsRepository.resetAll()
            statusMessageState.value = "암호화 키와 모든 로컬 데이터를 완전히 삭제했어요. 앱을 다시 시작해 주세요."
        }
    }

    fun clearStatusMessage() {
        statusMessageState.value = null
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}
