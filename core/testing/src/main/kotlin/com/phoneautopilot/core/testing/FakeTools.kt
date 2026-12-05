package com.phoneautopilot.core.testing

import com.phoneautopilot.core.agent.Tool
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.common.DispatcherProvider
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.LlmResponse
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.ModelBenchmarkResult
import com.phoneautopilot.core.model.ModelConfig
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.UndoSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class FakeClock(
    private var currentMillis: Long = Instant.parse("2026-11-19T19:43:00+09:00").toEpochMilli(),
    override val zoneId: ZoneId = ZoneId.of("Asia/Seoul"),
) : AppClock {
    override fun nowMillis(): Long = currentMillis
    override fun asJavaClock(): Clock = Clock.fixed(Instant.ofEpochMilli(currentMillis), zoneId)
    fun advanceBy(millis: Long) { currentMillis += millis }
}

class TestDispatcherProvider(
    private val testDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
) : DispatcherProvider {
    override val main: CoroutineDispatcher get() = testDispatcher
    override val io: CoroutineDispatcher get() = testDispatcher
    override val default: CoroutineDispatcher get() = testDispatcher
}

class FakeSettingsRepository(initial: UserSettings = UserSettings()) : SettingsRepository {
    private val _settings = MutableStateFlow(initial)
    override val settings: Flow<UserSettings> = _settings.asStateFlow()
    override suspend fun current(): UserSettings = _settings.value
    override suspend fun update(transform: (UserSettings) -> UserSettings) {
        _settings.value = transform(_settings.value)
    }
    override suspend fun resetAll() { _settings.value = UserSettings() }
}

class FakeDeviceStateProvider(
    var screenLocked: Boolean = false,
    var installedPackages: MutableSet<String> = mutableSetOf("com.kakao.talk"),
) : DeviceStateProvider {
    override fun isScreenLocked(): Boolean = screenLocked
    override fun isPackageInstalled(packageName: String): Boolean = packageName in installedPackages
    override fun getPackageVersionCode(packageName: String): Long? = if (packageName in installedPackages) 1000L else null
}

class FakeLlmEngine(
    var responder: (LlmRequest) -> String = { """{"type":"respond","text":"응답"}""" },
) : LlmEngine {
    private val _state = MutableStateFlow<EngineState>(EngineState.Ready("fake-gemma", ModelBackend.CPU))
    override val state: StateFlow<EngineState> = _state.asStateFlow()
    val requests = mutableListOf<LlmRequest>()

    /** Artificial generation latency; used to exercise stage budgets and cancellation. */
    var delayMs: Long = 0L

    /** When true, `generate` suspends until it is cancelled (models a stuck native inference). */
    var neverCompletes: Boolean = false

    /** Request ids whose `generate` call was cancelled — proves cancellation reached the engine. */
    val cancelledRequests = mutableListOf<String>()

    override suspend fun load(config: ModelConfig) {
        _state.value = EngineState.Ready(config.modelId, config.preferredBackend)
    }

    override suspend fun generate(request: LlmRequest): LlmResponse {
        requests += request
        try {
            if (neverCompletes) {
                awaitCancellation()
            }
            if (delayMs > 0L) {
                delay(delayMs)
            }
        } catch (cancelled: CancellationException) {
            cancelledRequests += request.requestId
            throw cancelled
        }
        val out = responder(request)
        return LlmResponse(request.requestId, out, 50, 20, 10, 20, ModelBackend.CPU)
    }

    override fun stream(request: LlmRequest): Flow<String> {
        requests += request
        return flowOf(responder(request))
    }

    override suspend fun unload() { _state.value = EngineState.Unloaded }

    override suspend fun benchmark(config: ModelConfig): ModelBenchmarkResult {
        return ModelBenchmarkResult(config.modelId, ModelBackend.CPU, 100L, 20L, 35.0, 1024L, 1000L)
    }
}

class RecordingFakeTool(
    override val name: String,
    override val baseRisk: RiskLevel,
    override val argsSchema: ToolArgsSchema,
    private val origin: DataOrigin = DataOrigin.USER_UTTERANCE,
    private val shouldClarify: Boolean = false,
) : Tool {
    override val description: String = argsSchema.description
    val executedProposals = mutableListOf<ActionProposal>()
    val undoneParams = mutableListOf<Map<String, String>>()

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        if (shouldClarify && ctx.clarifierChoice == null) {
            return ResolveOutcome.Clarify("어느 대상을 선택할까요?", listOf("후보1", "후보2"))
        }
        val map = args.mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: v.toString() }
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall(id = "c1", tool = name, args = args),
                resolvedArgs = ResolvedArgs(
                    values = map,
                    displayFields = map,
                    editableFields = map.keys.toList(),
                    recipientOrigin = origin,
                ),
                risk = baseRisk,
                humanSummary = "$name 실행(${map.values.joinToString(",")})",
                undo = if (shouldAttachUndo()) UndoSpec(name, map, "$name 취소") else null,
            ),
        )
    }

    private fun shouldAttachUndo(): Boolean {
        if (baseRisk == RiskLevel.R1_LOCAL_CREATE) return true
        val isDeletion = name.contains("delete") || name.contains("forget")
        return baseRisk == RiskLevel.R2_LOCAL_MODIFY && !isDeletion
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        executedProposals += proposal
        val outJson = buildJsonObject {
            put("summary", proposal.humanSummary)
            proposal.resolvedArgs.values.forEach { (k, v) -> put(k, v) }
        }
        return ToolResult.Success(outJson, "${proposal.humanSummary} 완료")
    }

    override suspend fun undo(undoParams: Map<String, String>): Boolean {
        undoneParams += undoParams
        return true
    }
}
