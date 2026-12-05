package com.phoneautopilot.feature.kakao.a11y

import com.phoneautopilot.core.a11y.AutoPilotAccessibilityService
import com.phoneautopilot.core.a11y.SelectorMatcher
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.HandoffKind
import com.phoneautopilot.core.model.KakaoSendState
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.feature.kakao.selectors.KakaoSelectorResolver
import kotlinx.coroutines.delay
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome returned by [KakaoSendStateMachine].
 */
sealed interface KakaoFlowOutcome {
    data class Sent(val recipient: String, val message: String) : KakaoFlowOutcome
    data class Opened(val recipient: String) : KakaoFlowOutcome
    data class ReadMessages(val room: String, val messages: List<String>) : KakaoFlowOutcome
    data class Disambiguate(val options: List<String>) : KakaoFlowOutcome
    data class Handoff(val kind: HandoffKind, val message: String) : KakaoFlowOutcome
    data class Failed(val code: ErrorCode, val message: String) : KakaoFlowOutcome
}

/**
 * Deterministic KakaoTalk accessibility state machine (§12.3) enforcing timeouts (4s/step, 20s total),
 * popup dismissal, interruption abort + input clearing, app-lock safety, and post-send verification.
 */
@Singleton
class KakaoSendStateMachine @Inject constructor(
    private val driver: UiAutomationDriver,
    private val selectorResolver: KakaoSelectorResolver,
    private val deviceStateProvider: DeviceStateProvider,
    private val settingsRepository: SettingsRepository,
    private val clock: AppClock,
) {
    /** Sends [message] to [recipient] (or falls back to Handoff on error/degraded mode). */
    suspend fun sendMessage(
        recipient: String,
        message: String,
        recipientType: String = "friend",
        chosenIndex: Int? = null,
    ): KakaoFlowOutcome {
        val flowStart = clock.nowMillis()
        val outcome = sendMessageFlow(recipient, message, recipientType, chosenIndex)
        Timber.i("kakao/outcome %s total=%dms", outcomeName(outcome), clock.nowMillis() - flowStart)
        return outcome
    }

    private suspend fun sendMessageFlow(
        recipient: String,
        message: String,
        recipientType: String,
        chosenIndex: Int?,
    ): KakaoFlowOutcome {
        val pre = precheck()
        if (pre != null) return pre
        val versionCode = deviceStateProvider.getPackageVersionCode(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) ?: 0L
        val settings = settingsRepository.current()
        val deadline = clock.nowMillis() + TOTAL_TIMEOUT_MS
        driver.beginSession("카카오톡 전송 준비 중")
        try {
            val nav = openTargetChatInternal(recipient, recipientType, chosenIndex, versionCode, deadline)
            if (nav != null) return nav

            val inputNode = findWithStats("chat_input", versionCode)
                ?: return KakaoFlowOutcome.Failed(
                    ErrorCode.KAKAO_BLOCKED_OR_READONLY,
                    ErrorCode.KAKAO_BLOCKED_OR_READONLY.userMessageKo,
                )
            if (!inputNode.enabled) {
                return KakaoFlowOutcome.Failed(
                    ErrorCode.KAKAO_BLOCKED_OR_READONLY,
                    ErrorCode.KAKAO_BLOCKED_OR_READONLY.userMessageKo,
                )
            }

            if (checkInterruptedOrExpired(deadline, inputNode)) {
                return abortedOutcome()
            }

            driver.updateOverlayStatus("메시지 입력 중")
            val setTextStart = clock.nowMillis()
            if (!driver.setText(inputNode, message)) {
                return KakaoFlowOutcome.Handoff(HandoffKind.KAKAO_MANUAL_SEND, "채팅방을 열었어요. 직접 입력 후 전송해 주세요.")
            }
            Timber.i("kakao/step set_text ms=%d", clock.nowMillis() - setTextStart)

            // Re-read input field to verify text landed accurately
            val verifiedInput = findWithStats("chat_input", versionCode)
            if (verifiedInput == null || verifiedInput.text?.contains(message) != true) {
                return KakaoFlowOutcome.Handoff(
                    HandoffKind.KAKAO_MANUAL_SEND,
                    "입력창 내용을 확인한 뒤 전송 버튼을 직접 눌러 주세요.",
                )
            }

            if (settings.kakaoHandoffFallbackOnly) {
                return KakaoFlowOutcome.Handoff(
                    HandoffKind.KAKAO_MANUAL_SEND,
                    "안전 넘기기 모드예요. 입력된 메시지를 확인하고 전송 버튼을 눌러 주세요.",
                )
            }

            if (checkInterruptedOrExpired(deadline, verifiedInput)) {
                return abortedOutcome()
            }

            driver.updateOverlayStatus("전송 버튼 누르는 중")
            val sendBtn = findWithStats("send_button", versionCode)
                ?: return KakaoFlowOutcome.Handoff(
                    HandoffKind.KAKAO_MANUAL_SEND,
                    "전송 버튼을 찾지 못해 입력된 화면으로 넘겨드렸어요.",
                )
            driver.click(sendBtn)

            delay(300L)
            val verifyStart = clock.nowMillis()
            if (verifyLastBubbleContains(message)) {
                Timber.i("kakao/step verify_send ms=%d hit=true", clock.nowMillis() - verifyStart)
                return KakaoFlowOutcome.Sent(recipient, message)
            }
            Timber.i("kakao/step verify_send ms=%d hit=false", clock.nowMillis() - verifyStart)
            return KakaoFlowOutcome.Handoff(
                HandoffKind.KAKAO_MANUAL_SEND,
                "전송 완료를 확실히 확인하지 못했어요. 화면에서 확인해 주세요.",
            )
        } finally {
            driver.endSession(restorePreviousApp = true)
        }
    }

    /** Opens [recipient] chat room without sending a message (K7). */
    suspend fun openChat(recipient: String, recipientType: String = "room", chosenIndex: Int? = null): KakaoFlowOutcome {
        val pre = precheck()
        if (pre != null) return pre
        val versionCode = deviceStateProvider.getPackageVersionCode(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) ?: 0L
        val deadline = clock.nowMillis() + TOTAL_TIMEOUT_MS
        driver.beginSession("카카오톡 채팅방 여는 중")
        return try {
            openTargetChatInternal(recipient, recipientType, chosenIndex, versionCode, deadline)
                ?: KakaoFlowOutcome.Opened(recipient)
        } finally {
            driver.endSession(restorePreviousApp = false)
        }
    }

    /** Opens [recipient] chat room and extracts up to [lastN] visible message bubbles (K8). */
    suspend fun readChat(recipient: String, lastN: Int = 20): KakaoFlowOutcome {
        val pre = precheck()
        if (pre != null) return pre
        val versionCode = deviceStateProvider.getPackageVersionCode(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) ?: 0L
        val deadline = clock.nowMillis() + TOTAL_TIMEOUT_MS
        driver.beginSession("카카오톡 대화 읽는 중")
        return try {
            val nav = openTargetChatInternal(recipient, "room", null, versionCode, deadline)
            if (nav != null) return nav
            val bubbleCandidates = selectorResolver.candidatesFor("message_bubble")
            val nodes = driver.findAll(bubbleCandidates)
            val texts = nodes.mapNotNull { it.text?.trim()?.takeIf { t -> t.isNotEmpty() } }.takeLast(lastN)
            KakaoFlowOutcome.ReadMessages(recipient, texts)
        } finally {
            driver.endSession(restorePreviousApp = true)
        }
    }

    private suspend fun precheck(): KakaoFlowOutcome? {
        if (!deviceStateProvider.isPackageInstalled(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE)) {
            return KakaoFlowOutcome.Failed(ErrorCode.KAKAO_NOT_INSTALLED, ErrorCode.KAKAO_NOT_INSTALLED.userMessageKo)
        }
        if (deviceStateProvider.isScreenLocked()) {
            return KakaoFlowOutcome.Handoff(HandoffKind.UNLOCK_SCREEN, ErrorCode.SCREEN_LOCKED.userMessageKo)
        }
        if (!driver.isServiceConnected) {
            return KakaoFlowOutcome.Handoff(HandoffKind.GRANT_PERMISSION, ErrorCode.PERMISSION_DENIED.userMessageKo)
        }
        return null
    }

    private suspend fun openTargetChatInternal(
        recipient: String,
        recipientType: String,
        chosenIndex: Int?,
        versionCode: Long,
        deadline: Long,
    ): KakaoFlowOutcome? {
        if (!driver.launchPackage(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE)) {
            return KakaoFlowOutcome.Failed(ErrorCode.KAKAO_NOT_INSTALLED, ErrorCode.KAKAO_NOT_INSTALLED.userMessageKo)
        }
        if (!driver.waitForWindow(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE, STEP_TIMEOUT_MS)) {
            return KakaoFlowOutcome.Failed(ErrorCode.TIMEOUT, ErrorCode.TIMEOUT.userMessageKo)
        }

        if (isKakaoAppLocked()) {
            return KakaoFlowOutcome.Handoff(HandoffKind.KAKAO_APP_LOCK, ErrorCode.KAKAO_LOCKED.userMessageKo)
        }

        dismissPopupsIfPresent(versionCode)

        val tabKey = if (recipientType == "friend") "tab_friends" else "tab_chats"
        findWithStats(tabKey, versionCode)?.let { driver.click(it) }

        if (checkInterruptedOrExpired(deadline, null)) return abortedOutcome()

        driver.updateOverlayStatus("채팅방 검색 중")
        val searchBtn = findWithStats("search_icon", versionCode)
            ?: return KakaoFlowOutcome.Failed(ErrorCode.SELECTOR_BROKEN, ErrorCode.SELECTOR_BROKEN.userMessageKo)
        driver.click(searchBtn)

        val searchInput = findWithStats("search_input", versionCode)
            ?: return KakaoFlowOutcome.Failed(ErrorCode.SELECTOR_BROKEN, ErrorCode.SELECTOR_BROKEN.userMessageKo)
        val searchQuery = if (recipientType == "self") "나와의 채팅" else recipient
        driver.setText(searchInput, searchQuery)

        val results = driver.findAll(selectorResolver.candidatesFor("search_result_item"))
        if (results.isEmpty()) {
            return KakaoFlowOutcome.Failed(ErrorCode.TARGET_NOT_FOUND, "'$recipient' 채팅 상대를 찾지 못했어요.")
        }
        val targetNode = selectResultNode(results, searchQuery, chosenIndex)
            ?: return KakaoFlowOutcome.Disambiguate(results.mapNotNull { it.text }.distinct().take(5))

        driver.click(targetNode)
        return if (isKakaoAppLocked()) {
            KakaoFlowOutcome.Handoff(HandoffKind.KAKAO_APP_LOCK, ErrorCode.KAKAO_LOCKED.userMessageKo)
        } else {
            null
        }
    }

    private fun selectResultNode(results: List<UiNodeSnapshot>, query: String, chosenIndex: Int?): UiNodeSnapshot? {
        if (chosenIndex != null && chosenIndex in results.indices) return results[chosenIndex]
        val exact = results.filter { it.text.equals(query, ignoreCase = true) }
        if (exact.size == 1) return exact.first()
        if (results.size == 1) return results.first()
        return null
    }

    private suspend fun dismissPopupsIfPresent(versionCode: Long) {
        repeat(2) {
            val popupBtn = findWithStats("popup_close", versionCode, timeoutMs = 450L) ?: return
            driver.click(popupBtn)
        }
    }

    private suspend fun isKakaoAppLocked(): Boolean {
        val tree = driver.snapshot() ?: return false
        val hasPasswordField = SelectorMatcher.findAllByPredicate(tree) { it.password }.isNotEmpty()
        val hasLockLabel = SelectorMatcher.findFirst(tree, selectorResolver.candidatesFor("app_lock_pin")) != null
        return hasPasswordField || hasLockLabel
    }

    private suspend fun findWithStats(
        target: String,
        versionCode: Long,
        timeoutMs: Long = STEP_TIMEOUT_MS,
    ): UiNodeSnapshot? {
        val candidates = selectorResolver.candidatesFor(target)
        val order = selectorResolver.preferredOrder(versionCode, target)
        val startedMs = clock.nowMillis()
        val found = driver.find(candidates, timeoutMs, order)
        if (found != null) {
            selectorResolver.recordOutcome(versionCode, target, found.second, success = true)
            Timber.i("kakao/step find:%s ms=%d hit=candidate-%d", target, clock.nowMillis() - startedMs, found.second)
            return found.first
        }
        if (candidates.isNotEmpty()) {
            selectorResolver.recordOutcome(versionCode, target, 0, success = false)
        }
        Timber.i("kakao/step find:%s ms=%d hit=miss", target, clock.nowMillis() - startedMs)
        return null
    }

    private fun verifyLastBubbleContains(message: String): Boolean {
        val tree = driver.snapshot() ?: return false
        val bubbles = SelectorMatcher.findAll(tree, selectorResolver.candidatesFor("message_bubble"))
        return bubbles.any { it.text?.contains(message) == true }
    }

    private suspend fun checkInterruptedOrExpired(deadline: Long, inputNode: UiNodeSnapshot?): Boolean {
        val activePkg = driver.activePackage.value
        val unexpectedWindow = activePkg != null && activePkg != AutoPilotAccessibilityService.KAKAOTALK_PACKAGE
        val interrupted = driver.isAborted || clock.nowMillis() > deadline || unexpectedWindow
        if (interrupted && inputNode != null) {
            driver.clearText(inputNode)
        }
        return interrupted
    }

    /** Short, content-free outcome name for the `kakao/outcome` log marker. */
    private fun outcomeName(outcome: KakaoFlowOutcome): String =
        when (outcome) {
            is KakaoFlowOutcome.Sent -> "Sent"
            is KakaoFlowOutcome.Opened -> "Opened"
            is KakaoFlowOutcome.ReadMessages -> "ReadMessages"
            is KakaoFlowOutcome.Disambiguate -> "Disambiguate"
            is KakaoFlowOutcome.Handoff -> "Handoff(${outcome.kind})"
            is KakaoFlowOutcome.Failed -> "Failed(${outcome.code})"
        }

    private fun abortedOutcome(): KakaoFlowOutcome {
        return if (driver.isAborted) {
            KakaoFlowOutcome.Failed(ErrorCode.USER_INTERRUPTED, ErrorCode.USER_INTERRUPTED.userMessageKo)
        } else {
            KakaoFlowOutcome.Failed(ErrorCode.TIMEOUT, ErrorCode.TIMEOUT.userMessageKo)
        }
    }

    companion object {
        const val STEP_TIMEOUT_MS = 4_000L
        const val TOTAL_TIMEOUT_MS = 20_000L
        val DEFAULT_STATE_ORDER = KakaoSendState.entries
    }
}
