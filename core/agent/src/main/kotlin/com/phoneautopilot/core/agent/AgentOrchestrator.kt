package com.phoneautopilot.core.agent

import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.AuditDecision
import com.phoneautopilot.core.model.AuditResultStatus
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.PolicyDecision
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.nlu.ConfirmReply
import com.phoneautopilot.core.nlu.ConfirmReplyClassifier
import com.phoneautopilot.core.nlu.FastPathRouter
import com.phoneautopilot.core.policy.PolicyEngine
import com.phoneautopilot.core.policy.PolicyEvalContext
import com.phoneautopilot.core.prompt.HistoryTurnSnippet
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.LlmParseResult
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rich card data emitted for display in the chat timeline or overlay.
 */
data class TurnResultCard(
    val toolName: String,
    val title: String,
    val subtitle: String,
    val deepLinkUri: String? = null,
)

/**
 * Confirmation payload awaiting explicit user approval in the Confirmation Card UI.
 */
data class PendingConfirmation(
    val turnId: String,
    val proposals: List<ActionProposal>,
    val reason: String,
    val remainingCalls: List<ToolCall>,
)

/**
 * Time-bounded undo banner shown after R1 creation when `ALLOW_WITH_5S_UNDO` is active.
 */
data class UndoBanner(
    val undoId: Long,
    val summary: String,
    val expiresAtEpochMs: Long,
)

/**
 * Snapshot of the orchestrator state observed by Chat and Overlay ViewModels.
 */
data class AgentUiState(
    val turnState: TurnState = TurnState.IDLE,
    val statusMessage: String = "",
    val clarifyQuestion: LlmDecision.Clarify? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val activeUndoBanner: UndoBanner? = null,
    val lastAssistantText: String = "",
    val lastCards: List<TurnResultCard> = emptyList(),
)

/**
 * Central ReAct turn state machine routing user utterances through FastPath / LLM planning,
 * deterministic argument resolution, [PolicyEngine] gating, execution, verification, and audit logging.
 */
@Singleton
class AgentOrchestrator @Inject constructor(
    private val fastPathRouter: FastPathRouter,
    private val promptBuilder: PromptBuilder,
    private val llmEngine: LlmEngine,
    private val llmDecisionParser: LlmDecisionParser,
    private val confirmReplyClassifier: ConfirmReplyClassifier,
    private val toolRegistry: ToolRegistry,
    private val policyEngine: PolicyEngine,
    private val auditRepository: AuditRepository,
    private val memoryRepository: MemoryRepository,
    private val undoManager: UndoManager,
    private val settingsRepository: SettingsRepository,
    private val deviceStateProvider: DeviceStateProvider,
    private val conversationTurnDao: ConversationTurnDao,
    private val toolSelector: ToolSelector,
    private val clock: AppClock,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _uiState = MutableStateFlow(AgentUiState())
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private var activeContext: TurnContext? = null
    private var pausedClarifyCalls: List<ToolCall>? = null

    /** Processes a fresh user command in text or voice mode. */
    suspend fun submitUtterance(utterance: String, mode: InputMode = InputMode.TEXT): AgentUiState {
        val text = utterance.trim()
        if (text.isEmpty()) return _uiState.value

        val ctx = TurnContext(
            turnId = UUID.randomUUID().toString(),
            startedAtEpochMs = clock.nowMillis(),
            userUtterance = text,
            inputMode = mode,
        )
        activeContext = ctx
        pausedClarifyCalls = null
        _uiState.value = AgentUiState(turnState = TurnState.UNDERSTANDING, statusMessage = "명령을 이해하고 있어요...")

        val completed = withTimeoutOrNull(ctx.timeoutMs) {
            val fast = fastPathRouter.route(text)
            if (fast != null && fast.confidence >= 0.9) {
                _uiState.value = _uiState.value.copy(turnState = TurnState.FAST_PATH)
                processCalls(fast.calls, ctx)
            } else {
                planAndProcessWithLlm(text, ctx)
            }
        }
        if (completed == null) {
            finishTurn(ctx, ErrorCode.TIMEOUT.userMessageKo, emptyList(), "TIMEOUT")
        }
        return _uiState.value
    }

    /** Handles a spoken/typed reply while awaiting clarification or confirmation. */
    suspend fun submitFollowUpReply(reply: String): AgentUiState {
        val current = _uiState.value
        val ctx = activeContext ?: return submitUtterance(reply)

        if (current.turnState == TurnState.AWAITING_CONFIRMATION) {
            return when (val classified = confirmReplyClassifier.classify(reply)) {
                ConfirmReply.Approve -> confirmPending(editedValues = emptyMap())
                ConfirmReply.Cancel -> cancelPending()
                is ConfirmReply.Modify -> {
                    val combined = "${ctx.userUtterance} (수정 요청: ${classified.instruction})"
                    submitUtterance(combined, ctx.inputMode)
                }
            }
        }
        if (current.turnState == TurnState.CLARIFYING) {
            val updatedCtx = ctx.copy(clarifierChoice = reply.trim())
            activeContext = updatedCtx
            val calls = pausedClarifyCalls
            if (calls != null) {
                pausedClarifyCalls = null
                processCalls(calls, updatedCtx)
                return _uiState.value
            }
            return submitUtterance("${ctx.userUtterance} (${reply.trim()})", ctx.inputMode)
        }
        return submitUtterance(reply, ctx.inputMode)
    }

    /** Approves pending R2/R3/tainted proposals, applying any edits made on the confirmation card. */
    suspend fun confirmPending(editedValues: Map<String, String> = emptyMap()): AgentUiState {
        val pending = _uiState.value.pendingConfirmation ?: return _uiState.value
        val ctx = activeContext ?: return _uiState.value

        val updatedProposals = pending.proposals.map { proposal ->
            if (editedValues.isEmpty()) {
                proposal
            } else {
                val merged = proposal.resolvedArgs.values + editedValues
                val newMsg = editedValues["message"]
                val newSummary = if (newMsg != null) {
                    proposal.humanSummary.replace(proposal.resolvedArgs.values["message"].orEmpty(), newMsg)
                } else {
                    proposal.humanSummary
                }
                proposal.copy(
                    resolvedArgs = proposal.resolvedArgs.copy(values = merged),
                    humanSummary = newSummary,
                )
            }
        }

        _uiState.value = _uiState.value.copy(
            turnState = TurnState.EXECUTING,
            pendingConfirmation = null,
            statusMessage = "실행 중이에요...",
        )

        val messages = mutableListOf<String>()
        val cards = mutableListOf<TurnResultCard>()
        var allSucceeded = true

        for (proposal in updatedProposals) {
            val res = executeProposal(proposal, ctx, AuditDecision.CONFIRMED, allowUndo = false)
            messages += res.first
            res.second?.let { cards += it }
            if (!res.third) {
                allSucceeded = false
                break
            }
        }

        if (allSucceeded && pending.remainingCalls.isNotEmpty()) {
            val rem = processCalls(pending.remainingCalls, ctx, priorMessages = messages, priorCards = cards)
            return rem
        }
        finishTurn(ctx, messages.joinToString("\n"), cards, if (allSucceeded) "SUCCESS" else "PARTIAL_OR_FAIL")
        return _uiState.value
    }

    /** Cancels pending confirmation safely without side effects. */
    suspend fun cancelPending(): AgentUiState {
        val pending = _uiState.value.pendingConfirmation ?: return _uiState.value
        val ctx = activeContext
        for (proposal in pending.proposals) {
            auditRepository.record(
                turnId = pending.turnId,
                tool = proposal.call.tool,
                risk = proposal.risk,
                summary = proposal.humanSummary,
                argsJson = proposal.call.args.toString(),
                decision = AuditDecision.DENIED,
                result = AuditResultStatus.CANCELLED,
            )
        }
        if (ctx != null) {
            finishTurn(ctx, "요청을 취소했어요.", emptyList(), "CANCELLED")
        } else {
            _uiState.value = AgentUiState(turnState = TurnState.IDLE, lastAssistantText = "요청을 취소했어요.")
        }
        return _uiState.value
    }

    /** Executes an active 5-second undo banner if not yet expired. */
    suspend fun triggerUndo(): String {
        val banner = _uiState.value.activeUndoBanner ?: return "되돌릴 작업이 없어요."
        val ok = undoManager.executeUndo(banner.undoId)
        _uiState.value = _uiState.value.copy(activeUndoBanner = null)
        return if (ok) "방금 등록한 작업을 취소했어요." else "취소 가능한 시간이 지났어요."
    }

    private suspend fun planAndProcessWithLlm(text: String, ctx: TurnContext) {
        _uiState.value = _uiState.value.copy(turnState = TurnState.LLM_PLANNING, statusMessage = "계획을 세우고 있어요...")
        val memories = memoryRepository.findRelevantForPrompt(text, limit = 5)
        val history = conversationTurnDao.getRecent(3).reversed().map {
            HistoryTurnSnippet(userText = it.inputText, assistantText = it.responseText)
        }
        // 결정적 카테고리 선택으로 프롬프트에 넣을 도구 부분집합을 정한다(불확실하면 전체 카탈로그).
        val selection = toolSelector.select(text)
        Timber.d(
            "tool selection: categories=%s tools=%d/%d uncertain=%s padded=%s",
            selection.categories.joinToString(",") { it.name },
            selection.tools.size,
            ToolCatalogSchemas.all.size,
            selection.uncertain,
            selection.padded,
        )
        val built = promptBuilder.buildPlanningPrompt(text, clock.nowZoned(), memories, history, selection.tools)
        val rawResponse = llmEngine.generate(
            LlmRequest(
                requestId = ctx.turnId,
                systemPrompt = built.systemPrompt,
                userPrompt = built.userPrompt,
                allowTools = true,
            ),
        )

        var parsed = llmDecisionParser.parseAndValidate(rawResponse.text)
        if (parsed is LlmParseResult.Invalid) {
            // 모델이 이번 턴에 렌더링되지 않은 도구를 골랐다면 전체 카탈로그로 한 번 더 기회를 준다.
            val retryBase = if (parsed.errors.any { it.contains(LlmDecisionParser.UNKNOWN_TOOL_PREFIX) }) {
                promptBuilder.buildPlanningPrompt(text, clock.nowZoned(), memories, history)
            } else {
                built
            }
            val repairPrompt = llmDecisionParser.buildRepairPrompt(parsed.cleanedInput, parsed.errors)
            val retryResponse = llmEngine.generate(
                LlmRequest(
                    requestId = "${ctx.turnId}-repair",
                    systemPrompt = retryBase.systemPrompt,
                    userPrompt = "${retryBase.userPrompt}\n\n$repairPrompt",
                    allowTools = true,
                ),
            )
            parsed = llmDecisionParser.parseAndValidate(retryResponse.text)
        }

        when (parsed) {
            is LlmParseResult.Invalid -> {
                finishTurn(ctx, "명령을 정확히 이해하지 못했어요. 조금 다르게 말씀해 주세요.", emptyList(), "PARSE_FAIL")
            }
            is LlmParseResult.Valid -> when (val decision = parsed.decision) {
                is LlmDecision.Respond -> finishTurn(ctx, decision.text, emptyList(), "RESPOND")
                is LlmDecision.Clarify -> {
                    _uiState.value = _uiState.value.copy(
                        turnState = TurnState.CLARIFYING,
                        clarifyQuestion = decision,
                        lastAssistantText = decision.question,
                    )
                }
                is LlmDecision.Calls -> processCalls(decision.calls, ctx, decisionJson = json.encodeToString(decision))
            }
        }
    }

    private suspend fun processCalls(
        calls: List<ToolCall>,
        ctx: TurnContext,
        decisionJson: String? = null,
        priorMessages: List<String> = emptyList(),
        priorCards: List<TurnResultCard> = emptyList(),
    ): AgentUiState {
        val messages = priorMessages.toMutableList()
        val cards = priorCards.toMutableList()
        val settings = settingsRepository.current()
        val r3LastMin = auditRepository.countSuccessfulR3LastMinute()

        for ((index, rawCall) in calls.withIndex()) {
            if (ctx.stepsUsed >= ctx.stepBudget) {
                finishTurn(ctx, ErrorCode.TIMEOUT.userMessageKo, cards, "STEP_BUDGET_EXCEEDED", decisionJson)
                return _uiState.value
            }
            ctx.stepsUsed++

            val call = substituteDependencies(rawCall, ctx.priorStepResults)
            val tool = toolRegistry.get(call.tool)
            if (tool == null) {
                finishTurn(ctx, "지원하지 않는 기능이에요: ${call.tool}", cards, "UNKNOWN_TOOL", decisionJson)
                return _uiState.value
            }

            if (ToolCatalogSchemas.schemaFor(call.tool)?.isUntrustedSource == true) {
                ctx.tainted = true
            }

            _uiState.value = _uiState.value.copy(turnState = TurnState.RESOLVING)
            when (val outcome = tool.resolve(call.args, ctx)) {
                is ResolveOutcome.Clarify -> {
                    pausedClarifyCalls = calls.drop(index)
                    _uiState.value = _uiState.value.copy(
                        turnState = TurnState.CLARIFYING,
                        clarifyQuestion = LlmDecision.Clarify(outcome.question, outcome.options),
                        lastAssistantText = outcome.question,
                    )
                    return _uiState.value
                }
                is ResolveOutcome.Failure -> {
                    finishTurn(ctx, outcome.message, cards, outcome.code.name, decisionJson)
                    return _uiState.value
                }
                is ResolveOutcome.Ready -> {
                    val shouldContinue = handleReadyProposal(
                        proposal = outcome.proposal,
                        ctx = ctx,
                        settings = settings,
                        r3LastMin = r3LastMin,
                        remainingCalls = calls.drop(index + 1),
                        decisionJson = decisionJson,
                        messages = messages,
                        cards = cards,
                    )
                    if (!shouldContinue) return _uiState.value
                }
            }
        }

        finishTurn(ctx, messages.joinToString("\n"), cards, "SUCCESS", decisionJson)
        return _uiState.value
    }

    private suspend fun handleReadyProposal(
        proposal: ActionProposal,
        ctx: TurnContext,
        settings: com.phoneautopilot.core.datastore.UserSettings,
        r3LastMin: Int,
        remainingCalls: List<ToolCall>,
        decisionJson: String?,
        messages: MutableList<String>,
        cards: MutableList<TurnResultCard>,
    ): Boolean {
        _uiState.value = _uiState.value.copy(turnState = TurnState.POLICY_CHECK)
        val evalCtx = PolicyEvalContext(
            turnId = ctx.turnId,
            userUtterance = ctx.userUtterance,
            tainted = ctx.tainted,
            r3CountInTurn = ctx.r3CountInTurn,
            r3CountLastMinute = r3LastMin,
            isScreenLocked = deviceStateProvider.isScreenLocked(),
            settings = settings,
        )
        when (val policy = policyEngine.evaluate(proposal, evalCtx)) {
            is PolicyDecision.Deny -> {
                auditRepository.record(
                    turnId = ctx.turnId,
                    tool = proposal.call.tool,
                    risk = proposal.risk,
                    summary = proposal.humanSummary,
                    argsJson = proposal.call.args.toString(),
                    decision = AuditDecision.DENIED,
                    result = AuditResultStatus.FAIL,
                    errorCode = ErrorCode.POLICY_DENIED,
                )
                finishTurn(ctx, policy.reason, cards, "POLICY_DENIED", decisionJson)
                return false
            }
            is PolicyDecision.RequireConfirmation -> {
                _uiState.value = _uiState.value.copy(
                    turnState = TurnState.AWAITING_CONFIRMATION,
                    pendingConfirmation = PendingConfirmation(
                        turnId = ctx.turnId,
                        proposals = listOf(proposal),
                        reason = policy.reason,
                        remainingCalls = remainingCalls,
                    ),
                    lastAssistantText = policy.reason,
                )
                return false
            }
            PolicyDecision.Allow, is PolicyDecision.AllowWithUndo -> {
                val allowUndo = policy is PolicyDecision.AllowWithUndo
                val res = executeProposal(proposal, ctx, AuditDecision.AUTO, allowUndo = allowUndo)
                messages += res.first
                res.second?.let { cards += it }
                if (!res.third) {
                    finishTurn(ctx, messages.joinToString("\n"), cards, "EXEC_FAIL", decisionJson)
                    return false
                }
                return true
            }
        }
    }

    private suspend fun executeProposal(
        proposal: ActionProposal,
        ctx: TurnContext,
        decision: AuditDecision,
        allowUndo: Boolean,
    ): Triple<String, TurnResultCard?, Boolean> {
        val tool = toolRegistry.get(proposal.call.tool)
            ?: return Triple(ErrorCode.INTERNAL_ERROR.userMessageKo, null, false)
        _uiState.value = _uiState.value.copy(turnState = TurnState.EXECUTING)
        val result = tool.execute(proposal, ctx)
        _uiState.value = _uiState.value.copy(turnState = TurnState.VERIFYING)

        return when (result) {
            is ToolResult.Success -> {
                ctx.priorStepResults[proposal.call.id] = result.data
                if (proposal.risk == RiskLevel.R3_EXTERNAL_SEND) {
                    ctx.r3CountInTurn++
                }
                val auditId = auditRepository.record(
                    turnId = ctx.turnId,
                    tool = proposal.call.tool,
                    risk = proposal.risk,
                    summary = proposal.humanSummary,
                    argsJson = proposal.call.args.toString(),
                    decision = decision,
                    result = AuditResultStatus.SUCCESS,
                )
                if (allowUndo && proposal.undo != null) {
                    val resultExtras = result.data.entries.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.content?.let { k to it }
                    }.toMap()
                    val enrichedUndo = proposal.undo!!.copy(undoParams = proposal.undo!!.undoParams + resultExtras)
                    val undoId = undoManager.register(auditId, enrichedUndo)
                    _uiState.value = _uiState.value.copy(
                        activeUndoBanner = UndoBanner(
                            undoId = undoId,
                            summary = enrichedUndo.summary,
                            expiresAtEpochMs = clock.nowMillis() + 5_000L,
                        ),
                    )
                }
                val card = TurnResultCard(
                    toolName = proposal.call.tool,
                    title = proposal.humanSummary,
                    subtitle = result.userMessage,
                    deepLinkUri = result.deepLinkUri,
                )
                Triple(result.userMessage, card, true)
            }
            is ToolResult.NeedsUserAction -> {
                auditRepository.record(
                    turnId = ctx.turnId,
                    tool = proposal.call.tool,
                    risk = proposal.risk,
                    summary = proposal.humanSummary,
                    argsJson = proposal.call.args.toString(),
                    decision = decision,
                    result = AuditResultStatus.HANDOFF,
                )
                Triple(result.message, null, false)
            }
            is ToolResult.Failure -> {
                auditRepository.record(
                    turnId = ctx.turnId,
                    tool = proposal.call.tool,
                    risk = proposal.risk,
                    summary = proposal.humanSummary,
                    argsJson = proposal.call.args.toString(),
                    decision = decision,
                    result = AuditResultStatus.FAIL,
                    errorCode = result.code,
                )
                Triple(result.message, null, false)
            }
        }
    }

    private fun substituteDependencies(call: ToolCall, priorResults: Map<String, JsonObject>): ToolCall {
        if (call.dependsOn.isEmpty() || priorResults.isEmpty()) return call
        val updatedArgs = buildJsonObject {
            for ((k, v) in call.args) {
                if (v is JsonPrimitive && v.isString) {
                    var str = v.content
                    for (depId in call.dependsOn) {
                        val depObj = priorResults[depId] ?: continue
                        for ((dk, dv) in depObj) {
                            val token = "${'$'}$depId.$dk"
                            if (str.contains(token) && dv is JsonPrimitive) {
                                str = str.replace(token, dv.content)
                            }
                        }
                    }
                    put(k, JsonPrimitive(str))
                } else {
                    put(k, v)
                }
            }
        }
        return call.copy(args = updatedArgs)
    }

    private suspend fun finishTurn(
        ctx: TurnContext,
        responseText: String,
        cards: List<TurnResultCard>,
        status: String,
        decisionJson: String? = null,
    ) {
        conversationTurnDao.upsert(
            ConversationTurnEntity(
                id = ctx.turnId,
                startedAtEpochMs = ctx.startedAtEpochMs,
                inputText = ctx.userUtterance,
                inputMode = ctx.inputMode.name,
                decisionJson = decisionJson,
                status = status,
                responseText = responseText,
                tainted = ctx.tainted,
            ),
        )
        _uiState.value = _uiState.value.copy(
            turnState = TurnState.IDLE,
            statusMessage = "",
            clarifyQuestion = null,
            pendingConfirmation = null,
            lastAssistantText = responseText,
            lastCards = cards,
        )
    }
}
