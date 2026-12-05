package com.phoneautopilot.core.prompt

import com.phoneautopilot.core.model.LlmDecision
import kotlinx.serialization.json.Json
import javax.inject.Inject

/**
 * Outcome of parsing and validating raw LLM planner output against [ToolCatalogSchemas].
 */
sealed interface LlmParseResult {
    data class Valid(val decision: LlmDecision) : LlmParseResult

    data class Invalid(val errors: List<String>, val cleanedInput: String) : LlmParseResult
}

/**
 * Strips fences/noise from raw model output, deserializes [LlmDecision], normalizes Korean enum
 * surface forms onto canonical schema values, validates schemas, and constructs repair feedback
 * for 1-shot retry.
 */
class LlmDecisionParser
@Inject
constructor(
    private val enumNormalizer: KoreanEnumNormalizer,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            classDiscriminator = "type"
        }

    fun parseAndValidate(rawOutput: String): LlmParseResult {
        val cleaned = extractJsonObject(rawOutput)
        if (cleaned == null) {
            return LlmParseResult.Invalid(
                errors = listOf("유효한 JSON 객체를 찾을 수 없습니다."),
                cleanedInput = rawOutput.trim(),
            )
        }

        val decoded =
            try {
                json.decodeFromString(LlmDecision.serializer(), cleaned)
            } catch (e: Exception) {
                return LlmParseResult.Invalid(
                    errors = listOf("JSON 형식이 올바르지 않습니다: ${e.message ?: "parse error"}"),
                    cleanedInput = cleaned,
                )
            }
        // Enum 정규화기는 스키마 검증 앞단에서 동작해 한국어 enum 값을 복구 재요청 없이 통과시킨다.
        val decision = enumNormalizer.normalize(decoded)

        val errors = validateDecision(decision)
        return if (errors.isEmpty()) {
            LlmParseResult.Valid(decision)
        } else {
            LlmParseResult.Invalid(errors = errors, cleanedInput = cleaned)
        }
    }

    /** Generates a concise Korean repair instruction for the single retry attempt. */
    fun buildRepairPrompt(
        badOutput: String,
        errors: List<String>,
    ): String =
        buildString {
            appendLine("이전 출력이 형식 검증에 실패했습니다.")
            appendLine("오류:")
            errors.forEach { appendLine("- $it") }
            appendLine("잘못된 출력: ${badOutput.take(400)}")
            appendLine("오류를 고쳐 올바른 LlmDecision JSON 객체 하나만 다시 출력하세요.")
        }

    private fun validateDecision(decision: LlmDecision): List<String> {
        val errors = mutableListOf<String>()
        when (decision) {
            is LlmDecision.Calls -> {
                if (decision.calls.isEmpty()) {
                    errors += "calls 배열이 비어 있습니다."
                    return errors
                }
                val seenIds = mutableSetOf<String>()
                for (call in decision.calls) {
                    if (call.id.isBlank()) errors += "ToolCall id가 비어 있습니다."
                    seenIds += call.id
                    val schema = ToolCatalogSchemas.schemaFor(call.tool)
                    if (schema == null) {
                        errors += "$UNKNOWN_TOOL_PREFIX '${call.tool}'"
                    } else {
                        errors += schema.validate(call.args).map { "${call.tool}: $it" }
                    }
                    for (dep in call.dependsOn) {
                        if (dep !in seenIds) {
                            errors += "선행 호출 '$dep'를 찾을 수 없습니다."
                        }
                    }
                }
            }
            is LlmDecision.Clarify -> {
                if (decision.question.isBlank()) {
                    errors += "clarify.question이 비어 있습니다."
                }
            }
            is LlmDecision.Respond -> {
                if (decision.text.isBlank()) {
                    errors += "respond.text가 비어 있습니다."
                }
            }
        }
        return errors
    }

    companion object {
        /**
         * Prefix of the validation error raised when the model names a tool that is not in
         * [ToolCatalogSchemas]. Callers use it to retry with the full tool catalog.
         */
        const val UNKNOWN_TOOL_PREFIX = "알 수 없는 도구"
    }

    internal fun extractJsonObject(raw: String): String? {
        var text = raw.trim()
        // Strip markdown ```json ... ``` fences if present
        if (text.contains("```")) {
            text =
                text
                    .replace(Regex("""```json\s*""", RegexOption.IGNORE_CASE), "")
                    .replace("```", "")
                    .trim()
        }
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val ch = text[i]
            when {
                escaped -> escaped = false
                ch == '\\' && inString -> escaped = true
                ch == '"' -> inString = !inString
                !inString && ch == '{' -> depth++
                !inString && ch == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
