package com.phoneautopilot.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.agent.AgentOrchestrator
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.voice.AsrEngine
import com.phoneautopilot.core.voice.AsrEvent
import com.phoneautopilot.core.voice.TtsEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val orchestrator: AgentOrchestrator,
    private val conversationTurnDao: ConversationTurnDao,
    private val asrEngine: AsrEngine,
    private val ttsEngine: TtsEngine,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val agentState = orchestrator.uiState
    val history = conversationTurnDao.observeRecent(50)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private var voiceJob: Job? = null

    fun submitText(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val state = orchestrator.uiState.value
            val updated = if (state.turnState == TurnState.AWAITING_CONFIRMATION || state.turnState == TurnState.CLARIFYING) {
                orchestrator.submitFollowUpReply(text)
            } else {
                orchestrator.submitUtterance(text, InputMode.TEXT)
            }
            if (settingsRepository.current().ttsEnabled && updated.lastAssistantText.isNotBlank() &&
                updated.turnState == TurnState.IDLE
            ) {
                // Keep text turns silent unless voice was used; voice turns auto-speak below.
            }
        }
    }

    fun startVoiceInput() {
        if (_isListening.value) {
            stopVoiceInput()
            return
        }
        voiceJob?.cancel()
        _isListening.value = true
        _partialTranscript.value = ""
        voiceJob = viewModelScope.launch {
            asrEngine.listen().collect { event ->
                when (event) {
                    is AsrEvent.Partial -> _partialTranscript.value = event.text
                    is AsrEvent.Final -> {
                        _isListening.value = false
                        _partialTranscript.value = ""
                        val res = orchestrator.submitUtterance(event.text, InputMode.VOICE)
                        if (settingsRepository.current().ttsEnabled && res.lastAssistantText.isNotBlank()) {
                            ttsEngine.speak(res.lastAssistantText)
                        }
                    }
                    is AsrEvent.Error, AsrEvent.SilenceTimeout -> {
                        _isListening.value = false
                        _partialTranscript.value = ""
                    }
                    else -> Unit
                }
            }
            _isListening.value = false
        }
    }

    fun stopVoiceInput() {
        voiceJob?.cancel()
        _isListening.value = false
        _partialTranscript.value = ""
    }

    fun confirmPending(edits: Map<String, String>) = viewModelScope.launch {
        orchestrator.confirmPending(edits)
    }

    fun cancelPending() = viewModelScope.launch {
        orchestrator.cancelPending()
    }

    fun selectClarifyOption(option: String) = viewModelScope.launch {
        orchestrator.submitFollowUpReply(option)
    }

    fun triggerUndo() = viewModelScope.launch {
        orchestrator.triggerUndo()
    }
}
