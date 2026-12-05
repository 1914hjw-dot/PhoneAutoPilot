package com.phoneautopilot.core.llm.runtime

import android.content.Context
import android.os.Debug
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.LlmResponse
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.ModelBenchmarkResult
import com.phoneautopilot.core.model.ModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.File

/**
 * Wraps the Google AI Edge LiteRT-LM [Engine] inside the isolated `:llm` process with
 * GPU-to-CPU backend fallback and zero-weight deterministic fallback when weights are absent.
 *
 * `Conversation.sendMessageAsync`'s `awaitClose` block is empty in litertlm 0.19.1, so cancelling the
 * collecting coroutine does **not** stop native inference. [generate] therefore calls
 * `Conversation.cancelProcess()` explicitly on cancellation (ADR-009).
 */
class LiteRtLmRunner(
    private val context: Context,
) {
    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private var activeEngine: Engine? = null
    private var activeConfig: ModelConfig? = null
    private var activeBackend: ModelBackend = ModelBackend.FALLBACK_DETERMINISTIC

    @Synchronized
    fun load(config: ModelConfig) {
        val file = File(config.modelPath)
        if (config.modelPath.isBlank() || !file.exists()) {
            activeEngine?.close()
            activeEngine = null
            activeConfig = config
            activeBackend = ModelBackend.FALLBACK_DETERMINISTIC
            updateState(EngineState.Ready("로컬 규칙 폴백 (모델 미설치)", ModelBackend.FALLBACK_DETERMINISTIC))
            return
        }

        if (activeConfig == config && activeEngine != null) return

        updateState(EngineState.Loading(0.1f))
        unload()

        Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
        val cacheDir = File(context.cacheDir, "litertlm_cache").apply { mkdirs() }.absolutePath
        val candidates =
            when (config.preferredBackend) {
                ModelBackend.GPU -> listOf(ModelBackend.GPU to Backend.GPU(), ModelBackend.CPU to Backend.CPU())
                ModelBackend.CPU -> listOf(ModelBackend.CPU to Backend.CPU())
                ModelBackend.FALLBACK_DETERMINISTIC -> emptyList()
            }

        for ((backendEnum, nativeBackend) in candidates) {
            try {
                updateState(EngineState.Loading(0.5f))
                val engineConfig =
                    EngineConfig(
                        modelPath = file.absolutePath,
                        backend = nativeBackend,
                        cacheDir = cacheDir,
                    )
                val engine = Engine(engineConfig)
                engine.initialize()
                activeEngine = engine
                activeConfig = config
                activeBackend = backendEnum
                updateState(EngineState.Ready(file.name, backendEnum))
                return
            } catch (e: Exception) {
                Timber.w(e, "Failed initializing LiteRT-LM with backend=%s; trying fallback", backendEnum)
            }
        }

        activeBackend = ModelBackend.FALLBACK_DETERMINISTIC
        updateState(EngineState.Error("모델 엔진 초기화에 실패해 기본 폴백 모드로 전환합니다."))
    }

    /**
     * Runs one generation to completion ([onToken] receives each streamed chunk) and returns the
     * measured response. Cancelling the calling coroutine cancels native inference.
     */
    suspend fun generate(
        request: LlmRequest,
        onToken: (String) -> Unit = {},
    ): LlmResponse {
        val startMs = System.currentTimeMillis()
        Timber.i("llm/generate/start req=%s backend=%s", request.requestId, activeBackend)
        val engine = activeEngine
        if (engine == null) {
            val out = DeterministicLocalFallback.generate(request.userPrompt, request.allowTools)
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            onToken(out)
            Timber.i("llm/generate/end req=%s ttft=%dms total=%dms backend=%s", request.requestId, elapsed, elapsed, activeBackend)
            return LlmResponse(
                requestId = request.requestId,
                text = out,
                promptTokens = (request.userPrompt.length / 2.2).toInt().coerceAtLeast(1),
                outputTokens = (out.length / 2.2).toInt().coerceAtLeast(1),
                ttftMs = elapsed,
                totalMs = elapsed,
                backendUsed = ModelBackend.FALLBACK_DETERMINISTIC,
            )
        }

        var firstTokenMs = -1L
        val output = StringBuilder()
        val convConfig = ConversationConfig(systemInstruction = Contents.of(request.systemPrompt))
        engine.createConversation(convConfig).use { conversation ->
            try {
                conversation.sendMessageAsync(request.userPrompt).collect { chunk ->
                    val text = chunk.toString()
                    if (firstTokenMs < 0L) {
                        firstTokenMs = System.currentTimeMillis() - startMs
                    }
                    output.append(text)
                    onToken(text)
                }
            } catch (cancelled: CancellationException) {
                // litertlm의 awaitClose가 비어 있어 수집 취소만으로는 네이티브 추론이 멈추지 않는다.
                runCatching { conversation.cancelProcess() }
                Timber.i("llm/generate/native-cancel req=%s", request.requestId)
                throw cancelled
            }
        }
        val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val outText = output.toString()
        val ttft = if (firstTokenMs >= 0L) firstTokenMs else totalMs
        Timber.i(
            "llm/generate/end req=%s ttft=%dms total=%dms outTokens=%d backend=%s",
            request.requestId,
            ttft,
            totalMs,
            (outText.length / 2.2).toInt(),
            activeBackend,
        )
        return LlmResponse(
            requestId = request.requestId,
            text = outText,
            promptTokens = ((request.systemPrompt.length + request.userPrompt.length) / 2.2).toInt().coerceAtLeast(1),
            outputTokens = (outText.length / 2.2).toInt().coerceAtLeast(1),
            ttftMs = ttft,
            totalMs = totalMs,
            backendUsed = activeBackend,
        )
    }

    suspend fun benchmark(config: ModelConfig): ModelBenchmarkResult {
        val loadStart = System.currentTimeMillis()
        load(config)
        val coldLoadMs = (System.currentTimeMillis() - loadStart).coerceAtLeast(1L)

        val probe =
            LlmRequest(
                requestId = "benchmark-${System.currentTimeMillis()}",
                systemPrompt = "JSON만 출력하세요.",
                userPrompt = "내일 오후 3시에 치과 예약 잡아줘",
                maxOutputTokens = 80,
                allowTools = true,
            )
        val response = generate(probe)
        val sec = (response.totalMs - response.ttftMs).coerceAtLeast(1L) / 1000.0
        val tokPerSec = if (sec > 0.0) response.outputTokens / sec else 0.0
        val pssMb = Debug.getPss() / 1024L

        return ModelBenchmarkResult(
            modelFileName = File(config.modelPath).name.ifBlank { "fallback" },
            backend = response.backendUsed,
            coldLoadMs = coldLoadMs,
            ttftMs = response.ttftMs,
            tokensPerSecond = tokPerSec,
            peakRssMb = pssMb,
            measuredAtEpochMs = System.currentTimeMillis(),
        )
    }

    @Synchronized
    fun unload() {
        runCatching { activeEngine?.close() }
        activeEngine = null
        activeConfig = null
        activeBackend = ModelBackend.FALLBACK_DETERMINISTIC
        updateState(EngineState.Unloaded)
    }

    /** Publishes [next] and leaves a backend-visible `engine/state` marker in the logcat. */
    private fun updateState(next: EngineState) {
        _state.value = next
        val detail =
            when (next) {
                is EngineState.Ready -> "Ready(${next.modelName}, ${next.backend})"
                is EngineState.Loading -> "Loading(${next.progress})"
                is EngineState.Error -> "Error(${next.message})"
                EngineState.Unloaded -> "Unloaded"
            }
        Timber.i("engine/state %s", detail)
    }
}
