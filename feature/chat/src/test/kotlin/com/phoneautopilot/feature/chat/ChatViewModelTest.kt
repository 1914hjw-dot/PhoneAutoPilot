package com.phoneautopilot.feature.chat

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.agent.AgentOrchestrator
import com.phoneautopilot.core.agent.AgentUiState
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryConversationTurnDao
import com.phoneautopilot.core.voice.AsrEngine
import com.phoneautopilot.core.voice.AsrEvent
import com.phoneautopilot.core.voice.TtsEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `submitText routes IDLE and follow-up turns and voice final triggers TTS`() {
        val uiStateFlow = MutableStateFlow(AgentUiState(turnState = TurnState.IDLE))
        val orchestrator = mockk<AgentOrchestrator>(relaxed = true) {
            every { uiState } returns uiStateFlow
            coEvery { submitUtterance(any(), any()) } returns AgentUiState(
                turnState = TurnState.IDLE,
                lastAssistantText = "타이머를 설정했어요.",
            )
            coEvery { submitFollowUpReply(any()) } returns AgentUiState(turnState = TurnState.IDLE)
        }
        val asr = mockk<AsrEngine> {
            every { listen(any()) } returns flowOf(AsrEvent.Partial("5분"), AsrEvent.Final("5분 타이머"))
        }
        val tts = mockk<TtsEngine>(relaxed = true)
        val vm = ChatViewModel(
            orchestrator = orchestrator,
            conversationTurnDao = InMemoryConversationTurnDao(),
            asrEngine = asr,
            ttsEngine = tts,
            settingsRepository = FakeSettingsRepository(UserSettings(ttsEnabled = true)),
        )

        vm.submitText("오늘 일정")
        coVerify(exactly = 1) { orchestrator.submitUtterance("오늘 일정", InputMode.TEXT) }

        uiStateFlow.value = AgentUiState(turnState = TurnState.AWAITING_CONFIRMATION)
        vm.submitText("응 보내줘")
        coVerify(exactly = 1) { orchestrator.submitFollowUpReply("응 보내줘") }

        vm.confirmPending(mapOf("message" to "수정"))
        vm.cancelPending()
        vm.triggerUndo()
        coVerify {
            orchestrator.confirmPending(mapOf("message" to "수정"))
            orchestrator.cancelPending()
            orchestrator.triggerUndo()
        }

        uiStateFlow.value = AgentUiState(turnState = TurnState.IDLE)
        vm.startVoiceInput()
        assertThat(vm.isListening.value).isFalse()
        coVerify(exactly = 1) { orchestrator.submitUtterance("5분 타이머", InputMode.VOICE) }
        verify(exactly = 1) { tts.speak("타이머를 설정했어요.") }
    }

    @Test
    fun `duplicate submission during an active turn is ignored and cancel returns to idle`() {
        val uiStateFlow = MutableStateFlow(AgentUiState(turnState = TurnState.IDLE))
        val orchestrator = mockk<AgentOrchestrator>(relaxed = true) {
            every { uiState } returns uiStateFlow
            coEvery { submitUtterance(any(), any()) } coAnswers {
                delay(5_000L)
                AgentUiState(turnState = TurnState.IDLE, lastAssistantText = "끝났어요")
            }
        }
        val vm = ChatViewModel(
            orchestrator = orchestrator,
            conversationTurnDao = InMemoryConversationTurnDao(),
            asrEngine = mockk<AsrEngine>(relaxed = true),
            ttsEngine = mockk<TtsEngine>(relaxed = true),
            settingsRepository = FakeSettingsRepository(UserSettings(ttsEnabled = false)),
        )

        vm.submitText("첫 번째 명령")
        vm.submitText("두 번째 명령")

        assertThat(vm.pendingUserText.value).isEqualTo("첫 번째 명령")
        coVerify(exactly = 1) { orchestrator.submitUtterance(any(), any()) }

        vm.cancelTurn()
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(vm.pendingUserText.value).isNull()
        assertThat(vm.elapsedSeconds.value).isEqualTo(0)
    }
}
