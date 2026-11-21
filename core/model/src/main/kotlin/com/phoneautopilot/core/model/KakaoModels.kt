package com.phoneautopilot.core.model

import kotlinx.serialization.Serializable

/**
 * Domain representation of an incoming or read KakaoTalk message.
 */
@Serializable
data class KakaoChatMessage(
    val id: Long = 0L,
    val roomKey: String,
    val roomName: String,
    val isGroup: Boolean,
    val sender: String,
    val text: String,
    val postedAtEpochMs: Long,
    val contentHidden: Boolean = false,
    val readByAssistant: Boolean = false,
)

/**
 * Single selector strategy candidate inside kakao_selectors.json.
 */
@Serializable
data class SelectorCandidate(
    val by: String,
    val value: String,
)

/**
 * Versioned selector definition loaded from assets/kakao_selectors.json.
 */
@Serializable
data class KakaoSelectorConfig(
    val minVersionCode: Long = 0L,
    val targets: Map<String, List<SelectorCandidate>>,
)

/**
 * States of the deterministic KakaoTalk accessibility send/open flow (§12.3).
 */
@Serializable
enum class KakaoSendState {
    PRECHECK,
    UNLOCK_WAIT,
    LAUNCH,
    DISMISS_POPUPS,
    GO_TAB,
    SEARCH,
    PICK_RESULT,
    DISAMBIGUATE,
    OPEN_CHAT,
    TYPE_MESSAGE,
    VERIFY_INPUT,
    SEND,
    VERIFY_SENT,
    RESTORE,
    HANDOFF,
    ABORT,
}

/**
 * Health check outcome for KakaoTalk UI selectors (K11).
 */
@Serializable
data class KakaoHealthStatus(
    val kakaoVersionCode: Long,
    val passedTargets: List<String>,
    val failedTargets: List<String>,
    val degradedToHandoffOnly: Boolean,
    val checkedAtEpochMs: Long,
)

/**
 * Serializable bounding box for accessibility nodes and UI tree fixtures.
 */
@Serializable
data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * Lightweight snapshot of an accessibility node used for verification, matching, and fixtures.
 */
@Serializable
data class UiNodeSnapshot(
    val id: String,
    val viewId: String? = null,
    val className: String? = null,
    val text: String? = null,
    val contentDesc: String? = null,
    val hint: String? = null,
    val packageName: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val bounds: NodeBounds = NodeBounds(0, 0, 0, 0),
    val children: List<UiNodeSnapshot> = emptyList(),
)

/**
 * Snapshot of the currently active window hierarchy.
 */
@Serializable
data class UiTree(
    val packageName: String,
    val timestampEpochMs: Long,
    val root: UiNodeSnapshot? = null,
)
