package com.phoneautopilot.core.model

import kotlinx.serialization.Serializable

/**
 * Risk tier assigned to every tool execution proposal.
 */
@Serializable
enum class RiskLevel {
    R0_READ,
    R1_LOCAL_CREATE,
    R2_LOCAL_MODIFY,
    R3_EXTERNAL_SEND,
    R4_FORBIDDEN,
}

/**
 * Policy behavior for R1 local creation tools (calendar/task/alarm/memory).
 * Both modes are user-selectable in Settings.
 */
@Serializable
enum class R1PolicyMode {
    ALLOW_WITH_5S_UNDO,
    ALWAYS_REQUIRE_CONFIRMATION,
}

/**
 * Retention TTL choices for conversation history and Kakao notification cache.
 */
@Serializable
enum class RetentionTtl(val durationMs: Long, val labelKo: String) {
    OFF(durationMs = 0L, labelKo = "저장 안 함"),
    HOURS_24(durationMs = 24L * 3_600_000L, labelKo = "24시간"),
    DAYS_7(durationMs = 7L * 24L * 3_600_000L, labelKo = "7일"),
    DAYS_30(durationMs = 30L * 24L * 3_600_000L, labelKo = "30일"),
}
