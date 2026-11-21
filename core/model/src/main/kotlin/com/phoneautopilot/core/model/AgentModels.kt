package com.phoneautopilot.core.model

import kotlinx.serialization.Serializable

/**
 * Turn orchestration state machine states defined in PLAN.md §9.1.
 */
@Serializable
enum class TurnState {
    IDLE,
    LISTENING,
    UNDERSTANDING,
    FAST_PATH,
    LLM_PLANNING,
    RESOLVING,
    CLARIFYING,
    POLICY_CHECK,
    AWAITING_CONFIRMATION,
    EXECUTING,
    VERIFYING,
    RECOVERING,
    RESPONDING,
}

/**
 * Origin modality of a user turn.
 */
@Serializable
enum class InputMode {
    TEXT,
    VOICE,
}

/**
 * Policy decision recorded in the encrypted audit log.
 */
@Serializable
enum class AuditDecision {
    AUTO,
    CONFIRMED,
    DENIED,
    UNDONE,
}

/**
 * Execution status recorded in the encrypted audit log.
 */
@Serializable
enum class AuditResultStatus {
    SUCCESS,
    FAIL,
    HANDOFF,
    CANCELLED,
}

/**
 * Category of long-term user memory entries.
 */
@Serializable
enum class MemoryKind {
    ALIAS,
    PREFERENCE,
}

/**
 * Deterministic resolution output of KoreanTimeParser.
 */
@Serializable
sealed interface TimeResolution {
    val ambiguity: Boolean

    @Serializable
    data class Instant(
        val epochMillis: Long,
        val isoDateTime: String,
        override val ambiguity: Boolean = false,
    ) : TimeResolution

    @Serializable
    data class Range(
        val startEpochMillis: Long,
        val endEpochMillis: Long,
        val startIso: String,
        val endIso: String,
        override val ambiguity: Boolean = false,
    ) : TimeResolution

    @Serializable
    data class AllDay(
        val dateIso: String,
        val utcStartMillis: Long,
        val utcEndMillis: Long,
        override val ambiguity: Boolean = false,
    ) : TimeResolution

    @Serializable
    data class Recurrence(
        val rrule: String,
        val firstStartEpochMillis: Long,
        val firstStartIso: String,
        val durationIso: String = "PT1H",
        val isAllDay: Boolean = false,
        override val ambiguity: Boolean = false,
    ) : TimeResolution

    @Serializable
    data class Duration(
        val durationSeconds: Long,
        override val ambiguity: Boolean = false,
    ) : TimeResolution

    @Serializable
    data class Unresolved(
        val reason: String,
        override val ambiguity: Boolean = true,
    ) : TimeResolution
}

/**
 * Argument types supported by the single-source-of-truth ToolArgsSchema DSL.
 */
@Serializable
enum class ArgType {
    STRING,
    BOOLEAN,
    INTEGER,
    STRING_ARRAY,
    INT_ARRAY,
    OBJECT,
}

/**
 * Specification for a single tool parameter.
 */
@Serializable
data class ArgSpec(
    val name: String,
    val type: ArgType,
    val required: Boolean,
    val description: String,
    val enumValues: List<String> = emptyList(),
)

/**
 * Single-source-of-truth argument schema used for prompt rendering and strict validation.
 */
@Serializable
data class ToolArgsSchema(
    val toolName: String,
    val description: String,
    val args: List<ArgSpec>,
    val isUntrustedSource: Boolean = false,
) {
    /** Checks required fields and enum constraints for a parsed ToolCall argument object. */
    fun validate(argsJson: kotlinx.serialization.json.JsonObject): List<String> {
        val errors = mutableListOf<String>()
        for (spec in args) {
            val element = argsJson[spec.name]
            if (spec.required && isNullOrBlankJson(element)) {
                errors += "필수 인자 '${spec.name}' 누락"
                continue
            }
            if (element != null && spec.enumValues.isNotEmpty()) {
                val str = element.toString().trim('"')
                if (str.isNotEmpty() && str !in spec.enumValues) {
                    errors += "인자 '${spec.name}' 값 '$str'은 허용값 ${spec.enumValues} 중 하나여야 함"
                }
            }
        }
        val knownNames = args.map { it.name }.toSet()
        for (key in argsJson.keys) {
            if (key !in knownNames) {
                errors += "알 수 없는 인자 '$key'"
            }
        }
        return errors
    }

    private fun isNullOrBlankJson(element: kotlinx.serialization.json.JsonElement?): Boolean {
        if (element == null) return true
        val raw = element.toString()
        return raw == "null" || raw == "\"\""
    }
}
