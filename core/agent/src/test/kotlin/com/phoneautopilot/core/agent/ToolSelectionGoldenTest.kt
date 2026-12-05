package com.phoneautopilot.core.agent

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Measures ToolSelector against the LLM decision golden set: narrowed prompts must still contain
 * the expected tool for every tool-request case, and must be materially smaller than the catalog.
 * Writes `eval/reports/tool_selection_eval_report.md`.
 */
class ToolSelectionGoldenTest {
    @Serializable
    private data class GoldenCase(
        val utterance: String,
        val expectedType: String,
        val expectedTool: String = "",
        val category: String = "",
    )

    private val selector = ToolSelector()
    private val promptBuilder = PromptBuilder()
    private val json = Json { ignoreUnknownKeys = true }
    private val now = ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, ZoneId.of("Asia/Seoul"))

    @Test fun `narrowed prompt keeps every expected tool and cuts prompt size`() {
        val cases = loadCases()
        assertThat(cases.size).isAtLeast(350)

        var toolRequests = 0
        var recallHits = 0
        var uncertain = 0
        var subsetToolTotal = 0
        var subsetTokenTotal = 0
        var fullTokenTotal = 0
        val misses = mutableListOf<String>()

        for (case in cases) {
            val selection = selector.select(case.utterance)
            if (selection.uncertain) uncertain++
            subsetToolTotal += selection.tools.size

            val subsetPrompt = promptBuilder.buildPlanningPrompt(case.utterance, now, tools = selection.tools)
            val fullPrompt = promptBuilder.buildPlanningPrompt(case.utterance, now)
            subsetTokenTotal += subsetPrompt.estimatedTokens
            fullTokenTotal += fullPrompt.estimatedTokens

            if (case.expectedType == "calls") {
                toolRequests++
                if (case.expectedTool in selection.toolNames) {
                    recallHits++
                } else {
                    misses += "${case.utterance} -> missing ${case.expectedTool} (selected ${selection.toolNames})"
                }
            }
        }

        val avgTools = subsetToolTotal.toDouble() / cases.size
        val tokenReduction = 1.0 - (subsetTokenTotal.toDouble() / fullTokenTotal)
        writeReport(cases.size, toolRequests, recallHits, uncertain, avgTools, tokenReduction, misses)

        assertThat(misses).isEmpty()
        assertThat(recallHits).isEqualTo(toolRequests)
        assertThat(avgTools).isAtMost(10.0)
        assertThat(tokenReduction).isAtLeast(0.30)
    }

    private fun loadCases(): List<GoldenCase> {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(dir, "eval/llm_decision_golden.jsonl")
            if (candidate.exists()) {
                return candidate.readLines(Charsets.UTF_8)
                    .filter { it.isNotBlank() }
                    .map { json.decodeFromString(GoldenCase.serializer(), it.trimStart('\uFEFF')) }
            }
            dir = dir.parentFile ?: error("Could not find eval/llm_decision_golden.jsonl")
        }
        error("Could not find eval/llm_decision_golden.jsonl")
    }

    private fun writeReport(
        total: Int,
        toolRequests: Int,
        recallHits: Int,
        uncertain: Int,
        avgTools: Double,
        tokenReduction: Double,
        misses: List<String>,
    ) {
        val evalDir = findEvalDir() ?: return
        val reportDir = File(evalDir, "reports").apply { mkdirs() }
        val body =
            buildString {
                appendLine("# Tool Selection Evaluation Report")
                appendLine()
                appendLine("- Cases: $total")
                appendLine("- Expected-tool recall: $recallHits/$toolRequests (target 100%)")
                appendLine("- Utterances with no category match (full catalog fallback): $uncertain")
                appendLine("- Avg candidate tools: ${"%.1f".format(avgTools)} / ${ToolCatalogSchemas.all.size}")
                appendLine("- Avg prompt token reduction vs full catalog: ${"%.1f".format(tokenReduction * 100.0)}%")
                if (misses.isNotEmpty()) {
                    appendLine()
                    appendLine("## Misses (${misses.size})")
                    misses.take(20).forEach { appendLine("- $it") }
                }
            }
        File(reportDir, "tool_selection_eval_report.md").writeText(body, Charsets.UTF_8)
    }

    private fun findEvalDir(): File? {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(dir, "eval")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile ?: return null
        }
        return null
    }
}
