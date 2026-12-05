package com.phoneautopilot.core.prompt.eval

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.ArgType
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.LlmParseResult
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import org.junit.jupiter.api.Test

/**
 * Integrity checks for `eval/llm_decision_golden.jsonl` — the dataset used to measure the real
 * LLM decision path. Invalid expectations would silently inflate every later measurement.
 */
class LlmDecisionGoldenSetTest {
    private val cases = LlmGoldenFixtures.all()
    private val parser = LlmDecisionParser(KoreanEnumNormalizer())

    @Test fun `golden set covers the catalog plus tool-free and ambiguous requests`() {
        assertThat(cases.size).isAtLeast(350)
        assertThat(cases.map { it.id }.distinct()).hasSize(cases.size)

        val types = cases.map { it.expectedType }.toSet()
        assertThat(types).containsExactly("calls", "clarify", "respond")

        val noTool = cases.filter { it.expectsNoToolCall }
        assertThat(noTool.size).isAtLeast(30)
        assertThat(noTool.count { it.expectedType == "clarify" }).isAtLeast(15)
        assertThat(noTool.count { it.category == "irrelevant" }).isAtLeast(10)

        // Every expected tool must exist in the single source of truth.
        for (case in cases.filter { it.expectedType == "calls" }) {
            assertThat(ToolCatalogSchemas.schemaFor(case.expectedTool)).isNotNull()
        }
        assertThat(cases.filter { it.expectedType == "calls" }.map { it.expectedTool }.distinct().size)
            .isAtLeast(15)
    }

    @Test fun `expected arguments only use declared argument names and declared enum values`() {
        var withArgs = 0
        for (case in cases.filter { it.expectedType == "calls" && it.expectedArgs.isNotEmpty() }) {
            withArgs++
            val schema = ToolCatalogSchemas.schemaFor(case.expectedTool)!!
            for ((key, value) in case.expectedArgs) {
                val spec = schema.args.firstOrNull { it.name == key }
                assertThat(spec).isNotNull()
                if (spec != null && spec.enumValues.isNotEmpty()) {
                    assertThat(spec.enumValues).contains(value.toString().trim('"'))
                }
                if (spec != null && spec.type == ArgType.OBJECT) {
                    assertThat(value).isInstanceOf(kotlinx.serialization.json.JsonObject::class.java)
                }
            }
        }
        assertThat(withArgs).isAtLeast(60)
    }

    @Test fun `perfect decisions pass parser validation and score one hundred percent`() {
        val evaluator = LlmDecisionEvaluator(parser)
        val oracle =
            PlannerUnderTest { case ->
                val raw = LlmGoldenFixtures.perfectOutput(case)
                PlannerAttempt(rawOutput = raw, parse = evaluator.parse(raw))
            }
        val result = evaluator.evaluate(cases, oracle, mode = "oracle", modelLabel = "golden-expectations")

        assertThat(result.parseFailures).isEqualTo(0)
        assertThat(result.intentOk).isEqualTo(result.total)
        assertThat(result.argsOk).isEqualTo(result.argEvaluated)
        assertThat(result.unnecessaryToolCalls).isEqualTo(0)
        assertThat(result.intentAccuracy()).isEqualTo(1.0)
    }

    @Test fun `korean enum answers in the golden set are accepted after normalization`() {
        // Every enum-expected case, re-emitted with its Korean surface form, must still validate.
        val koreanPriority = mapOf("high" to "높음", "normal" to "보통", "low" to "낮음")
        val enumCases = cases.filter {
            it.expectedType == "calls" && it.expectedTool == "task.create" && it.expectedArgs.containsKey("priority")
        }
        assertThat(enumCases).isNotEmpty()
        for (case in enumCases) {
            val canonical = case.expectedArgs["priority"].toString().trim('"')
            val korean = koreanPriority[canonical] ?: continue
            val raw = LlmGoldenFixtures.perfectOutput(case).replace("\"priority\":\"$canonical\"", "\"priority\":\"$korean\"")
            val parsed = parser.parseAndValidate(raw)
            assertThat(parsed).isInstanceOf(LlmParseResult.Valid::class.java)
        }
    }
}
