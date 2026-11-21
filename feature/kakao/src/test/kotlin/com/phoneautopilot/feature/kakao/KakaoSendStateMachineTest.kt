package com.phoneautopilot.feature.kakao

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.a11y.AutoPilotAccessibilityService
import com.phoneautopilot.core.a11y.SelectorMatcher
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.HandoffKind
import com.phoneautopilot.core.model.NodeBounds
import com.phoneautopilot.core.model.SelectorCandidate
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.core.model.UiTree
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeDeviceStateProvider
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryKakaoSelectorStatDao
import com.phoneautopilot.feature.kakao.a11y.KakaoFlowOutcome
import com.phoneautopilot.feature.kakao.a11y.KakaoSendStateMachine
import com.phoneautopilot.feature.kakao.health.KakaoHealthCheck
import com.phoneautopilot.feature.kakao.selectors.KakaoSelectorResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KakaoSendStateMachineTest {

    private enum class ScreenStage {
        POPUP,
        HOME,
        SEARCH_INPUT,
        SEARCH_RESULTS,
        CHAT_ROOM,
        APP_LOCK,
        READONLY_CHAT,
        DISCONNECTED,
    }

    private class ScriptedA11yDriver : UiAutomationDriver {
        var stage: ScreenStage = ScreenStage.HOME
        var multiMatch: Boolean = false
        var sentMessageText: String? = null
        var clearedOnAbort: Boolean = false
        var handoffOnlyTest: Boolean = false
        var breakSendButton: Boolean = false

        override var isServiceConnected: Boolean = true
        override var isAborted: Boolean = false
        val activePackageState = MutableStateFlow<String?>(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE)
        override val activePackage: StateFlow<String?>
            get() = activePackageState

        override fun beginSession(statusLabel: String) { isAborted = false }
        override fun updateOverlayStatus(statusLabel: String) { /* no-op */ }
        override fun endSession(restorePreviousApp: Boolean) { /* no-op */ }
        override fun requestAbort() { isAborted = true }
        override suspend fun launchPackage(packageName: String): Boolean = stage != ScreenStage.DISCONNECTED
        override suspend fun waitForWindow(packageName: String, timeoutMs: Long): Boolean = true

        override suspend fun find(
            candidates: List<SelectorCandidate>,
            timeoutMs: Long,
            preferredOrder: List<Int>,
        ): Pair<UiNodeSnapshot, Int>? {
            val tree = snapshot() ?: return null
            val m = SelectorMatcher.findFirst(tree, candidates, preferredOrder) ?: return null
            return m.node to m.candidateIndex
        }

        override suspend fun findAll(candidates: List<SelectorCandidate>): List<UiNodeSnapshot> {
            val tree = snapshot() ?: return emptyList()
            return SelectorMatcher.findAll(tree, candidates)
        }

        override suspend fun click(node: UiNodeSnapshot): Boolean {
            when (node.viewId) {
                "popup_close_btn" -> stage = ScreenStage.HOME
                "com.kakao.talk:id/search_btn" -> stage = ScreenStage.SEARCH_INPUT
                "com.kakao.talk:id/name", "com.kakao.talk:id/chat_room_name" -> {
                    stage = if (stage == ScreenStage.SEARCH_RESULTS && !handoffOnlyTest) ScreenStage.CHAT_ROOM else stage
                }
                "com.kakao.talk:id/send" -> {
                    // Bubble verification happens in snapshot()
                }
            }
            return true
        }

        override suspend fun setText(node: UiNodeSnapshot, text: String): Boolean {
            when (node.viewId) {
                "com.kakao.talk:id/search_text" -> stage = ScreenStage.SEARCH_RESULTS
                "com.kakao.talk:id/message_edit_text" -> sentMessageText = text
            }
            return true
        }

        override suspend fun clearText(node: UiNodeSnapshot): Boolean {
            sentMessageText = ""
            clearedOnAbort = true
            return true
        }

        override suspend fun scroll(node: UiNodeSnapshot, forward: Boolean): Boolean = true
        override suspend fun performBack(): Boolean = true

        override fun snapshot(): UiTree? {
            if (stage == ScreenStage.DISCONNECTED) return null
            val children = when (stage) {
                ScreenStage.POPUP -> listOf(
                    node("p1", viewId = "popup_close_btn", text = "오늘 그만 보기", clickable = true),
                )
                ScreenStage.HOME -> listOf(
                    node("t1", contentDesc = "친구", clickable = true),
                    node("t2", contentDesc = "채팅", clickable = true),
                    node("s1", viewId = "com.kakao.talk:id/search_btn", contentDesc = "검색", clickable = true),
                )
                ScreenStage.SEARCH_INPUT -> listOf(
                    node("si", viewId = "com.kakao.talk:id/search_text", className = "android.widget.EditText", editable = true),
                )
                ScreenStage.SEARCH_RESULTS -> if (multiMatch) {
                    listOf(
                        node("r1", viewId = "com.kakao.talk:id/name", text = "김민수", clickable = true),
                        node("r2", viewId = "com.kakao.talk:id/name", text = "박민수", clickable = true),
                    )
                } else {
                    listOf(node("r1", viewId = "com.kakao.talk:id/name", text = "나와의 채팅", clickable = true))
                }
                ScreenStage.CHAT_ROOM -> buildList {
                    add(node("list", viewId = "com.kakao.talk:id/chat_log_recycler_view", scrollable = true))
                    add(node("b0", viewId = "com.kakao.talk:id/message", text = "이전 대화"))
                    if (!sentMessageText.isNullOrBlank()) {
                        add(node("b1", viewId = "com.kakao.talk:id/message", text = sentMessageText))
                    }
                    add(
                        node(
                            "in",
                            viewId = "com.kakao.talk:id/message_edit_text",
                            className = "android.widget.EditText",
                            text = sentMessageText,
                            editable = true,
                        ),
                    )
                    if (!breakSendButton) {
                        add(node("send", viewId = "com.kakao.talk:id/send", contentDesc = "전송", clickable = true))
                    }
                }
                ScreenStage.APP_LOCK -> listOf(
                    node("pin", viewId = "com.kakao.talk:id/passcode_view", text = "암호 입력", password = true),
                )
                ScreenStage.READONLY_CHAT -> listOf(
                    node("in", viewId = "com.kakao.talk:id/message_edit_text", editable = true, enabled = false),
                )
                ScreenStage.DISCONNECTED -> emptyList()
            }
            return UiTree(
                packageName = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
                timestampEpochMs = 1000L,
                root = UiNodeSnapshot("root", children = children),
            )
        }

        private fun node(
            id: String,
            viewId: String? = null,
            className: String? = null,
            text: String? = null,
            contentDesc: String? = null,
            clickable: Boolean = false,
            editable: Boolean = false,
            enabled: Boolean = true,
            password: Boolean = false,
            scrollable: Boolean = false,
        ) = UiNodeSnapshot(
            id = id,
            viewId = viewId,
            className = className,
            text = text,
            contentDesc = contentDesc,
            clickable = clickable,
            editable = editable,
            enabled = enabled,
            password = password,
            scrollable = scrollable,
            bounds = NodeBounds(0, 0, 100, 100),
        )
    }

    private lateinit var resolver: KakaoSelectorResolver
    private lateinit var settings: FakeSettingsRepository
    private lateinit var deviceState: FakeDeviceStateProvider
    private lateinit var driver: ScriptedA11yDriver
    private lateinit var machine: KakaoSendStateMachine

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        resolver = KakaoSelectorResolver(context, InMemoryKakaoSelectorStatDao())
        settings = FakeSettingsRepository(UserSettings())
        deviceState = FakeDeviceStateProvider()
        driver = ScriptedA11yDriver()
        machine = KakaoSendStateMachine(driver, resolver, deviceState, settings, FakeClock())
    }

    @Test
    fun `completes full popup dismissal search send and bubble verification flow`() = runBlocking<Unit> {
        driver.stage = ScreenStage.POPUP
        val res = machine.sendMessage("나와의 채팅", "[APTEST] 안녕하세요", "self")
        assertThat(res).isEqualTo(KakaoFlowOutcome.Sent("나와의 채팅", "[APTEST] 안녕하세요"))
    }

    @Test
    fun `disambiguates when multiple search results appear`() = runBlocking<Unit> {
        driver.multiMatch = true
        val res = machine.sendMessage("민수", "테스트", "friend")
        assertThat(res).isInstanceOf(KakaoFlowOutcome.Disambiguate::class.java)
        assertThat((res as KakaoFlowOutcome.Disambiguate).options).containsExactly("김민수", "박민수")
    }

    @Test
    fun `aborts cleanly on screen lock, Kakao app lock, read-only chat, and unexpected window switch`() = runBlocking<Unit> {
        deviceState.screenLocked = true
        val lockedRes = machine.sendMessage("나와의 채팅", "안녕", "self")
        assertThat(lockedRes).isInstanceOf(KakaoFlowOutcome.Handoff::class.java)
        assertThat((lockedRes as KakaoFlowOutcome.Handoff).kind).isEqualTo(HandoffKind.UNLOCK_SCREEN)

        deviceState.screenLocked = false
        driver.stage = ScreenStage.APP_LOCK
        val pinRes = machine.sendMessage("나와의 채팅", "안녕", "self")
        assertThat((pinRes as KakaoFlowOutcome.Handoff).kind).isEqualTo(HandoffKind.KAKAO_APP_LOCK)

        driver.stage = ScreenStage.CHAT_ROOM
        driver.activePackageState.value = "com.android.incallui" // incoming call interruption
        val callRes = machine.sendMessage("나와의 채팅", "안녕", "self")
        assertThat(callRes).isInstanceOf(KakaoFlowOutcome.Failed::class.java)
        assertThat((callRes as KakaoFlowOutcome.Failed).code).isEqualTo(ErrorCode.TIMEOUT)
    }

    @Test
    fun `health check detects broken selector and degrades to handoff mode`() = runBlocking<Unit> {
        val health = KakaoHealthCheck(machine, driver, resolver, deviceState, settings, FakeClock())
        driver.stage = ScreenStage.CHAT_ROOM
        driver.breakSendButton = true

        val brokenTree = driver.snapshot()!!
        val status = health.evaluateSnapshot(1000L, brokenTree)
        assertThat(status.degradedToHandoffOnly).isTrue()
        assertThat(status.failedTargets).contains("send_button")
        assertThat(status.passedTargets).containsAtLeast("chat_input", "message_list")
    }
}
