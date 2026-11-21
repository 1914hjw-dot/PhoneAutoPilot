package com.phoneautopilot.feature.overlay

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.agent.AgentOrchestrator
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.voice.AsrEngine
import com.phoneautopilot.core.voice.AsrEvent
import com.phoneautopilot.core.voice.TtsEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AssistantOverlayViewModel @Inject constructor(
    private val orchestrator: AgentOrchestrator,
    private val asrEngine: AsrEngine,
    private val ttsEngine: TtsEngine,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val agentState = orchestrator.uiState

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private var voiceJob: Job? = null

    fun startListening() {
        voiceJob?.cancel()
        _isListening.value = true
        _partialText.value = ""
        voiceJob = viewModelScope.launch {
            asrEngine.listen().collect { ev ->
                when (ev) {
                    is AsrEvent.RmsChanged -> _rmsLevel.value = ev.rmsDb
                    is AsrEvent.Partial -> _partialText.value = ev.text
                    is AsrEvent.Final -> {
                        _isListening.value = false
                        _partialText.value = ev.text
                        handleSpokenOrTyped(ev.text, InputMode.VOICE)
                    }
                    is AsrEvent.Error, AsrEvent.SilenceTimeout -> _isListening.value = false
                    else -> Unit
                }
            }
            _isListening.value = false
        }
    }

    fun submitText(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch { handleSpokenOrTyped(text, InputMode.TEXT) }
    }

    private suspend fun handleSpokenOrTyped(text: String, mode: InputMode) {
        val current = orchestrator.uiState.value
        val res = if (current.turnState == TurnState.AWAITING_CONFIRMATION || current.turnState == TurnState.CLARIFYING) {
            orchestrator.submitFollowUpReply(text)
        } else {
            orchestrator.submitUtterance(text, mode)
        }
        if (settingsRepository.current().ttsEnabled && res.lastAssistantText.isNotBlank()) {
            ttsEngine.speak(res.lastAssistantText)
        }
    }

    fun confirm(edits: Map<String, String>) = viewModelScope.launch {
        val res = orchestrator.confirmPending(edits)
        if (settingsRepository.current().ttsEnabled && res.lastAssistantText.isNotBlank()) {
            ttsEngine.speak(res.lastAssistantText)
        }
    }

    fun cancel() = viewModelScope.launch { orchestrator.cancelPending() }

    fun stopAll() {
        voiceJob?.cancel()
        ttsEngine.stop()
        _isListening.value = false
    }
}
