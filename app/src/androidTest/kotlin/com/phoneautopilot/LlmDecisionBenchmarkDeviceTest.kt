package com.phoneautopilot

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.agent.ToolSelector
import com.phoneautopilot.core.common.DefaultDispatcherProvider
import com.phoneautopilot.core.llm.runtime.IsolatedProcessLlmEngine
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.LlmParseResult
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.eval.LlmDecisionEvaluator
import com.phoneautopilot.core.prompt.eval.LlmGoldenCase
import com.phoneautopilot.core.prompt.eval.PlannerAttempt
import com.phoneautopilot.core.prompt.eval.PlannerUnderTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Measures the *real* on-device model on the LLM decision path (prompt -> Gemma -> parse ->
 * validate), which `NluGoldenEvaluationTest` cannot do because it scores the deterministic
 * rule path. The golden cases are packaged as androidTest assets from `eval/`.
 *
 * Run (device connected, model weights installed in the app):
 *   .\gradlew.bat :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.phoneautopilot.LlmDecisionBenchmarkDeviceTest
 * Optional: `-Pandroid.testInstrumentationRunnerArguments.llmEvalLimit=350` for the full set.
 * The Markdown report is written to the app's external files dir
 * (`/sdcard/Android/data/com.phoneautopilot(.debug)/files/llm_decision_eval_report.md`).
 */
@RunWith(AndroidJUnit4::class)
class LlmDecisionBenchmarkDeviceTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class RawCase(
        val id: String,
        val category: String,
        val utterance: String,
        val expectedType: String,
        val expectedTool: String = "",
        val expectedArgs: JsonObject = JsonObject(emptyMap()),
        val source: String = "",
    )

    @Test
    fun realModelDecisionBenchmarkWritesReport() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val cases = loadCases()
        Assume.assumeTrue("골든셋(androidTest assets)을 찾지 못했습니다.", cases.isNotEmpty())

        val engine = IsolatedProcessLlmEngine(targetContext, DefaultDispatcherProvider())
        val promptBuilder = PromptBuilder()
        val parser = LlmDecisionParser(KoreanEnumNormalizer())
        val selector = ToolSelector()
        val evaluator = LlmDecisionEvaluator(parser)
        val now = ZonedDateTime.now(ZoneId.of("Asia/Seoul"))
        val limit = InstrumentationRegistry.getArguments().getString("llmEvalLimit")?.toIntOrNull() ?: DEFAULT_LIMIT
        val candidateCounts = mutableListOf<Int>()

        try {
            // 모델 가중치가 없으면 :llm 프로세스가 JSON을 만들지 못하므로 실측 없이 건너뛴다.
            val warmUp =
                engine.generate(
                    LlmRequest(
                        requestId = "llm-eval-warmup",
                        systemPrompt = "JSON 객체 하나만 출력하세요.",
                        userPrompt = "{\"type\":\"respond\",\"text\":\"준비됨\"} 처럼 인사해줘",
                        allowTools = true,
                    ),
                )
            Assume.assumeTrue(
                "온디바이스 모델 가중치가 없어 LLM 판단 실측을 건너뜁니다(설정에서 모델 다운로드 필요).",
                warmUp.text.contains("{"),
            )

            val planner = PlannerUnderTest { case ->
                // PlannerUnderTest is a plain SAM so host tests stay coroutine-free;
                // bridge to the suspend engine call here.
                runBlocking {
                    planOnce(case, engine, promptBuilder, parser, selector, now, candidateCounts)
                }
            }

            val sample = stratifiedSample(cases, limit)
            val result =
                evaluator.evaluate(
                    cases = sample,
                    planner = planner,
                    mode = "on-device real model (${sample.size}/${cases.size} cases)",
                    modelLabel = KnownModelCatalog.defaultModel.id,
                )
            val avgCandidates = if (candidateCounts.isEmpty()) 0.0 else candidateCounts.average()
            val report = result.toMarkdown(candidateToolCount = avgCandidates)
            val reportFile = File(targetContext.getExternalFilesDir(null), REPORT_FILE_NAME)
            reportFile.parentFile?.mkdirs()
            reportFile.writeText(report, Charsets.UTF_8)
            Log.i(TAG, "llm decision eval: ${result.intentOk}/${result.total} intent, report=${reportFile.absolutePath}")

            assertThat(reportFile.exists()).isTrue()
            assertThat(result.total).isEqualTo(sample.size)
            // 스모크 하한선: 파이프라인이 실제로 동작하는지만 확인하고, 절대 성능은 리포트로 남긴다.
            assertThat(result.intentAccuracy()).isAtLeast(0.5)
        } finally {
            engine.unload()
        }
    }

    /** Mirrors the orchestrator's LLM path: select tools -> prompt -> generate -> parse -> 1 repair. */
    private suspend fun planOnce(
        case: LlmGoldenCase,
        engine: IsolatedProcessLlmEngine,
        promptBuilder: PromptBuilder,
        parser: LlmDecisionParser,
        selector: ToolSelector,
        now: ZonedDateTime,
        candidateCounts: MutableList<Int>,
    ): PlannerAttempt {
        val selection = selector.select(case.utterance)
        candidateCounts += selection.tools.size
        val built = promptBuilder.buildPlanningPrompt(case.utterance, now, tools = selection.tools)
        val raw =
            engine.generate(
                LlmRequest(
                    requestId = "eval-${case.id}",
                    systemPrompt = built.systemPrompt,
                    userPrompt = built.userPrompt,
                    allowTools = true,
                ),
            ).text
        var parse = parser.parseAndValidate(raw)
        var repaired = false
        if (parse is LlmParseResult.Invalid) {
            repaired = true
            val retryBase =
                if (parse.errors.any { it.contains(LlmDecisionParser.UNKNOWN_TOOL_PREFIX) }) {
                    promptBuilder.buildPlanningPrompt(case.utterance, now)
                } else {
                    built
                }
            val repairPrompt = parser.buildRepairPrompt(parse.cleanedInput, parse.errors)
            val repairRaw =
                engine.generate(
                    LlmRequest(
                        requestId = "eval-${case.id}-repair",
                        systemPrompt = retryBase.systemPrompt,
                        userPrompt = "${retryBase.userPrompt}\n\n$repairPrompt",
                        allowTools = true,
                    ),
                ).text
            parse = parser.parseAndValidate(repairRaw)
        }
        return PlannerAttempt(
            rawOutput = raw,
            parse = parse,
            repaired = repaired,
            promptTokens = built.estimatedTokens,
            candidateToolCount = selection.tools.size,
        )
    }

    private fun loadCases(): List<LlmGoldenCase> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val stream = runCatching { assets.open(GOLDEN_ASSET) }.getOrNull() ?: return emptyList()
        return stream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.readLines()
                .filter { it.isNotBlank() }
                .map { line ->
                    val raw = json.decodeFromString(RawCase.serializer(), line.trimStart('\uFEFF'))
                    LlmGoldenCase(
                        id = raw.id,
                        category = raw.category,
                        utterance = raw.utterance,
                        expectedType = raw.expectedType,
                        expectedTool = raw.expectedTool,
                        expectedArgs = raw.expectedArgs,
                        source = raw.source,
                    )
                }
        }
    }

    /** Round-robin across categories so a limited run still covers calendar/task/kakao/no-tool. */
    private fun stratifiedSample(
        cases: List<LlmGoldenCase>,
        limit: Int,
    ): List<LlmGoldenCase> {
        if (limit >= cases.size) return cases
        val byCategory = cases.groupBy { it.category }.toSortedMap()
        val queues = byCategory.values.map { it.toMutableList() }.toMutableList()
        val picked = mutableListOf<LlmGoldenCase>()
        while (picked.size < limit && queues.any { it.isNotEmpty() }) {
            for (queue in queues) {
                if (picked.size >= limit) break
                if (queue.isNotEmpty()) picked += queue.removeAt(0)
            }
        }
        return picked
    }

    companion object {
        private const val TAG = "LlmDecisionEval"
        private const val GOLDEN_ASSET = "llm_decision_golden.jsonl"
        private const val REPORT_FILE_NAME = "llm_decision_eval_report.md"
        private const val DEFAULT_LIMIT = 60
    }
}
