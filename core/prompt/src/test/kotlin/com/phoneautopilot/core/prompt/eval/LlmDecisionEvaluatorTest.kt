package com.phoneautopilot.core.prompt.eval

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/**
 * Verifies the scoring math of [LlmDecisionEvaluator] with a scripted planner, so the harness
 * itself is trusted before it is pointed at the real on-device model.
 */
class LlmDecisionEvaluatorTest {
    private val evaluator = LlmDecisionEvaluator(LlmDecisionParser(KoreanEnumNormalizer()))

    private fun case(
        id: String,
        utterance: String,
        type: String,
        tool: String = "",
        args: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    ) = LlmGoldenCase(id = id, category = "synthetic", utterance = utterance, expectedType = type, expectedTool = tool, expectedArgs = args)

    private fun scripted(utteranceToRaw: Map<String, String>, repaired: Set<String> = emptySet()): PlannerUnderTest =
        PlannerUnderTest { c ->
            val raw = utteranceToRaw.getValue(c.utterance)
            PlannerAttempt(
                rawOutput = raw,
                parse = evaluator.parse(raw),
                repaired = c.utterance in repaired,
                promptTokens = 900,
            )
        }

    @Test fun `scores intent args unnecessary calls and parse failures`() {
        val cases =
            listOf(
                case("1", "내일 3시 회의 잡아줘", "calls", "calendar.create_event"),
                case("2", "밀린 할 일 보여줘", "calls", "task.query", buildJsonObject { put("filter", "overdue") }),
                case("3", "보고서 할 일 추가해줘", "calls", "task.create"),
                case("4", "오늘 날씨 어때?", "respond"),
                case("5", "그거 취소해줘", "clarify"),
                case("6", "7시 알람 맞춰줘", "calls", "alarm.set"),
                case(
                    "7",
                    "보고서 우선순위 높음으로 추가해줘",
                    "calls",
                    "task.create",
                    buildJsonObject { put("title", "보고서"); put("priority", "high") },
                ),
                case("8", "10분 타이머 켜줘", "calls", "timer.set"),
            )
        val outputs =
            mapOf(
                "내일 3시 회의 잡아줘" to
                    """{"type":"calls","calls":[{"id":"c1","tool":"calendar.create_event","args":{"title":"회의","start_expr":"내일 3시"}}]}""",
                // Korean enum answer must be normalized before scoring.
                "밀린 할 일 보여줘" to """{"type":"calls","calls":[{"id":"c1","tool":"task.query","args":{"filter":"밀린"}}]}""",
                // Wrong decision shape for a tool request.
                "보고서 할 일 추가해줘" to """{"type":"respond","text":"할 일을 추가할게요."}""",
                // Needlessly calling a tool for an unsupported request.
                "오늘 날씨 어때?" to """{"type":"calls","calls":[{"id":"c1","tool":"calendar.query_events","args":{"range_expr":"오늘"}}]}""",
                // Calling a tool on an ambiguous request instead of clarifying.
                "그거 취소해줘" to
                    """{"type":"calls","calls":[{"id":"c1","tool":"kakao.send_message",""" +
                    """"args":{"recipient":"엄마","message":"취소"}}]}""",
                "7시 알람 맞춰줘" to "알겠습니다. 알람을 설정해 드릴게요.",
                // Right tool, wrong enum argument.
                "보고서 우선순위 높음으로 추가해줘" to
                    """{"type":"calls","calls":[{"id":"c1","tool":"task.create","args":{"title":"보고서","priority":"보통"}}]}""",
                // Repaired after one invalid attempt.
                "10분 타이머 켜줘" to """{"type":"calls","calls":[{"id":"c1","tool":"timer.set","args":{"duration_expr":"10분"}}]}""",
            )

        val result =
            evaluator.evaluate(
                cases = cases,
                planner = scripted(outputs, repaired = setOf("10분 타이머 켜줘")),
                mode = "scripted",
                modelLabel = "unit-test",
            )

        assertThat(result.total).isEqualTo(8)
        assertThat(result.intentOk).isEqualTo(4)
        assertThat(result.argEvaluated).isEqualTo(2)
        assertThat(result.argsOk).isEqualTo(1)
        assertThat(result.noToolCases).isEqualTo(2)
        assertThat(result.unnecessaryToolCalls).isEqualTo(2)
        assertThat(result.parseFailures).isEqualTo(1)
        assertThat(result.repairAttempts).isEqualTo(1)
        assertThat(result.repairSuccesses).isEqualTo(1)
        assertThat(result.unnecessaryToolCallRate()).isEqualTo(1.0)
        assertThat(result.argsAccuracy()).isEqualTo(0.5)

        val markdown = result.toMarkdown(candidateToolCount = 8.0)
        assertThat(markdown).contains("Mode: **scripted**")
        assertThat(markdown).contains("Unnecessary tool calls on no-tool cases: 2/2")
        assertThat(markdown).contains("Parse failures after repair: 1/8")
        assertThat(markdown).contains("Repair round-trips: 1 (recovered 1)")
        assertThat(markdown).contains("Sample misses")
    }

    @Test fun `argument matcher accepts nested objects and ignores extra actual args`() {
        val expected = buildJsonObject { put("target", buildJsonObject { put("keyword", "치과") }) }
        val ok = buildJsonObject {
            put("target", buildJsonObject { put("keyword", "치과"); put("time_expr", "내일") })
            put("extra", "무시")
        }
        val wrong = buildJsonObject { put("target", buildJsonObject { put("keyword", "회의") }) }
        assertThat(evaluator.matchesExpectedArgs(expected, ok)).isTrue()
        assertThat(evaluator.matchesExpectedArgs(expected, wrong)).isFalse()
    }
}
