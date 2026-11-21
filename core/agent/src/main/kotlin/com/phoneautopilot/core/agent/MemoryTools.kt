package com.phoneautopilot.core.agent

import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.UndoSpec
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * Tool `memory.remember`: saves an alias or user preference into encrypted local memory.
 */
class MemoryRememberTool @Inject constructor(
    private val memoryRepository: MemoryRepository,
) : Tool {
    override val name: String = "memory.remember"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val key = args["key"]?.jsonPrimitive?.content?.trim().orEmpty()
        val value = args["value"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (key.isEmpty() || value.isEmpty()) {
            return ResolveOutcome.Clarify("무엇을 어떻게 기억할까요?")
        }
        val values = mapOf("key" to key, "value" to value)
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c_mem_r", name, args),
                resolvedArgs = ResolvedArgs(values = values, displayFields = mapOf("호칭/항목" to key, "대상" to value)),
                risk = baseRisk,
                humanSummary = "'$key' -> '$value' 기억 저장",
                undo = UndoSpec(name, mapOf("key" to key), "'$key' 기억 취소"),
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val key = proposal.resolvedArgs.values["key"].orEmpty()
        val value = proposal.resolvedArgs.values["value"].orEmpty()
        memoryRepository.remember(key, value)
        return ToolResult.Success(
            data = buildJsonObject { put("key", key); put("value", value) },
            userMessage = "'$key'를 '$value'(으)로 기억했어요.",
        )
    }

    override suspend fun undo(undoParams: Map<String, String>): Boolean {
        val key = undoParams["key"] ?: return false
        return memoryRepository.forget(key) > 0
    }
}

/**
 * Tool `memory.forget`: deletes an alias or user preference from local memory.
 */
class MemoryForgetTool @Inject constructor(
    private val memoryRepository: MemoryRepository,
) : Tool {
    override val name: String = "memory.forget"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R2_LOCAL_MODIFY

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val key = args["key"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (key.isEmpty()) return ResolveOutcome.Failure(ErrorCode.INVALID_ARGUMENT, "삭제할 기억 이름을 알려주세요.")
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c_mem_f", name, args),
                resolvedArgs = ResolvedArgs(values = mapOf("key" to key), displayFields = mapOf("삭제할 기억" to key)),
                risk = baseRisk,
                humanSummary = "'$key' 기억 삭제",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val key = proposal.resolvedArgs.values["key"].orEmpty()
        val deleted = memoryRepository.forget(key)
        return if (deleted > 0) {
            ToolResult.Success(buildJsonObject { put("deleted", deleted) }, "'$key' 기억을 지웠어요.")
        } else {
            ToolResult.Failure(ErrorCode.TARGET_NOT_FOUND, "'$key'에 대한 기억을 찾지 못했어요.")
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MemoryToolsModule {
    @Binds @IntoSet abstract fun bindRememberTool(impl: MemoryRememberTool): Tool

    @Binds @IntoSet abstract fun bindForgetTool(impl: MemoryForgetTool): Tool
}
