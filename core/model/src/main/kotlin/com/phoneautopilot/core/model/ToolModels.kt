package com.phoneautopilot.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A single structured tool invocation requested by FastPath or the on-device LLM.
 */
@Serializable
data class ToolCall(
    val id: String,
    val tool: String,
    val args: JsonObject,
    val dependsOn: List<String> = emptyList(),
)

/**
 * Structured top-level decision produced by the LLM planner.
 */
@Serializable
sealed interface LlmDecision {
    /** Execute one or more tool calls (after deterministic resolution and policy checks). */
    @Serializable
    @SerialName("calls")
    data class Calls(val calls: List<ToolCall>) : LlmDecision

    /** Ask the user for missing information or disambiguation options. */
    @Serializable
    @SerialName("clarify")
    data class Clarify(
        val question: String,
        val options: List<String> = emptyList(),
    ) : LlmDecision

    /** Reply directly in Korean without executing tools. */
    @Serializable
    @SerialName("respond")
    data class Respond(val text: String) : LlmDecision
}

/**
 * Provenance of a critical argument (e.g., recipient name) for prompt-injection defense.
 */
@Serializable
enum class DataOrigin {
    USER_UTTERANCE,
    CONFIRMED_MEMORY,
    UNTRUSTED_DATA,
}

/**
 * Resolved arguments after deterministic parsing (e.g., time resolution, contact lookup).
 */
@Serializable
data class ResolvedArgs(
    val values: Map<String, String> = emptyMap(),
    val displayFields: Map<String, String> = emptyMap(),
    val warnings: List<String> = emptyList(),
    val editableFields: List<String> = emptyList(),
    val recipientOrigin: DataOrigin = DataOrigin.USER_UTTERANCE,
)

/**
 * Reversible action specification used for R1 5-second undo.
 */
@Serializable
data class UndoSpec(
    val tool: String,
    val undoParams: Map<String, String>,
    val summary: String,
)

/**
 * Proposal produced by a Tool before PolicyEngine evaluation.
 */
@Serializable
data class ActionProposal(
    val call: ToolCall,
    val resolvedArgs: ResolvedArgs,
    val risk: RiskLevel,
    val humanSummary: String,
    val undo: UndoSpec? = null,
    val targetPackage: String? = null,
    val targetFieldIsPassword: Boolean = false,
)

/**
 * Result of PolicyEngine evaluation for an ActionProposal.
 */
sealed interface PolicyDecision {
    /** Immediate execution permitted. */
    data object Allow : PolicyDecision

    /** Immediate execution permitted with a time-limited undo banner. */
    data class AllowWithUndo(val undoWindowMs: Long) : PolicyDecision

    /** User confirmation card required prior to execution. */
    data class RequireConfirmation(
        val reason: String,
        val editableFields: List<String>,
    ) : PolicyDecision

    /** Execution strictly blocked by safety or security policy. */
    data class Deny(val reason: String) : PolicyDecision
}

/**
 * Standardized error codes across NLU, Policy, Calendar, Tasks, and KakaoTalk tools.
 */
@Serializable
enum class ErrorCode(val userMessageKo: String) {
    PERMISSION_DENIED("필요한 권한이 허용되어 있지 않아요. 설정에서 권한을 켜 주세요."),
    TARGET_NOT_FOUND("요청하신 대상을 찾지 못했어요."),
    AMBIGUOUS_TARGET("일치하는 후보가 여러 개 있어요. 선택해 주세요."),
    TIME_UNRESOLVED("날짜나 시간을 정확히 이해하지 못했어요. 다시 말씀해 주세요."),
    LUNAR_NOT_SUPPORTED("음력 날짜는 아직 지원하지 않아요. 양력 날짜로 말씀해 주세요."),
    MODEL_NOT_LOADED("로컬 AI 모델이 준비되지 않았어요. 설정에서 모델을 불러와 주세요."),
    POLICY_DENIED("보안 정책상 이 작업은 실행할 수 없어요."),
    SCREEN_LOCKED("화면을 잠금 해제한 뒤 다시 시도해 주세요."),
    RATE_LIMIT_EXCEEDED("안전 제한으로 잠시 동안 메시지를 더 보낼 수 없어요."),
    KAKAO_NOT_INSTALLED("카카오톡이 설치되어 있지 않아요."),
    KAKAO_LOCKED("카카오톡 앱 잠금을 먼저 해제해 주세요."),
    KAKAO_BLOCKED_OR_READONLY("차단되었거나 메시지를 보낼 수 없는 채팅방이에요."),
    SELECTOR_BROKEN("카카오톡 화면 구조가 바뀐 것 같아요. 직접 전송 화면으로 넘겨드릴게요."),
    USER_INTERRUPTED("사용자 요청으로 자동 조작을 즉시 중단했어요."),
    TIMEOUT("작업 시간이 초과되어 안전하게 중단했어요."),
    INVALID_ARGUMENT("입력 값이 올바르지 않아요."),
    INTERNAL_ERROR("처리 중 예상치 못한 오류가 발생했어요."),
}

/**
 * Situations requiring user handoff rather than silent failure.
 */
@Serializable
enum class HandoffKind {
    UNLOCK_SCREEN,
    GRANT_PERMISSION,
    KAKAO_APP_LOCK,
    KAKAO_MANUAL_SEND,
    SYSTEM_INTERVENTION,
}

/**
 * Outcome returned by a Tool.resolve() call before policy inspection.
 */
sealed interface ResolveOutcome {
    data class Ready(val proposal: ActionProposal) : ResolveOutcome

    data class Clarify(
        val question: String,
        val options: List<String> = emptyList(),
    ) : ResolveOutcome

    data class Failure(
        val code: ErrorCode,
        val message: String,
    ) : ResolveOutcome
}

/**
 * Outcome returned by a Tool.execute() call.
 */
sealed interface ToolResult {
    data class Success(
        val data: JsonObject,
        val userMessage: String,
        val deepLinkUri: String? = null,
    ) : ToolResult

    data class NeedsUserAction(
        val kind: HandoffKind,
        val message: String,
    ) : ToolResult

    data class Failure(
        val code: ErrorCode,
        val message: String,
        val retryable: Boolean = false,
    ) : ToolResult
}
