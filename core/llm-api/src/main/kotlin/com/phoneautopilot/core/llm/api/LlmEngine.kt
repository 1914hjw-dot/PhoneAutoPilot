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

    suspend fun generate(request: LlmRequest): LlmResponse

    fun stream(request: LlmRequest): Flow<String>

    suspend fun unload()

    suspend fun benchmark(config: ModelConfig): ModelBenchmarkResult
}
