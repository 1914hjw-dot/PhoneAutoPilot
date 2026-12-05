package com.phoneautopilot.core.prompt

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.ToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class KoreanEnumNormalizerTest {

    private val normalizer = KoreanEnumNormalizer()
    private val parser = LlmDecisionParser(normalizer)

    private fun call(
        tool: String,
        args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): LlmDecision.Calls = LlmDecision.Calls(listOf(ToolCall(id = "c1", tool = tool, args = buildJsonObject(args))))

    private fun firstArgs(decision: LlmDecision): kotlinx.serialization.json.JsonObject =
        (decision as LlmDecision.Calls).calls.first().args

    @Test fun `maps Korean priority filter and recipient values onto canonical enums`() {
        val priorityCases = mapOf("높음" to "high", "보통" to "normal", "낮음" to "low", "중요" to "high", "HIGH" to "high")
        for ((raw, expected) in priorityCases) {
            val normalized = normalizer.normalize(call("task.create") { put("title", "보고서"); put("priority", raw) })
            assertThat(firstArgs(normalized)["priority"]?.jsonPrimitive?.content).isEqualTo(expected)
        }

        val filterCases = mapOf("오늘" to "today", "밀린" to "overdue", "지난" to "overdue", "전체" to "all", "완료된" to "completed")
        for ((raw, expected) in filterCases) {
            val normalized = normalizer.normalize(call("task.query") { put("filter", raw) })
            assertThat(firstArgs(normalized)["filter"]?.jsonPrimitive?.content).isEqualTo(expected)
        }

        val recipientCases = mapOf("친구" to "friend", "단톡" to "room", "채팅방" to "room", "본인" to "self")
        for ((raw, expected) in recipientCases) {
            val normalized = normalizer.normalize(
                call("kakao.send_message") { put("recipient", "엄마"); put("message", "안녕"); put("recipient_type", raw) },
            )
            assertThat(firstArgs(normalized)["recipient_type"]?.jsonPrimitive?.content).isEqualTo(expected)
        }
    }

    @Test fun `tolerates particles suffixes and whitespace but leaves unknown values untouched`() {
        val withParticles = normalizer.normalize(call("task.create") { put("title", "보고서"); put("priority", "높음으로") })
        assertThat(firstArgs(withParticles)["priority"]?.jsonPrimitive?.content).isEqualTo("high")

        val spaced = normalizer.normalize(call("task.query") { put("filter", "밀린 것들") })
        assertThat(firstArgs(spaced)["filter"]?.jsonPrimitive?.content).isEqualTo("overdue")

        val unknown = normalizer.normalize(call("task.query") { put("filter", "tomorrow") })
        assertThat(firstArgs(unknown)["filter"]?.jsonPrimitive?.content).isEqualTo("tomorrow")

        val alreadyCanonical = normalizer.normalize(call("task.create") { put("title", "보고서"); put("priority", "high") })
        assertThat(firstArgs(alreadyCanonical)["priority"]?.jsonPrimitive?.content).isEqualTo("high")
    }

    @Test fun `does not invent enum values a tool does not declare`() {
        // memory.remember has no enum arguments: nothing may be rewritten.
        val memory = normalizer.normalize(call("memory.remember") { put("key", "엄마"); put("value", "높음") })
        assertThat(firstArgs(memory)["value"]?.jsonPrimitive?.content).isEqualTo("높음")

        // calendar.create_event has no `filter` enum, so a stray Korean value must stay invalid.
        val calendar = normalizer.normalize(call("calendar.query_events") { put("range_expr", "오늘") })
        assertThat(firstArgs(calendar)["range_expr"]?.jsonPrimitive?.content).isEqualTo("오늘")
    }

    @Test fun `numeric and non-string enum values are preserved`() {
        val decision = call("kakao.send_message") {
            put("recipient", "엄마")
            put("message", "안녕")
            put("recipient_type", 1)
        }
        val normalized = normalizer.normalize(decision)
        assertThat(firstArgs(normalized)["recipient_type"]?.jsonPrimitive?.content).isEqualTo("1")
    }

    @Test fun `parser accepts Korean enum output without a repair round trip`() {
        val rawKoreanPriority =
            """{"type":"calls","calls":[{"id":"c1","tool":"task.create","args":{"title":"보고서 제출","priority":"높음"}}]}"""
        val rawKoreanFilter =
            """{"type":"calls","calls":[{"id":"c1","tool":"task.query","args":{"filter":"밀린"}}]}"""
        val rawKoreanRecipient =
            """{"type":"calls","calls":[{"id":"c1","tool":"kakao.send_message",""" +
                """"args":{"recipient":"개발팀방","message":"출발해요","recipient_type":"단톡"}}]}"""

        for (raw in listOf(rawKoreanPriority, rawKoreanFilter, rawKoreanRecipient)) {
            val result = parser.parseAndValidate(raw)
            assertThat(result).isInstanceOf(LlmParseResult.Valid::class.java)
        }

        val valid = parser.parseAndValidate(rawKoreanPriority) as LlmParseResult.Valid
        val args = (valid.decision as LlmDecision.Calls).calls.first().args
        assertThat(args["priority"]?.jsonPrimitive?.content).isEqualTo("high")

        // A value with no synonym still fails validation so the repair prompt can fire.
        val stillInvalid =
            """{"type":"calls","calls":[{"id":"c1","tool":"task.create","args":{"title":"보고서","priority":"최우선"}}]}"""
        assertThat(parser.parseAndValidate(stillInvalid)).isInstanceOf(LlmParseResult.Invalid::class.java)
    }
}
