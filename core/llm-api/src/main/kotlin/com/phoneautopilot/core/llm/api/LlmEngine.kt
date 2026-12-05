package com.phoneautopilot.core.llm.api

import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.LlmResponse
import com.phoneautopilot.core.model.ModelBenchmarkResult
import com.phoneautopilot.core.model.ModelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-isolated local LLM inference contract (implemented over AIDL to :llm).
 */
interface LlmEngine {
    val state: StateFlow<EngineState>

    suspend fun load(config: ModelConfig)

    /**
     * Generates one response. Cancelling the calling coroutine stops the remote inference (ADR-009).
     *
     * @throws LlmTimeoutException when the remote generation exceeded the client safety deadline.
     * @throws LlmGenerationException when `:llm` reported a generation error.
     */
    suspend fun generate(request: LlmRequest): LlmResponse

    fun stream(request: LlmRequest): Flow<String>

    suspend fun unload()

    suspend fun benchmark(config: ModelConfig): ModelBenchmarkResult
}

/** Raised when the `:llm` process reports that generation could not be completed. */
class LlmGenerationException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Raised when the client-side safety deadline for a single remote generation expired. */
class LlmTimeoutException(
    message: String,
) : Exception(message)
