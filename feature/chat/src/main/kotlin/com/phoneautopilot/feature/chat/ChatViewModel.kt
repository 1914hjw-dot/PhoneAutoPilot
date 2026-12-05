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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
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

    /** User text sent but not yet written to the conversation table; shown as a local bubble at once. */
    private val _pendingUserText = MutableStateFlow<String?>(null)
    val pendingUserText: StateFlow<String?> = _pendingUserText.asStateFlow()

    /** Whole seconds elapsed since the current turn started, for the "생각 중 · n초" label. */
    private val _elapsedSeconds = MutableStateFlow(0)
    val elapsedSeconds: StateFlow<Int> = _elapsedSeconds.asStateFlow()

    private var voiceJob: Job? = null

    /** The single in-flight turn. A second submission while this is active is ignored (P12-5). */
    private var turnJob: Job? = null

    fun submitText(text: String) = startTurn(text, InputMode.TEXT, speak = false)

    /** Stops the in-flight turn; cancellation reaches `:llm` and stops native inference (P12-3). */
    fun cancelTurn() {
        turnJob?.cancel()
    }

    private fun startTurn(
        text: String,
        mode: InputMode,
        speak: Boolean,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || turnJob?.isActive == true) return
        _pendingUserText.value = trimmed
        val startedAt = System.currentTimeMillis()
        val ticker =
            viewModelScope.launch {
                while (isActive) {
                    _elapsedSeconds.value = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                    delay(1_000L)
                }
            }
        turnJob =
            viewModelScope.launch {
                try {
                    val state = orchestrator.uiState.value
                    val updated =
                        if (state.turnState == TurnState.AWAITING_CONFIRMATION || state.turnState == TurnState.CLARIFYING) {
                            orchestrator.submitFollowUpReply(trimmed)
                        } else {
                            orchestrator.submitUtterance(trimmed, mode)
                        }
                    if (speak && settingsRepository.current().ttsEnabled && updated.lastAssistantText.isNotBlank()) {
                        ttsEngine.speak(updated.lastAssistantText)
                    }
                } finally {
                    ticker.cancel()
                    _elapsedSeconds.value = 0
                    if (orchestrator.uiState.value.turnState == TurnState.IDLE) {
                        _pendingUserText.value = null
                    }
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
                        startTurn(event.text, InputMode.VOICE, speak = true)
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

    fun selectClarifyOption(option: String) = startTurn(option, InputMode.TEXT, speak = false)

    fun triggerUndo() = viewModelScope.launch {
        orchestrator.triggerUndo()
    }
}
