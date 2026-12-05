package com.phoneautopilot.core.agent

import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.llm.api.LlmTimeoutException
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.AuditDecision
import com.phoneautopilot.core.model.AuditResultStatus
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.LlmResponse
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    /** Wall-clock start of the current turn, used by the chat UI for the "생각 중 · n초" counter. */
    val turnStartedAtEpochMs: Long = 0L,
    /** LLM timing recorded for the last completed turn (null when no generation ran). */
    val lastTurnMetrics: TurnMetrics? = null,
)

/**
 * Central ReAct turn state machine routing user utterances through FastPath / LLM planning,
 * deterministic argument resolution, [PolicyEngine] gating, execution, verification, and audit logging.
 *
 * Stage budgets from [budgets] are enforced here: each generation and each tool execution is bounded
 * and cancelling the calling coroutine stops the remote `:llm` inference (ADR-009).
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
    private val budgets: TurnBudgets = TurnBudgets(),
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
        _uiState.value = AgentUiState(
            turnState = TurnState.UNDERSTANDING,
            statusMessage = "명령을 이해하고 있어요...",
            turnStartedAtEpochMs = ctx.startedAtEpochMs,
        )
        Timber.i("turn/start turn=%s mode=%s chars=%d", shortId(ctx), mode.name, text.length)
        Timber.i("turn/stage UNDERSTANDING turn=%s +0ms", shortId(ctx))

        val completed = try {
            withTimeoutOrNull(budgets.turnTimeoutMs) {
                val fast = fastPathRouter.route(text)
                if (fast != null && fast.confidence >= 0.9) {
                    enterStage(ctx, TurnState.FAST_PATH, "바로 실행할 수 있는 명령이에요.")
                    processCalls(fast.calls, ctx)
                } else {
                    planAndProcessWithLlm(text, ctx)
                }
            }
        } catch (cancelled: CancellationException) {
            // 사용자가 "그만"을 누르거나 화면이 사라져 턴 코루틴이 취소된 경우.
            withContext(NonCancellable) {
                finishTurn(ctx, CANCELED_MESSAGE, emptyList(), "CANCELLED")
            }
            throw cancelled
        }
        if (completed == null) {
            finishTurn(ctx, ErrorCode.TIMEOUT.userMessageKo, emptyList(), "TURN_TIMEOUT")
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

        enterStage(ctx, TurnState.EXECUTING, "실행 중이에요...", keepPending = false)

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
        enterStage(ctx, TurnState.LLM_PLANNING, "계획을 세우고 있어요...")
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
        var parsed = generateAndParse(built.systemPrompt, built.userPrompt, ctx.turnId, ctx, "plan") ?: return
        if (parsed is LlmParseResult.Invalid) {
            // 모델이 이번 턴에 렌더링되지 않은 도구를 골랐다면 전체 카탈로그로 한 번 더 기회를 준다.
            val retryBase = if (parsed.errors.any { it.contains(LlmDecisionParser.UNKNOWN_TOOL_PREFIX) }) {
                promptBuilder.buildPlanningPrompt(text, clock.nowZoned(), memories, history)
            } else {
                built
            }
            val repairPrompt = llmDecisionParser.buildRepairPrompt(parsed.cleanedInput, parsed.errors)
            ctx.metrics = (ctx.metrics ?: TurnMetrics()).copy(repairAttempted = true)
            parsed = generateAndParse(
                retryBase.systemPrompt,
                "${retryBase.userPrompt}\n\n$repairPrompt",
                "${ctx.turnId}-repair",
                ctx,
                "repair",
            ) ?: return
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
                    Timber.i("turn/stage CLARIFYING turn=%s +%dms", shortId(ctx), elapsedMs(ctx))
                }
                is LlmDecision.Calls -> processCalls(decision.calls, ctx, decisionJson = json.encodeToString(decision))
            }
        }
    }

    /**
     * Dispatches one budgeted generation and parses the decision. Finishes the turn and returns null
     * when the budget expires or the engine fails, so callers simply `return` (P12-4).
     */
    private suspend fun generateAndParse(
        systemPrompt: String,
        userPrompt: String,
        requestId: String,
        ctx: TurnContext,
        reason: String,
    ): LlmParseResult? {
        Timber.i("llm/generate/dispatch turn=%s req=%s reason=%s", shortId(ctx), requestId, reason)
        val request = LlmRequest(
            requestId = requestId,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxOutputTokens = GENERATION_MAX_OUTPUT_TOKENS,
            allowTools = true,
        )
        val response = when (val generation = generateWithBudget(request, ctx)) {
            GenerationOutcome.TimedOut -> {
                finishTurn(ctx, ErrorCode.TIMEOUT.userMessageKo, emptyList(), timeoutStatus(reason))
                return null
            }
            GenerationOutcome.Failed -> {
                finishTurn(ctx, ErrorCode.INTERNAL_ERROR.userMessageKo, emptyList(), errorStatus(reason))
                return null
            }
            is GenerationOutcome.Ok -> {
                recordGeneration(ctx, generation.response)
                generation.response
            }
        }
        return llmDecisionParser.parseAndValidate(response.text)
    }

    private fun timeoutStatus(reason: String): String = if (reason == "plan") "GENERATION_TIMEOUT" else "GENERATION_TIMEOUT_REPAIR"

    private fun errorStatus(reason: String): String = if (reason == "plan") "LLM_ERROR" else "LLM_ERROR_REPAIR"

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

            enterStage(ctx, TurnState.RESOLVING, "대상과 인자를 확인하고 있어요...")
            when (val outcome = tool.resolve(call.args, ctx)) {
                is ResolveOutcome.Clarify -> {
                    pausedClarifyCalls = calls.drop(index)
                    _uiState.value = _uiState.value.copy(
                        turnState = TurnState.CLARIFYING,
                        clarifyQuestion = LlmDecision.Clarify(outcome.question, outcome.options),
                        lastAssistantText = outcome.question,
                    )
                    Timber.i("turn/stage CLARIFYING turn=%s +%dms", shortId(ctx), elapsedMs(ctx))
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
        enterStage(ctx, TurnState.POLICY_CHECK, "안전 정책을 확인하고 있어요...")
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
        enterStage(ctx, TurnState.EXECUTING, "실행 중이에요...")
        val toolStartMs = clock.nowMillis()
        val result = withTimeoutOrNull(budgets.toolTimeoutMs) { tool.execute(proposal, ctx) }
            ?: ToolResult.Failure(
                ErrorCode.TIMEOUT,
                "도구 실행이 ${budgets.toolTimeoutMs / 1000}초를 넘어 안전하게 중단했어요.",
            )
        Timber.i(
            "tool/execute %s turn=%s +%dms timedOut=%s",
            proposal.call.tool,
            shortId(ctx),
            (clock.nowMillis() - toolStartMs).coerceAtLeast(0L),
            result is ToolResult.Failure && result.code == ErrorCode.TIMEOUT,
        )
        enterStage(ctx, TurnState.VERIFYING, "결과를 확인하고 있어요...")

        return when (result) {
            is ToolResult.Success -> {
                ctx.priorStepResults[proposal.call.id] = result.data
                if (proposal.risk == RiskLevel.R3_EXTERNAL_SEND) {
                    ctx.r3CountInTurn++
                }
                val auditId = recordToolAudit(proposal, ctx, decision, AuditResultStatus.SUCCESS)
                if (allowUndo && proposal.undo != null) {
                    registerUndo(auditId, proposal, result, ctx)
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
                recordToolAudit(proposal, ctx, decision, AuditResultStatus.HANDOFF)
                Triple(result.message, null, false)
            }
            is ToolResult.Failure -> {
                recordToolAudit(proposal, ctx, decision, AuditResultStatus.FAIL, result.code)
                Triple(result.message, null, false)
            }
        }
    }

    private suspend fun recordToolAudit(
        proposal: ActionProposal,
        ctx: TurnContext,
        decision: AuditDecision,
        result: AuditResultStatus,
        errorCode: ErrorCode? = null,
    ): Long =
        auditRepository.record(
            turnId = ctx.turnId,
            tool = proposal.call.tool,
            risk = proposal.risk,
            summary = proposal.humanSummary,
            argsJson = proposal.call.args.toString(),
            decision = decision,
            result = result,
            errorCode = errorCode,
        )

    private suspend fun registerUndo(
        auditId: Long,
        proposal: ActionProposal,
        result: ToolResult.Success,
        ctx: TurnContext,
    ) {
        val resultJson =
            result.data.entries.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.content?.let { key to it }
            }.toMap()
        val undo = proposal.undo ?: return
        val enrichedUndo = undo.copy(undoParams = undo.undoParams + resultJson)
        val undoId = undoManager.register(auditId, enrichedUndo)
        _uiState.value = _uiState.value.copy(
            activeUndoBanner = UndoBanner(
                undoId = undoId,
                summary = enrichedUndo.summary,
                expiresAtEpochMs = clock.nowMillis() + 5_000L,
            ),
        )
        Timber.i("tool/undo-registered turn=%s tool=%s", shortId(ctx), proposal.call.tool)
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
            lastTurnMetrics = ctx.metrics,
        )
        Timber.i("turn/end turn=%s status=%s +%dms", shortId(ctx), status, elapsedMs(ctx))
        ctx.metrics?.let { metrics ->
            Timber.i(
                "turn/metrics turn=%s calls=%d ttft=%dms total=%dms outTokens=%d backend=%s repair=%s",
                shortId(ctx),
                metrics.generationCalls,
                metrics.ttftMs,
                metrics.totalMs,
                metrics.outputTokens,
                metrics.backend,
                metrics.repairAttempted,
            )
        }
    }

    private suspend fun generateWithBudget(
        request: LlmRequest,
        ctx: TurnContext,
    ): GenerationOutcome =
        coroutineScope {
            val limit = minOf(budgets.generationTimeoutMs, remainingTurnMs(ctx)).coerceAtLeast(1L)
            val warnJob = launch {
                delay(minOf(budgets.generationWarnMs, limit))
                if (budgets.generationWarnMs <= limit) {
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "아직 생성 중이에요 · ${budgets.generationWarnMs / 1000}초 경과 " +
                            "(최대 ${budgets.generationTimeoutMs / 1000}초)",
                    )
                    Timber.w("llm/generate/warn turn=%s +%dms", shortId(ctx), elapsedMs(ctx))
                }
            }
            var timedOut = false
            var failed = false
            val response = try {
                withTimeoutOrNull(limit) { llmEngine.generate(request) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (timeout: LlmTimeoutException) {
                timedOut = true
                Timber.w(timeout, "llm/generate/client-timeout turn=%s", shortId(ctx))
                null
            } catch (error: Exception) {
                failed = true
                Timber.w(error, "llm/generate/failed turn=%s", shortId(ctx))
                null
            } finally {
                warnJob.cancel()
            }
            when {
                response != null -> GenerationOutcome.Ok(response)
                timedOut -> GenerationOutcome.TimedOut
                failed -> GenerationOutcome.Failed
                else -> GenerationOutcome.TimedOut
            }
        }

    private fun recordGeneration(ctx: TurnContext, response: LlmResponse) {
        val previous = ctx.metrics ?: TurnMetrics()
        ctx.metrics = previous.copy(
            generationCalls = previous.generationCalls + 1,
            ttftMs = response.ttftMs,
            totalMs = response.totalMs,
            outputTokens = response.outputTokens,
            backend = response.backendUsed,
        )
    }

    private fun enterStage(
        ctx: TurnContext,
        state: TurnState,
        message: String,
        keepPending: Boolean = true,
    ) {
        _uiState.value = _uiState.value.copy(
            turnState = state,
            statusMessage = message,
            pendingConfirmation = if (keepPending) _uiState.value.pendingConfirmation else null,
        )
        Timber.i("turn/stage %s turn=%s +%dms", state.name, shortId(ctx), elapsedMs(ctx))
    }

    private fun elapsedMs(ctx: TurnContext): Long = (clock.nowMillis() - ctx.startedAtEpochMs).coerceAtLeast(0L)

    private fun remainingTurnMs(ctx: TurnContext): Long =
        (budgets.turnTimeoutMs - elapsedMs(ctx)).coerceAtLeast(1L)

    private fun shortId(ctx: TurnContext): String = ctx.turnId.take(8)

    private sealed interface GenerationOutcome {
        data class Ok(val response: LlmResponse) : GenerationOutcome

        data object TimedOut : GenerationOutcome

        data object Failed : GenerationOutcome
    }

    private companion object {
        const val CANCELED_MESSAGE = "요청을 그만뒀어요."
        const val GENERATION_MAX_OUTPUT_TOKENS = 256
    }
}
