package com.phoneautopilot.feature.tasks

import com.phoneautopilot.core.agent.Tool
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.TimeResolution
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.UndoSpec
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

private fun schema(name: String): ToolArgsSchema =
    requireNotNull(ToolCatalogSchemas.schemaFor(name)) { "Missing schema: $name" }

class CreateTaskTool @Inject constructor(
    private val taskRepository: TaskRepository,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "task.create"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val title = args["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (title.isEmpty()) return ResolveOutcome.Clarify("할 일 제목을 알려주세요.")

        val dueExpr = args["due_expr"]?.jsonPrimitive?.content?.trim()
        val remindExpr = args["remind_expr"]?.jsonPrimitive?.content?.trim()
        val dueMs = dueExpr?.let { parseToMillis(it) }
        val remindMs = remindExpr?.let { parseToMillis(it) }
        val priority = args["priority"]?.jsonPrimitive?.content?.trim() ?: "normal"
        val listName = args["list_name"]?.jsonPrimitive?.content?.trim() ?: "기본"

        val values = buildMap {
            put("title", title)
            if (dueMs != null) put("dueMs", dueMs.toString())
            if (remindMs != null) put("remindMs", remindMs.toString())
            put("priority", priority)
            put("listName", listName)
        }
        val display = buildMap {
            put("할 일", title)
            if (dueExpr != null) put("마감", taskRepository.formatDueLabel(dueMs))
            put("우선순위", priority)
        }
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, display, editableFields = listOf("title", "priority")),
                risk = baseRisk,
                humanSummary = "'$title' 할 일 등록",
                undo = UndoSpec(name, emptyMap(), "'$title' 할 일 등록 취소"),
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val created = taskRepository.createTask(
            title = v["title"].orEmpty(),
            dueAtEpochMs = v["dueMs"]?.toLongOrNull(),
            dueAllDay = v["dueMs"] != null,
            remindAtEpochMs = v["remindMs"]?.toLongOrNull(),
            priority = v["priority"] ?: "normal",
            listName = v["listName"] ?: "기본",
        )
        return ToolResult.Success(
            data = buildJsonObject {
                put("taskId", created.id)
                put("title", created.title)
                put("summary", proposal.humanSummary)
            },
            userMessage = "'${created.title}' 할 일을 등록했어요.",
        )
    }

    override suspend fun undo(undoParams: Map<String, String>): Boolean {
        val id = undoParams["taskId"]?.toLongOrNull() ?: return false
        return taskRepository.deleteTask(id)
    }

    private fun parseToMillis(expr: String): Long? = when (val r = timeParser.parse(expr, clock.asJavaClock())) {
        is TimeResolution.Instant -> r.epochMillis
        is TimeResolution.AllDay -> r.utcStartMillis
        is TimeResolution.Range -> r.startEpochMillis
        else -> null
    }
}

class QueryTasksTool @Inject constructor(
    private val taskRepository: TaskRepository,
) : Tool {
    override val name: String = "task.query"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val filter = args["filter"]?.jsonPrimitive?.content?.trim() ?: "today"
        val keyword = args["keyword"]?.jsonPrimitive?.content?.trim().orEmpty()
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("filter" to filter, "keyword" to keyword), mapOf("필터" to filter)),
                risk = baseRisk,
                humanSummary = "할 일 조회 ($filter)",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val filter = proposal.resolvedArgs.values["filter"] ?: "all"
        val keyword = proposal.resolvedArgs.values["keyword"]?.takeIf { it.isNotBlank() }
        val items = taskRepository.queryTasks(filter, keyword)
        val msg = if (items.isEmpty()) {
            "해당 조건의 할 일이 없어요."
        } else {
            "할 일 ${items.size}건:\n" + items.take(15).joinToString("\n") {
                val mark = if (it.completedAtEpochMs != null) "✓" else "•"
                "$mark ${it.title} (${taskRepository.formatDueLabel(it.dueAtEpochMs)})"
            }
        }
        return ToolResult.Success(buildJsonObject { put("count", items.size) }, msg)
    }
}

class CompleteTaskTool @Inject constructor(
    private val taskRepository: TaskRepository,
) : Tool {
    override val name: String = "task.complete"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val target = args["target"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (target.isEmpty()) return ResolveOutcome.Clarify("어떤 할 일을 완료할까요?")
        val matches = taskRepository.findMatches(target).filter { it.completedAtEpochMs == null }
        if (matches.isEmpty()) {
            return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$target' 할 일을 찾지 못했어요.")
        }
        if (matches.size > 1 && ctx.clarifierChoice == null) {
            return ResolveOutcome.Clarify("어떤 할 일을 완료 처리할까요?", matches.take(4).map { it.title })
        }
        val chosen = ctx.clarifierChoice?.let { ch -> matches.firstOrNull { it.title == ch } } ?: matches.first()
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("taskId" to chosen.id.toString(), "title" to chosen.title)),
                risk = baseRisk,
                humanSummary = "'${chosen.title}' 할 일 완료",
                undo = UndoSpec(name, mapOf("taskId" to chosen.id.toString()), "'${chosen.title}' 완료 취소"),
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val id = proposal.resolvedArgs.values["taskId"]?.toLongOrNull()
            ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "할 일 ID 오류")
        val title = proposal.resolvedArgs.values["title"].orEmpty()
        val ok = taskRepository.completeTask(id)
        return if (ok) {
            ToolResult.Success(buildJsonObject { put("taskId", id) }, "'$title' 할 일을 완료 처리했어요.")
        } else {
            ToolResult.Failure(ErrorCode.TARGET_NOT_FOUND, "할 일을 완료 처리하지 못했어요.")
        }
    }

    override suspend fun undo(undoParams: Map<String, String>): Boolean {
        val id = undoParams["taskId"]?.toLongOrNull() ?: return false
        return taskRepository.reopenTask(id)
    }
}

class UpdateTaskTool @Inject constructor(
    private val taskRepository: TaskRepository,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "task.update"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R2_LOCAL_MODIFY

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val target = args["target"]?.jsonPrimitive?.content?.trim().orEmpty()
        val changes = args["changes"]?.jsonObject ?: return ResolveOutcome.Clarify("변경할 내용을 알려주세요.")
        val matches = taskRepository.findMatches(target)
        if (matches.isEmpty()) return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$target' 할 일을 찾지 못했어요.")
        val chosen = matches.first()
        val newTitle = changes["title"]?.jsonPrimitive?.content?.trim()
        val newDue = changes["due_expr"]?.jsonPrimitive?.content?.let { expr ->
            when (val r = timeParser.parse(expr, clock.asJavaClock())) {
                is TimeResolution.Instant -> r.epochMillis
                is TimeResolution.AllDay -> r.utcStartMillis
                else -> null
            }
        }
        val newPriority = changes["priority"]?.jsonPrimitive?.content?.trim()
        val values = buildMap {
            put("taskId", chosen.id.toString())
            put("oldTitle", chosen.title)
            if (newTitle != null) put("newTitle", newTitle)
            if (newDue != null) put("newDue", newDue.toString())
            if (newPriority != null) put("newPriority", newPriority)
        }
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, mapOf("대상" to chosen.title), editableFields = listOf("newTitle")),
                risk = baseRisk,
                humanSummary = "'${chosen.title}' 할 일 수정",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val id = v["taskId"]?.toLongOrNull() ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "할 일 ID 오류")
        val ok = taskRepository.updateTask(id, v["newTitle"], v["newDue"]?.toLongOrNull(), v["newPriority"])
        return if (ok) {
            ToolResult.Success(buildJsonObject { put("taskId", id) }, "'${v["oldTitle"]}' 할 일을 수정했어요.")
        } else {
            ToolResult.Failure(ErrorCode.INTERNAL_ERROR, "할 일 수정에 실패했어요.")
        }
    }
}

class DeleteTaskTool @Inject constructor(
    private val taskRepository: TaskRepository,
) : Tool {
    override val name: String = "task.delete"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R2_LOCAL_MODIFY

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val target = args["target"]?.jsonPrimitive?.content?.trim().orEmpty()
        val matches = taskRepository.findMatches(target)
        if (matches.isEmpty()) return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$target' 할 일을 찾지 못했어요.")
        val chosen = matches.first()
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("taskId" to chosen.id.toString(), "title" to chosen.title)),
                risk = baseRisk,
                humanSummary = "'${chosen.title}' 할 일 삭제",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val id = proposal.resolvedArgs.values["taskId"]?.toLongOrNull()
            ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "할 일 ID 오류")
        val title = proposal.resolvedArgs.values["title"].orEmpty()
        return if (taskRepository.deleteTask(id)) {
            ToolResult.Success(buildJsonObject { put("deletedId", id) }, "'$title' 할 일을 삭제했어요.")
        } else {
            ToolResult.Failure(ErrorCode.INTERNAL_ERROR, "할 일을 삭제하지 못했어요.")
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TasksModule {
    @Binds @IntoSet abstract fun bindCreateTask(impl: CreateTaskTool): Tool

    @Binds @IntoSet abstract fun bindQueryTask(impl: QueryTasksTool): Tool

    @Binds @IntoSet abstract fun bindCompleteTask(impl: CompleteTaskTool): Tool

    @Binds @IntoSet abstract fun bindUpdateTask(impl: UpdateTaskTool): Tool

    @Binds @IntoSet abstract fun bindDeleteTask(impl: DeleteTaskTool): Tool
}
