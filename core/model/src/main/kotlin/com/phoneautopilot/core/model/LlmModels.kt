package com.phoneautopilot.core.model

import kotlinx.serialization.Serializable

/**
 * Execution backend for on-device LLM inference.
 */
@Serializable
enum class ModelBackend {
    GPU,
    CPU,
    FALLBACK_DETERMINISTIC,
}

/**
 * Current lifecycle state of the isolated :llm engine.
 */
@Serializable
sealed interface EngineState {
    @Serializable
    data object Unloaded : EngineState

    @Serializable
    data class Loading(val progress: Float) : EngineState

    @Serializable
    data class Ready(val modelName: String, val backend: ModelBackend) : EngineState

    @Serializable
    data class Error(val message: String) : EngineState
}

/**
 * Model loading configuration passed over AIDL to :llm.
 */
@Serializable
data class ModelConfig(
    val modelId: String,
    val modelPath: String,
    val preferredBackend: ModelBackend = ModelBackend.GPU,
    val maxTokens: Int = 2048,
    val temperature: Float = 0.1f,
)

/**
 * Inference request sent from main process to LlmService.
 */
@Serializable
data class LlmRequest(
    val requestId: String,
    val systemPrompt: String,
    val userPrompt: String,
    val temperature: Float = 0.1f,
    val maxOutputTokens: Int = 256,
    val allowTools: Boolean = true,
)

/**
 * Inference response returned by LlmService.
 */
@Serializable
data class LlmResponse(
    val requestId: String,
    val text: String,
    val promptTokens: Int,
    val outputTokens: Int,
    val ttftMs: Long,
    val totalMs: Long,
    val backendUsed: ModelBackend,
)

/**
 * Device benchmark snapshot recorded per model file and backend.
 */
@Serializable
data class ModelBenchmarkResult(
    val modelFileName: String,
    val backend: ModelBackend,
    val coldLoadMs: Long,
    val ttftMs: Long,
    val tokensPerSecond: Double,
    val peakRssMb: Long,
    val measuredAtEpochMs: Long,
)
