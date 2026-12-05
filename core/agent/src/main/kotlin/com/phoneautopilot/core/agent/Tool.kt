package com.phoneautopilot.core.agent

import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolResult
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mutable per-turn execution context passed across NLU, tool resolution, policy checks, and execution.
 */
data class TurnContext(
    val turnId: String,
    val startedAtEpochMs: Long,
    val userUtterance: String,
    val inputMode: InputMode,
    var tainted: Boolean = false,
    var r3CountInTurn: Int = 0,
    var stepsUsed: Int = 0,
    val stepBudget: Int = 8,
    val timeoutMs: Long = 90_000L,
    val priorStepResults: MutableMap<String, JsonObject> = mutableMapOf(),
    val clarifierChoice: String? = null,
    /** LLM timing of this turn; filled as generation completes and copied into [AgentUiState]. */
    var metrics: TurnMetrics? = null,
)

/**
 * Executable capability exposed to FastPath and the on-device LLM planner.
 */
interface Tool {
    val name: String
    val description: String
    val argsSchema: ToolArgsSchema
    val baseRisk: RiskLevel

    /** Resolves raw arguments (dates, contact names, targets) without performing side effects. */
    suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome

    /** Executes an already-approved [proposal] and verifies post-conditions. */
    suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult

    /** Optional reversible handler invoked if the user taps Undo within the 5-second window. */
    suspend fun undo(undoParams: Map<String, String>): Boolean = false
}

/**
 * Registry aggregating all Hilt-multibound [Tool] implementations and forbidding name collisions.
 */
@Singleton
class ToolRegistry @Inject constructor(
    tools: Set<@JvmSuppressWildcards Tool>,
) {
    private val map: Map<String, Tool> = buildMap {
        for (tool in tools) {
            require(!containsKey(tool.name)) { "Duplicate tool registration: ${tool.name}" }
            put(tool.name, tool)
        }
    }

    fun get(name: String): Tool? = map[name]
    fun all(): Collection<Tool> = map.values
}
