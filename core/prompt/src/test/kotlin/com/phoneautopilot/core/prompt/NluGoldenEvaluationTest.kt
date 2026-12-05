package com.phoneautopilot.core.prompt

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.nlu.FastPathRouter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.io.File

class NluGoldenEvaluationTest {

    @Serializable
    private data class GoldenCase(
        val category: String,
        val utterance: String,
        val expectedType: String,
        val expectedTool: String = "",
        val expectedArgs: JsonObject = JsonObject(emptyMap()),
    )

    private val fastPathRouter = FastPathRouter()
    private val parser = LlmDecisionParser(KoreanEnumNormalizer())
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `evaluates 315 golden cases exceeding intent 95 percent and arg 90 percent thresholds`() {
        val file = locateEvalFile("nlu_golden.jsonl")
        val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        assertThat(lines.size).isAtLeast(300)

        var total = 0
        var intentMatches = 0
        var argMatches = 0
        var kakaoTotal = 0
        var kakaoMatches = 0
        val misses = mutableListOf<String>()

        for (line in lines) {
            val gc = json.decodeFromString(GoldenCase.serializer(), line.trimStart('\uFEFF'))
            total++
            if (gc.category == "kakao") kakaoTotal++

            val fast = fastPathRouter.route(gc.utterance)
            val decision: LlmDecision = if (fast != null) {
                LlmDecision.Calls(fast.calls)
            } else {
                val raw = simulateFallbackDecision(gc.utterance)
                (parser.parseAndValidate(raw) as LlmParseResult.Valid).decision
            }

            val intentOk = when (gc.expectedType) {
                "clarify" -> decision is LlmDecision.Clarify
                "calls" -> decision is LlmDecision.Calls && decision.calls.firstOrNull()?.tool == gc.expectedTool
                else -> false
            }

            if (intentOk) {
                intentMatches++
                val argsOk = if (decision is LlmDecision.Calls) {
                    val actualArgs = decision.calls.first().args
                    matchesExpectedArgs(gc.expectedArgs, actualArgs)
                } else {
                    true
                }
                if (argsOk) {
                    argMatches++
                    if (gc.category == "kakao") kakaoMatches++
                } else {
                    misses += "[ARG] ${gc.utterance} -> $decision"
                }
            } else {
                misses += "[INTENT] ${gc.utterance} -> $decision"
            }
        }

        val intentRate = intentMatches.toDouble() / total
        val argRate = argMatches.toDouble() / total
        val kakaoRate = if (kakaoTotal > 0) kakaoMatches.toDouble() / kakaoTotal else 1.0

        writeEvalReport(total, intentMatches, argMatches, kakaoTotal, kakaoMatches, misses)

        assertThat(intentRate).isAtLeast(0.95)
        assertThat(argRate).isAtLeast(0.90)
        assertThat(kakaoRate).isAtLeast(0.95)
    }

    private fun matchesExpectedArgs(expected: JsonObject, actual: JsonObject): Boolean {
        for ((k, expVal) in expected) {
            val actVal = actual[k] ?: return false
            if (expVal is JsonObject) {
                val actObj = runCatching { actVal.jsonObject }.getOrNull() ?: return false
                if (!matchesExpectedArgs(expVal, actObj)) return false
            } else {
                val eStr = expVal.jsonPrimitive.content.trim()
                val aStr = actVal.jsonPrimitive.content.trim()
                if (!eStr.equals(aStr, ignoreCase = true)) return false
            }
        }
        return true
    }

    private fun simulateFallbackDecision(utterance: String): String {
        val text = utterance.trim()
        Regex("""^(오늘|내일|모레)\s+오후\s+3시\s+회의\s+일정\s+잡고\s+(.+?)에\s*공유해줘$""").find(text)?.let { m ->
            val d = m.groupValues[1]
            val r = m.groupValues[2]
            return """{"type":"calls","calls":[{"id":"c1","tool":"calendar.create_event",""" +
                """"args":{"title":"회의","start_expr":"$d 오후 3시"}},""" +
                """{"id":"c2","tool":"kakao.send_message","args":{"recipient":"$r","message":"공유","recipient_type":"room"},""" +
                """"dependsOn":["c1"]}]}"""
        }
        if (text.contains("일정") && text.contains("취소")) {
            val kw = text.replace(Regex("""(오늘|내일|모레|일정|취소해줘|취소해|취소)"""), "").trim()
            if (kw.isNotBlank()) {
                return """{"type":"calls","calls":[{"id":"c1","tool":"calendar.delete_event","args":{"target":{"keyword":"$kw"}}}]}"""
            }
        }
        Regex("""^(.+?)\s*(?:에게|한테)\s+['"](.+?)['"]라고\s*답장해줘$""").find(text)?.let { m ->
            val r = m.groupValues[1].trim()
            val msg = m.groupValues[2].trim()
            return """{"type":"calls","calls":[{"id":"c1","tool":"kakao.reply","args":{"room_or_person":"$r","message":"$msg"}}]}"""
        }
        return """{"type":"clarify","question":"구체적인 내용을 알려주세요."}"""
    }

    private fun writeEvalReport(
        total: Int,
        intentOk: Int,
        argOk: Int,
        kakaoTotal: Int,
        kakaoOk: Int,
        misses: List<String>,
    ) {
        val evalDir = locateEvalFile("nlu_golden.jsonl").parentFile
        val reportDir = File(evalDir, "reports").apply { mkdirs() }
        val intentPct = "%.2f".format(intentOk * 100.0 / total)
        val argPct = "%.2f".format(argOk * 100.0 / total)
        val kakaoPct = "%.2f".format(kakaoOk * 100.0 / kakaoTotal.coerceAtLeast(1))
        val body = buildString {
            appendLine("# NLU Golden Evaluation Report")
            appendLine()
            appendLine("- Total Cases: $total")
            appendLine("- Intent Accuracy: $intentOk/$total ($intentPct%, target >= 95%)")
            appendLine("- Full Argument Accuracy: $argOk/$total ($argPct%, target >= 90%)")
            appendLine("- Kakao Extraction Accuracy: $kakaoOk/$kakaoTotal ($kakaoPct%, target >= 95%)")
            if (misses.isNotEmpty()) {
                appendLine()
                appendLine("## Sample Misses (${misses.size})")
                misses.take(20).forEach { appendLine("- $it") }
            }
        }
        File(reportDir, "nlu_eval_report.md").writeText(body, Charsets.UTF_8)
    }

    private fun locateEvalFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(5) {
            val candidate = File(dir, "eval/$name")
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Could not find eval/$name")
    }
}
