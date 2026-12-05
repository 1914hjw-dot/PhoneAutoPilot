package com.phoneautopilot.core.agent

import com.phoneautopilot.core.model.ModelBackend
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Per-turn stage budgets enforced by [AgentOrchestrator] (Phase 1 of the turn-deadline hardening).
 *
 * - [generationWarnMs]: after this much time in `LLM_PLANNING` the status line tells the user the
 *   model is still generating.
 * - [generationTimeoutMs]: a single `llmEngine.generate` call is cancelled after this long; the
 *   cancellation propagates to `:llm` and stops native inference.
 * - [toolTimeoutMs]: a single tool `execute` is cancelled after this long.
 * - [turnTimeoutMs]: the hard ceiling for a whole turn, including every stage.
 */
data class TurnBudgets(
    val turnTimeoutMs: Long = 90_000L,
    val generationWarnMs: Long = 20_000L,
    val generationTimeoutMs: Long = 45_000L,
    val toolTimeoutMs: Long = 25_000L,
)

/**
 * Aggregate LLM timing recorded for one turn so a device session can be diagnosed after the fact.
 */
data class TurnMetrics(
    val generationCalls: Int = 0,
    val ttftMs: Long = 0L,
    val totalMs: Long = 0L,
    val outputTokens: Int = 0,
    val backend: ModelBackend? = null,
    val repairAttempted: Boolean = false,
)

/**
 * Hilt binding for the default turn budgets.
 */
@Module
@InstallIn(SingletonComponent::class)
object TurnBudgetModule {
    @Provides
    @Singleton
    fun provideTurnBudgets(): TurnBudgets = TurnBudgets()
}
