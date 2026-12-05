package com.phoneautopilot.core.prompt

import com.phoneautopilot.core.model.ArgSpec
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.ToolCall
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject

/**
 * Deterministic normalizer mapping Korean (and common English) enum surface forms onto the
 * canonical enum values declared in [ToolCatalogSchemas] before strict schema validation.
 *
 * The on-device model often answers `priority: "높음"` or `filter: "밀린"` for a schema that
 * only accepts `low|normal|high` / `today|overdue|all|completed`. Without normalization such a
 * turn burns its single repair round-trip; with it the same decision validates directly.
 * Only values that map onto a declared enum value are rewritten — anything else is left
 * untouched so genuinely invalid output still fails and triggers the repair prompt.
 */
class KoreanEnumNormalizer
@Inject
constructor() {
    /** Returns [decision] with enum argument values replaced by their canonical form. */
    fun normalize(decision: LlmDecision): LlmDecision =
        when (decision) {
            is LlmDecision.Calls -> decision.copy(calls = decision.calls.map { normalizeCall(it) })
            is LlmDecision.Clarify, is LlmDecision.Respond -> decision
        }

    private fun normalizeCall(call: ToolCall): ToolCall {
        val schema = ToolCatalogSchemas.schemaFor(call.tool) ?: return call
        val enumArgs = schema.args.filter { it.enumValues.isNotEmpty() }
        if (enumArgs.isEmpty()) return call
        var changed = false
        val newArgs =
            buildJsonObject {
                for ((key, value) in call.args) {
                    val spec = enumArgs.firstOrNull { it.name == key }
                    val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val canonical = spec?.let { raw?.let { r -> canonicalize(it, r) } }
                    if (canonical != null) {
                        changed = true
                        put(key, JsonPrimitive(canonical))
                    } else {
                        put(key, value)
                    }
                }
            }
        return if (changed) call.copy(args = newArgs) else call
    }

    /**
     * Maps one raw value to a declared enum value of [arg], or returns null when the value is
     * already canonical or has no known synonym.
     */
    internal fun canonicalize(
        arg: ArgSpec,
        raw: String,
    ): String? {
        val trimmed = raw.trim().trimEnd('.', ',', '!', '?', '~')
        if (trimmed.isEmpty()) return null
        if (arg.enumValues.any { it == trimmed }) return null
        arg.enumValues.firstOrNull { it.equals(trimmed, ignoreCase = true) }?.let { return it }
        val synonyms = synonymTable(arg.enumValues)
        val key = trimmed.replace(WHITESPACE, "").lowercase()
        synonyms[key]?.let { return it }
        // Tolerate Korean particles and endings such as "높음으로", "밀린 것들".
        for ((synonym, canonical) in synonyms) {
            if (synonym.length >= 2 && key.contains(synonym)) return canonical
        }
        return null
    }

    /** Builds the synonym map restricted to the enum values [enumValues] actually declares. */
    private fun synonymTable(enumValues: List<String>): Map<String, String> = SYNONYMS.filterValues { it in enumValues }

    companion object {
        private val WHITESPACE = "\\s".toRegex()

        /**
         * Surface form (whitespace-insensitive, lowercase) -> canonical enum value.
         * The same canonical value can be reached from several tool enums (`high`, `overdue`, `room`).
         */
        private val SYNONYMS: Map<String, String> =
            mapOf(
                // task.create priority: low | normal | high
                "낮음" to "low",
                "낮은" to "low",
                "하" to "low",
                "low" to "low",
                "보통" to "normal",
                "중간" to "normal",
                "기본" to "normal",
                "normal" to "normal",
                "medium" to "normal",
                "mid" to "normal",
                "높음" to "high",
                "높은" to "high",
                "중요" to "high",
                "중요함" to "high",
                "급함" to "high",
                "급한" to "high",
                "시급" to "high",
                "상" to "high",
                "high" to "high",
                // task.query filter: today | overdue | all | completed
                "오늘" to "today",
                "금일" to "today",
                "today" to "today",
                "밀린" to "overdue",
                "밀린것" to "overdue",
                "지난" to "overdue",
                "지남" to "overdue",
                "기한지남" to "overdue",
                "overdue" to "overdue",
                "late" to "overdue",
                "전체" to "all",
                "모든" to "all",
                "전부" to "all",
                "all" to "all",
                "완료" to "completed",
                "완료된" to "completed",
                "끝난" to "completed",
                "완료됨" to "completed",
                "completed" to "completed",
                "done" to "completed",
                // kakao.send_message recipient_type: friend | room | self
                "친구" to "friend",
                "개인" to "friend",
                "friend" to "friend",
                "단톡" to "room",
                "단체" to "room",
                "그룹" to "room",
                "채팅방" to "room",
                "room" to "room",
                "group" to "room",
                "본인" to "self",
                "나와의채팅" to "self",
                "self" to "self",
            )
    }
}
