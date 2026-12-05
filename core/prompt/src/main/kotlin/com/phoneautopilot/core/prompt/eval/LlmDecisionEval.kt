package com.phoneautopilot.core.prompt.eval

import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.LlmParseResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One golden case for the *real* LLM decision path (prompt -> model -> parse -> validate).
 *
 * `expectedType` is `calls`, `clarify`, or `respond`. `expectedTool`/`expectedArgs` are checked
 * only for `calls`; `respond` and `clarify` cases measure whether the planner avoided a needless
 * tool call. Derived from `eval/nlu_golden.jsonl` plus tool-free/ambiguous additions.
 */
data class LlmGoldenCase(
    val id: String,
    val category: String,
    val utterance: String,
    val expectedType: String,
    val expectedTool: String = "",
    val expectedArgs: JsonObject = JsonObject(emptyMap()),
    val source: String = "nlu_golden",
) {
    /** True when the planner should not call any tool at all. */
    val expectsNoToolCall: Boolean get() = expectedType != "calls"
}

/**
 * What the system under test produced for one case: raw model text, the parse result that the
 * production parser returned, and whether a repair round-trip was spent.
 */
data class PlannerAttempt(
    val rawOutput: String,
    val parse: LlmParseResult,
    val repaired: Boolean = false,
    val repairRawOutput: String? = null,
    val promptTokens: Int = 0,
    val candidateToolCount: Int = 0,
) {
    val finalDecision: LlmDecision? get() = (parse as? LlmParseResult.Valid)?.decision
}

/**
 * The planner path under test. Implemented on device with the real `LlmEngine` (+ `ToolSelector`
 * prompt) and in host tests with canned outputs, so the same scoring runs in both places.
 */
fun interface PlannerUnderTest {
    fun plan(case: LlmGoldenCase): PlannerAttempt
}

/** Per-case scoring record. */
data class CaseVerdict(
    val case: LlmGoldenCase,
    val actualType: String,
    val actualTool: String,
    val intentOk: Boolean,
    val argsOk: Boolean,
    val unnecessaryToolCall: Boolean,
    val parseFailed: Boolean,
    val repaired: Boolean,
    val promptTokens: Int,
)

/** Aggregate numbers for one evaluation run. */
data class LlmDecisionEvalResult(
    val mode: String,
    val modelLabel: String,
    val verdicts: List<CaseVerdict>,
) {
    val total: Int get() = verdicts.size
    val intentOk: Int get() = verdicts.count { it.intentOk }
    val argEvaluated: Int get() = verdicts.count { it.case.expectedType == "calls" && it.case.expectedArgs.isNotEmpty() }
    val argsOk: Int get() =
        verdicts.count {
            it.case.expectedType == "calls" && it.case.expectedArgs.isNotEmpty() && it.intentOk && it.argsOk
        }
    val noToolCases: Int get() = verdicts.count { it.case.expectsNoToolCall }
    val unnecessaryToolCalls: Int get() = verdicts.count { it.unnecessaryToolCall }
    val parseFailures: Int get() = verdicts.count { it.parseFailed }
    val repairAttempts: Int get() = verdicts.count { it.repaired }
    val repairSuccesses: Int get() = verdicts.count { it.repaired && !it.parseFailed }
    val avgPromptTokens: Double get() = if (total == 0) 0.0 else verdicts.map { it.promptTokens }.average()

    fun intentAccuracy(): Double = if (total == 0) 0.0 else intentOk.toDouble() / total

    fun argsAccuracy(): Double = if (argEvaluated == 0) 1.0 else argsOk.toDouble() / argEvaluated

    fun unnecessaryToolCallRate(): Double =
        if (noToolCases == 0) 0.0 else unnecessaryToolCalls.toDouble() / noToolCases

    /** Markdown report; [candidateToolCount] of the run is passed in by the caller. */
    fun toMarkdown(
        candidateToolCount: Double,
        thresholdIntent: Double = 0.90,
        thresholdArgs: Double = 0.80,
    ): String =
        buildString {
            appendLine("# LLM Decision Evaluation Report")
            appendLine()
            appendLine("- Mode: **$mode**")
            appendLine("- Model: $modelLabel")
            appendLine("- Cases: $total")
            appendLine(
                "- Intent accuracy: $intentOk/$total (${pct(intentAccuracy())}, target >= ${pct(thresholdIntent)})",
            )
            appendLine(
                "- Full argument accuracy: $argsOk/$argEvaluated (${pct(argsAccuracy())}, target >= ${pct(thresholdArgs)})",
            )
            appendLine(
                "- Unnecessary tool calls on no-tool cases: $unnecessaryToolCalls/$noToolCases " +
                    "(${pct(unnecessaryToolCallRate())}, lower is better)",
            )
            appendLine("- Parse failures after repair: $parseFailures/$total")
            appendLine("- Repair round-trips: $repairAttempts (recovered $repairSuccesses)")
            appendLine("- Avg prompt tokens: ${"%.0f".format(avgPromptTokens)}")
            appendLine("- Avg candidate tools in prompt: ${"%.1f".format(candidateToolCount)}")
            appendLine()
            appendLine("## Per category")
            appendLine()
            appendLine("| category | cases | intent ok | args ok (evaluated) | unnecessary calls |")
            appendLine("|---|---|---|---|---|")
            val byCategory = verdicts.groupBy { it.case.category }
            for ((category, group) in byCategory.toSortedMap()) {
                val evaluated = group.count { it.case.expectedType == "calls" && it.case.expectedArgs.isNotEmpty() }
                val argsHit = group.count { it.case.expectedArgs.isNotEmpty() && it.intentOk && it.argsOk }
                appendLine(
                    "| $category | ${group.size} | ${group.count { it.intentOk }} | " +
                        "$argsHit/$evaluated | ${group.count { it.unnecessaryToolCall }} |",
                )
            }
            val misses = verdicts.filter { !it.intentOk || !it.argsOk }
            if (misses.isNotEmpty()) {
                appendLine()
                appendLine("## Sample misses (${misses.size})")
                misses.take(30).forEach { v ->
                    appendLine(
                        "- [${v.case.category}] ${v.case.utterance} -> $v.actualType:${v.actualTool.ifEmpty { "-" }} " +
                            "(expected ${v.case.expectedType}:${v.case.expectedTool.ifEmpty { "-" }})",
                    )
                }
            }
        }

    private fun pct(value: Double): String = "%.2f%%".format(value * 100.0)
}

/**
 * Scores planner attempts against golden cases. Pure Kotlin: no engine, no Android, so the same
 * code runs in host tests (canned outputs) and in the on-device benchmark test (real model).
 */
class LlmDecisionEvaluator(
    private val parser: LlmDecisionParser,
) {
    /** Runs [planner] over [cases] and scores every decision. */
    fun evaluate(
        cases: List<LlmGoldenCase>,
        planner: PlannerUnderTest,
        mode: String,
        modelLabel: String,
    ): LlmDecisionEvalResult {
        val verdicts = cases.map { case -> score(case, planner.plan(case)) }
        return LlmDecisionEvalResult(mode = mode, modelLabel = modelLabel, verdicts = verdicts)
    }

    /** Scores one case against the attempt the system produced for it. */
    fun score(
        case: LlmGoldenCase,
        attempt: PlannerAttempt,
    ): CaseVerdict {
        val decision = attempt.finalDecision
        val actualType =
            when (decision) {
                is LlmDecision.Calls -> "calls"
                is LlmDecision.Clarify -> "clarify"
                is LlmDecision.Respond -> "respond"
                null -> "invalid"
            }
        val actualTool = (decision as? LlmDecision.Calls)?.calls?.firstOrNull()?.tool.orEmpty()

        val intentOk =
            when (case.expectedType) {
                "calls" -> decision is LlmDecision.Calls && actualTool == case.expectedTool
                "clarify" -> decision is LlmDecision.Clarify
                "respond" -> decision is LlmDecision.Respond
                else -> false
            }
        val argsOk =
            if (case.expectedType == "calls" && decision is LlmDecision.Calls) {
                matchesExpectedArgs(case.expectedArgs, decision.calls.first().args)
            } else {
                true
            }
        val unnecessary = case.expectsNoToolCall && decision is LlmDecision.Calls
        return CaseVerdict(
            case = case,
            actualType = actualType,
            actualTool = actualTool,
            intentOk = intentOk,
            argsOk = argsOk,
            unnecessaryToolCall = unnecessary,
            parseFailed = decision == null,
            repaired = attempt.repaired,
            promptTokens = attempt.promptTokens,
        )
    }

    /** [expected] arguments must all be present and equal; extra actual arguments are allowed. */
    fun matchesExpectedArgs(
        expected: JsonObject,
        actual: JsonObject,
    ): Boolean {
        for ((key, expectedValue) in expected) {
            val actualValue = actual[key] ?: return false
            if (expectedValue is JsonObject) {
                val actualObject = runCatching { actualValue.jsonObject }.getOrNull() ?: return false
                if (!matchesExpectedArgs(expectedValue, actualObject)) return false
            } else if (!expectedValue.jsonPrimitive.content.equals(actualValue.jsonPrimitive.content, ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    /** Parses a raw model output with the production parser, normalizer included. */
    fun parse(raw: String): LlmParseResult = parser.parseAndValidate(raw)
}
