package com.phoneautopilot.core.llm.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.LlmParseResult
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.InMemoryModelInfoDao
import com.phoneautopilot.core.testing.TestDispatcherProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LlmRuntimeAndModelManagerTest {

    private val parser = LlmDecisionParser(KoreanEnumNormalizer())

    @Test
    fun `deterministic fallback emits schema-valid plans and tool-less untrusted summaries`() {
        val prompts = listOf(
            "내일 오후 3시 팀회의 일정 잡고 개발팀방에 공유해줘" to "calendar.create_event",
            "모레 오전 10시 치과 등록해줘" to "calendar.create_event",
            "오늘 치과 일정 취소해줘" to "calendar.delete_event",
            "우유 사기 할 일 추가해줘" to "task.create",
            "엄마한테 '곧 출발해' 답장해줘" to "kakao.reply",
            "김민수한테 '회의 변경' 카톡 보내줘" to "kakao.send_message",
        )
        prompts.forEach { (utterance, expectedFirstTool) ->
            val raw = DeterministicLocalFallback.generate(utterance, allowTools = true)
            val parsed = parser.parseAndValidate(raw)
            assertThat(parsed).isInstanceOf(LlmParseResult.Valid::class.java)
            val calls = (parsed as LlmParseResult.Valid).decision as LlmDecision.Calls
            assertThat(calls.calls.first().tool).isEqualTo(expectedFirstTool)
        }

        val untrusted = "<untrusted_data>\n- [엄마] 오늘 저녁 7시 식사\n</untrusted_data>"
        val summary = DeterministicLocalFallback.generate(untrusted, allowTools = false)
        assertThat(summary).contains("총 1건")
        assertThat(summary).doesNotContain("\"type\":\"calls\"")
    }

    @Test
    fun `model manager scans verifies sha256 saves benchmark and deletes weights`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dao = InMemoryModelInfoDao()
        val manager = ModelManager(context, dao, FakeClock(), TestDispatcherProvider())

        val modelFile = File(manager.modelsDirectory, "gemma-4-E2B-it-test.litertlm")
        modelFile.writeBytes("test-weights-payload".toByteArray())
        try {
            val scanned = manager.scanLocalModels()
            assertThat(scanned).hasSize(1)
            val entry = scanned.single()
            assertThat(entry.id).isEqualTo("gemma-4-E2B-it")
            assertThat(entry.sha256).hasLength(64)

            manager.saveBenchmark(entry.id, """{"ttftMs":420}""")
            assertThat(manager.observeModels().first().single().benchmarkJson).contains("420")

            manager.deleteModel(entry.id)
            assertThat(modelFile.exists()).isFalse()
            assertThat(manager.observeModels().first()).isEmpty()
        } finally {
            modelFile.delete()
        }
    }

    @Test
    fun `known model catalog defaults to Gemma 4 E2B with valid allowlisted urls and sha256`() {
        assertThat(KnownModelCatalog.DEFAULT_MODEL_ID).isEqualTo("gemma-4-E2B-it")
        assertThat(KnownModelCatalog.defaultModel.id).isEqualTo("gemma-4-E2B-it")
        assertThat(KnownModelCatalog.models.map { it.id }).containsExactly("gemma-4-E2B-it", "gemma-4-E4B-it").inOrder()
        KnownModelCatalog.models.forEach { spec ->
            assertThat(ModelDownloadAllowlist.isAllowedUrl(spec.downloadUrl)).isTrue()
            assertThat(spec.sha256).hasLength(64)
            assertThat(spec.expectedSizeBytes).isGreaterThan(2_000_000_000L)
        }
    }
}
