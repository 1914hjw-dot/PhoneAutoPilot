package com.phoneautopilot.core.agent

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.database.dao.AuditEntryDao
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.MemoryFactDao
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.AuditDecision
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.HandoffKind
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.nlu.ConfirmReplyClassifier
import com.phoneautopilot.core.nlu.FastPathRouter
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.policy.BlocklistRegistry
import com.phoneautopilot.core.policy.DefaultPolicyEngine
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeDeviceStateProvider
import com.phoneautopilot.core.testing.FakeLlmEngine
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.RecordingFakeTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test

class AgentOrchestratorTest {

    private class InMemoryTurnDao : ConversationTurnDao {
        val turns = mutableListOf<ConversationTurnEntity>()
        override suspend fun upsert(turn: ConversationTurnEntity) { turns += turn }
        override fun observeRecent(limit: Int): Flow<List<ConversationTurnEntity>> = MutableStateFlow(turns.takeLast(limit))
        override suspend fun getRecent(limit: Int): List<ConversationTurnEntity> = turns.takeLast(limit)
        override suspend fun deleteOlderThan(cutoffEpochMs: Long): Int = 0
        override suspend fun clearAll() { turns.clear() }
    }

    private class InMemoryAuditDao : AuditEntryDao {
        val entries = mutableListOf<AuditEntryEntity>()
        override suspend fun insert(entry: AuditEntryEntity): Long {
            val id = (entries.size + 1).toLong()
            entries += entry.copy(id = id)
            return id
        }
        override fun observeRecent(limit: Int): Flow<List<AuditEntryEntity>> = MutableStateFlow(entries.takeLast(limit))
        override suspend fun countSuccessfulSince(risk: String, sinceEpochMs: Long): Int =
            entries.count { it.risk == risk && it.result == "SUCCESS" && it.tsEpochMs >= sinceEpochMs }
        override suspend fun deleteOlderThan(cutoffEpochMs: Long): Int = 0
        override suspend fun clearAll() { entries.clear() }
    }

    private class InMemoryUndoDao : PendingUndoDao {
        private val items = mutableMapOf<Long, PendingUndoEntity>()
        private var nextId = 1L
        override suspend fun insert(undo: PendingUndoEntity): Long {
            val id = nextId++
            items[id] = undo.copy(id = id)
            return id
        }
        override suspend fun getById(id: Long): PendingUndoEntity? = items[id]
        override suspend fun deleteById(id: Long) { items.remove(id) }
        override suspend fun deleteExpired(nowEpochMs: Long): Int = 0
    }

    private class InMemoryMemoryDao : MemoryFactDao {
        private val facts = mutableListOf<MemoryFactEntity>()
        override suspend fun upsert(fact: MemoryFactEntity): Long {
            facts.removeAll { it.kind == fact.kind && it.key == fact.key }
            val id = (facts.size + 1).toLong()
            facts += fact.copy(id = id)
            return id
        }
        override fun observeAll(): Flow<List<MemoryFactEntity>> = MutableStateFlow(facts)
        override suspend fun getAll(): List<MemoryFactEntity> = facts
        override suspend fun findByKey(kind: String, key: String): MemoryFactEntity? =
            facts.firstOrNull { it.kind == kind && it.key == key }
        override suspend fun incrementUsage(id: Long, nowEpochMs: Long) {
            val idx = facts.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = facts[idx]
                facts[idx] = cur.copy(useCount = cur.useCount + 1, lastUsedAtEpochMs = nowEpochMs)
            }
        }
        override suspend fun deleteByKey(key: String): Int = if (facts.removeAll { it.key == key }) 1 else 0
        override suspend fun deleteById(id: Long) { facts.removeAll { it.id == id } }
        override suspend fun clearAll() { facts.clear() }
    }

    private data class Harness(
        val orchestrator: AgentOrchestrator,
        val settings: FakeSettingsRepository,
        val llm: FakeLlmEngine,
        val deviceState: FakeDeviceStateProvider,
        val clock: FakeClock,
        val auditDao: InMemoryAuditDao,
        val turnDao: InMemoryTurnDao,
        val memoryDao: InMemoryMemoryDao,
        val tools: Map<String, RecordingFakeTool>,
    )

    private fun createHarness(
        r1Mode: R1PolicyMode = R1PolicyMode.ALLOW_WITH_5S_UNDO,
        r2ModifyAutoWithUndo: Boolean = false,
        clarifyKakao: Boolean = false,
        kakaoOrigin: DataOrigin = DataOrigin.USER_UTTERANCE,
        useRealMemoryTools: Boolean = false,
        customTools: Map<String, Tool> = emptyMap(),
        budgets: TurnBudgets = TurnBudgets(),
    ): Harness {
        val clock = FakeClock()
        val settings = FakeSettingsRepository(
            UserSettings(
                r1PolicyMode = r1Mode,
                r2ModifyAutoWithUndo = r2ModifyAutoWithUndo,
            ),
        )
        val llm = FakeLlmEngine()
        val deviceState = FakeDeviceStateProvider()
        val turnDao = InMemoryTurnDao()
        val auditDao = InMemoryAuditDao()
        val undoDao = InMemoryUndoDao()
        val memoryDao = InMemoryMemoryDao()

        val tools = ToolCatalogSchemas.all.associate { schema ->
            val risk = when {
                schema.toolName in setOf("kakao.send_message", "kakao.reply", "kakao.share") -> RiskLevel.R3_EXTERNAL_SEND
                schema.toolName.contains("update") || schema.toolName.contains("delete") || schema.toolName.contains("forget") ->
                    RiskLevel.R2_LOCAL_MODIFY
                schema.toolName.contains("query") || schema.toolName.contains("read") ||
                    schema.toolName.contains("open") -> RiskLevel.R0_READ
                else -> RiskLevel.R1_LOCAL_CREATE
            }
            val tool = RecordingFakeTool(
                name = schema.toolName,
                baseRisk = risk,
                argsSchema = schema,
                origin = if (risk == RiskLevel.R3_EXTERNAL_SEND) kakaoOrigin else DataOrigin.USER_UTTERANCE,
                shouldClarify = clarifyKakao && schema.toolName == "kakao.send_message",
            )
            schema.toolName to tool
        }
        val auditRepo = AuditRepository(auditDao, clock)
        val memoryRepo = MemoryRepository(memoryDao, KoreanNameMatcher(), clock)
        val memoryOverrides = if (useRealMemoryTools) {
            mapOf(
                "memory.remember" to MemoryRememberTool(memoryRepo),
                "memory.forget" to MemoryForgetTool(memoryRepo),
            )
        } else {
            emptyMap()
        }
        val effectiveTools = tools.mapValues { (name, fake) -> customTools[name] ?: memoryOverrides[name] ?: fake }
        val registry = ToolRegistry(effectiveTools.values.toSet())
        val undoManager = UndoManager(undoDao, registry, clock)
        val orchestrator = AgentOrchestrator(
            fastPathRouter = FastPathRouter(),
            promptBuilder = PromptBuilder(),
            llmEngine = llm,
            llmDecisionParser = LlmDecisionParser(KoreanEnumNormalizer()),
            confirmReplyClassifier = ConfirmReplyClassifier(),
            toolRegistry = registry,
            policyEngine = DefaultPolicyEngine(BlocklistRegistry()),
            auditRepository = auditRepo,
            memoryRepository = memoryRepo,
            undoManager = undoManager,
            settingsRepository = settings,
            deviceStateProvider = deviceState,
            conversationTurnDao = turnDao,
            toolSelector = ToolSelector(),
            clock = clock,
            budgets = budgets,
        )
        return Harness(orchestrator, settings, llm, deviceState, clock, auditDao, turnDao, memoryDao, tools)
    }

    @Test fun `R1 ALLOW_WITH_5S_UNDO executes immediately and allows undo within 5 seconds`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO)
        val state = h.orchestrator.submitUtterance("내일 오후 3시 치과 일정 잡아줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.activeUndoBanner).isNotNull()
        assertThat(h.tools["calendar.create_event"]!!.executedProposals).hasSize(1)

        val undoMsg = h.orchestrator.triggerUndo()
        assertThat(undoMsg).contains("취소했어요")
        assertThat(h.tools["calendar.create_event"]!!.undoneParams).hasSize(1)
    }

    @Test fun `R1 ALWAYS_REQUIRE_CONFIRMATION pauses at confirmation card before executing`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
        val state = h.orchestrator.submitUtterance("내일 오후 3시 치과 일정 잡아줘")
        assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        assertThat(state.pendingConfirmation).isNotNull()
        assertThat(h.tools["calendar.create_event"]!!.executedProposals).isEmpty()

        val afterConfirm = h.orchestrator.confirmPending()
        assertThat(afterConfirm.turnState).isEqualTo(TurnState.IDLE)
        assertThat(h.tools["calendar.create_event"]!!.executedProposals).hasSize(1)
    }

    @Test fun `R1 undo expires cleanly after 5 seconds`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO)
        h.orchestrator.submitUtterance("5분 타이머 맞춰줘")
        h.clock.advanceBy(6_000L)
        val undoMsg = h.orchestrator.triggerUndo()
        assertThat(undoMsg).contains("지났어요")
        assertThat(h.tools["timer.set"]!!.undoneParams).isEmpty()
    }

    @Test fun `R3 Kakao send always prompts confirmation and supports inline editing`() = runBlocking {
        val h = createHarness()
        val paused = h.orchestrator.submitUtterance("엄마한테 '오늘 늦어요' 카톡 보내줘")
        assertThat(paused.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        assertThat(h.tools["kakao.send_message"]!!.executedProposals).isEmpty()

        val done = h.orchestrator.confirmPending(editedValues = mapOf("message" to "30분만 늦어요"))
        assertThat(done.turnState).isEqualTo(TurnState.IDLE)
        val sent = h.tools["kakao.send_message"]!!.executedProposals.single()
        assertThat(sent.resolvedArgs.values["message"]).isEqualTo("30분만 늦어요")
    }

    @Test fun `R3 voice follow-up replies approve cancel or trigger modification`() = runBlocking {
        val h1 = createHarness()
        h1.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        h1.orchestrator.submitFollowUpReply("응 보내줘")
        assertThat(h1.tools["kakao.send_message"]!!.executedProposals).hasSize(1)

        val h2 = createHarness()
        h2.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        val cancelled = h2.orchestrator.submitFollowUpReply("아니 취소해")
        assertThat(cancelled.lastAssistantText).contains("취소")
        assertThat(h2.tools["kakao.send_message"]!!.executedProposals).isEmpty()
    }

    @Test fun `multi-step compound call substitutes dependsOn values and stops cleanly`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO)
        h.llm.responder = {
            """{"type":"calls","calls":[
                {"id":"c1","tool":"calendar.create_event","args":{"title":"회의","start_expr":"내일 3시"}},
                {"id":"c2","tool":"kakao.send_message","args":{"recipient":"팀방","message":"등록됨: ${'$'}c1.summary","recipient_type":"room"},"dependsOn":["c1"]}
            ]}"""
        }
        val state = h.orchestrator.submitUtterance("내일 3시 회의 잡고 팀방에 공유해줘")
        assertThat(h.tools["calendar.create_event"]!!.executedProposals).hasSize(1)
        assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        val pendingMsg = state.pendingConfirmation!!.proposals.single().resolvedArgs.values["message"].orEmpty()
        assertThat(pendingMsg).contains("calendar.create_event")
    }

    @Test fun `LLM invalid JSON triggers single repair retry and recovers`() = runBlocking {
        val h = createHarness()
        var attempts = 0
        h.llm.responder = {
            attempts++
            if (attempts == 1) {
                "죄송합니다 {"
            } else {
                """{"type":"calls","calls":[{"id":"c1","tool":"task.create","args":{"title":"장보기"}}]}"""
            }
        }
        val state = h.orchestrator.submitUtterance("장보기 할 일로 등록해")
        assertThat(attempts).isEqualTo(2)
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(h.tools["task.create"]!!.executedProposals).hasSize(1)
    }

    @Test fun `LLM failing twice gracefully recovers to user message`() = runBlocking {
        val h = createHarness()
        h.llm.responder = { "invalid output" }
        val state = h.orchestrator.submitUtterance("알 수 없는 명령")
        assertThat(h.llm.requests).hasSize(2)
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("이해하지 못했어요")
    }

    @Test fun `tainted turn after kakao read_unread forces confirmation on subsequent R1`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO)
        h.llm.responder = {
            """{"type":"calls","calls":[
                {"id":"c1","tool":"kakao.read_unread","args":{"summarize":true}},
                {"id":"c2","tool":"calendar.create_event","args":{"title":"자동일정","start_expr":"내일 3시"}}
            ]}"""
        }
        val state = h.orchestrator.submitUtterance("카톡 읽고 거기 있는 일정 등록해")
        assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        assertThat(h.tools["calendar.create_event"]!!.executedProposals).isEmpty()
    }

    @Test fun `clarify from tool pauses and resumes when user selects option`() = runBlocking {
        val h = createHarness(clarifyKakao = true)
        val state = h.orchestrator.submitUtterance("민수한테 '안녕' 카톡 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.CLARIFYING)
        assertThat(state.clarifyQuestion?.options).containsExactly("후보1", "후보2")

        val resumed = h.orchestrator.submitFollowUpReply("후보1")
        assertThat(resumed.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
    }

    @Test fun `denies untrusted recipient origin and records audit entry`() = runBlocking {
        val h = createHarness(kakaoOrigin = DataOrigin.UNTRUSTED_DATA)
        val state = h.orchestrator.submitUtterance("민수한테 '안녕' 카톡 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("외부 메시지 안에서 추출된 대상")
        assertThat(h.auditDao.entries.single().decision).isEqualTo("DENIED")
    }

    @Test fun `denies R3 when screen is locked`() = runBlocking {
        val h = createHarness()
        h.deviceState.screenLocked = true
        val state = h.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("잠겨")
    }

    @Test fun `handles direct LLM clarify and respond decisions`() = runBlocking {
        val h = createHarness()
        h.llm.responder = { """{"type":"clarify","question":"몇 시에 잡을까요?","options":["오전 9시","오후 2시"]}""" }
        val clarifyState = h.orchestrator.submitUtterance("회의 잡아줘")
        assertThat(clarifyState.turnState).isEqualTo(TurnState.CLARIFYING)
        assertThat(clarifyState.clarifyQuestion).isEqualTo(LlmDecision.Clarify("몇 시에 잡을까요?", listOf("오전 9시", "오후 2시")))

        h.llm.responder = { """{"type":"respond","text":"안녕하세요, 무엇을 도와드릴까요?"}""" }
        val respondState = h.orchestrator.submitUtterance("안녕")
        assertThat(respondState.turnState).isEqualTo(TurnState.IDLE)
        assertThat(respondState.lastAssistantText).contains("안녕하세요")
    }

    @Test fun `cancelPending clears awaiting confirmation and skips execution`() = runBlocking {
        val h = createHarness()
        val paused = h.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        assertThat(paused.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)

        val cancelled = h.orchestrator.cancelPending()
        assertThat(cancelled.turnState).isEqualTo(TurnState.IDLE)
        assertThat(cancelled.pendingConfirmation).isNull()
        assertThat(h.tools["kakao.send_message"]!!.executedProposals).isEmpty()
    }

    @Test fun `R2 calendar update pauses for confirmation by default`() = runBlocking {
        val h = createHarness(r2ModifyAutoWithUndo = false)
        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"calendar.update_event",""" +
                """"args":{"target":{"keyword":"치과"},"changes":{"title":"안과"}}}]}"""
        }
        val state = h.orchestrator.submitUtterance("치과 일정 안과로 바꿔줘")
        assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        assertThat(h.tools["calendar.update_event"]!!.executedProposals).isEmpty()
    }

    @Test fun `R2 calendar update auto-executes with 5s undo when enabled`() = runBlocking {
        val h = createHarness(r2ModifyAutoWithUndo = true)
        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"calendar.update_event",""" +
                """"args":{"target":{"keyword":"치과"},"changes":{"title":"안과"}}}]}"""
        }
        val state = h.orchestrator.submitUtterance("치과 일정 안과로 바꿔줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.activeUndoBanner).isNotNull()
        assertThat(h.tools["calendar.update_event"]!!.executedProposals).hasSize(1)
    }

    @Test fun `R2 calendar delete always requires confirmation even when R2 auto-undo enabled`() = runBlocking {
        val h = createHarness(r2ModifyAutoWithUndo = true)
        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"calendar.delete_event","args":{"target":{"keyword":"치과"}}}]}"""
        }
        val state = h.orchestrator.submitUtterance("치과 일정 삭제해줘")
        assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        assertThat(h.tools["calendar.delete_event"]!!.executedProposals).isEmpty()
    }

    @Test fun `R3 per-turn rate limit denies fourth external send in single turn`() = runBlocking {
        val h = createHarness()
        h.llm.responder = {
            """{"type":"calls","calls":[
                {"id":"c1","tool":"kakao.send_message","args":{"recipient":"친구1","message":"1"}},
                {"id":"c2","tool":"kakao.send_message","args":{"recipient":"친구2","message":"2"}},
                {"id":"c3","tool":"kakao.send_message","args":{"recipient":"친구3","message":"3"}},
                {"id":"c4","tool":"kakao.send_message","args":{"recipient":"친구4","message":"4"}}
            ]}"""
        }
        var state = h.orchestrator.submitUtterance("친구 네 명한테 카톡 보내줘")
        repeat(3) {
            assertThat(state.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
            state = h.orchestrator.confirmPending()
        }
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("안전 제한")
        assertThat(h.tools["kakao.send_message"]!!.executedProposals).hasSize(3)
    }

    @Test fun `R3 per-minute rate limit denies send after five recent successes`() = runBlocking {
        val h = createHarness()
        repeat(5) { idx ->
            h.auditDao.insert(
                AuditEntryEntity(
                    turnId = "prev-$idx",
                    tsEpochMs = h.clock.nowMillis() - 5_000L,
                    tool = "kakao.send_message",
                    risk = RiskLevel.R3_EXTERNAL_SEND.name,
                    summary = "send",
                    argsJson = "{}",
                    decision = "EXECUTED",
                    result = "SUCCESS",
                    errorCode = null,
                ),
            )
        }
        val state = h.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("안전 제한")
        assertThat(h.tools["kakao.send_message"]!!.executedProposals).isEmpty()
        assertThat(h.auditDao.entries.last().decision).isEqualTo(AuditDecision.DENIED.name)
    }

    @Test fun `denies blocked financial package proposal and audits denial`() = runBlocking {
        val schema = ToolCatalogSchemas.schemaFor("app.open")!!
        val h = createHarness(
            customTools = mapOf(
                "app.open" to stubTool(
                    schema = schema,
                    risk = RiskLevel.R0_READ,
                    targetPackage = "com.kakaobank.channel",
                ),
            ),
        )
        h.llm.responder = { """{"type":"calls","calls":[{"id":"c1","tool":"app.open","args":{"app_name":"카카오뱅크"}}]}""" }
        val state = h.orchestrator.submitUtterance("카카오뱅크 열어줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("금융")
        assertThat(h.auditDao.entries.last().decision).isEqualTo(AuditDecision.DENIED.name)
    }

    @Test fun `denies password field target proposal and audits denial`() = runBlocking {
        val schema = ToolCatalogSchemas.schemaFor("kakao.send_message")!!
        val h = createHarness(
            customTools = mapOf(
                "kakao.send_message" to stubTool(
                    schema = schema,
                    risk = RiskLevel.R3_EXTERNAL_SEND,
                    targetPackage = "com.kakao.talk",
                    targetFieldIsPassword = true,
                ),
            ),
        )
        val state = h.orchestrator.submitUtterance("엄마한테 '비밀' 카톡 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("비밀번호")
        assertThat(h.auditDao.entries.last().decision).isEqualTo(AuditDecision.DENIED.name)
    }

    @Test fun `unknown tool name stops turn and informs user safely`() = runBlocking {
        val h = createHarness()
        h.llm.responder = { """{"type":"calls","calls":[{"id":"c1","tool":"system.wipe","args":{}}]}""" }
        val state = h.orchestrator.submitUtterance("이상한 기능 실행")
        assertThat(h.llm.requests).hasSize(2)
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("이해하지 못했어요")
    }

    @Test fun `tool failure and NeedsUserAction handoff record audits cleanly`() = runBlocking {
        val alarmFailure = ToolResult.Failure(ErrorCode.PERMISSION_DENIED, "알람 권한이 필요해요.")
        val kakaoHandoff = ToolResult.NeedsUserAction(HandoffKind.KAKAO_APP_LOCK, "카카오톡 잠금을 먼저 해제해 주세요.")
        val h = createHarness(
            customTools = mapOf(
                "alarm.set" to stubTool(
                    schema = ToolCatalogSchemas.schemaFor("alarm.set")!!,
                    risk = RiskLevel.R1_LOCAL_CREATE,
                    executeResult = alarmFailure,
                ),
                "kakao.send_message" to stubTool(
                    schema = ToolCatalogSchemas.schemaFor("kakao.send_message")!!,
                    risk = RiskLevel.R3_EXTERNAL_SEND,
                    targetPackage = "com.kakao.talk",
                    executeResult = kakaoHandoff,
                ),
            ),
        )
        val failState = h.orchestrator.submitUtterance("오전 7시 알람 맞춰줘")
        assertThat(failState.turnState).isEqualTo(TurnState.IDLE)
        assertThat(failState.lastAssistantText).contains("알람 권한")
        assertThat(h.auditDao.entries.last().errorCode).isEqualTo(ErrorCode.PERMISSION_DENIED.name)

        h.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        val handoffState = h.orchestrator.confirmPending()
        assertThat(handoffState.turnState).isEqualTo(TurnState.IDLE)
        assertThat(handoffState.lastAssistantText).contains("카카오톡 잠금")
    }

    @Test fun `memory remember and forget tools persist alias and support undo`() = runBlocking {
        val h = createHarness(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO, useRealMemoryTools = true)
        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"memory.remember","args":{"key":"아빠","value":"아빠(회사)"}}]}"""
        }
        h.orchestrator.submitUtterance("아빠는 아빠(회사)로 기억해")
        assertThat(h.memoryDao.findByKey("ALIAS", "아빠")?.value).isEqualTo("아빠(회사)")

        assertThat(h.orchestrator.triggerUndo()).contains("취소")
        assertThat(h.memoryDao.findByKey("ALIAS", "아빠")).isNull()

        h.orchestrator.submitUtterance("아빠는 아빠(회사)로 기억해")
        h.llm.responder = { """{"type":"calls","calls":[{"id":"c2","tool":"memory.forget","args":{"key":"아빠"}}]}""" }
        val paused = h.orchestrator.submitUtterance("아빠 기억 지워줘")
        assertThat(paused.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        h.orchestrator.confirmPending()
        assertThat(h.memoryDao.findByKey("ALIAS", "아빠")).isNull()
    }

    @Test fun `voice follow-up modification triggers re-planning with revised utterance`() = runBlocking {
        val h = createHarness()
        val paused = h.orchestrator.submitUtterance("엄마한테 '안녕' 카톡 보내줘")
        assertThat(paused.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)

        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"kakao.send_message","args":{"recipient":"아빠","message":"안녕"}}]}"""
        }
        val revised = h.orchestrator.submitFollowUpReply("엄마 말고 아빠로 바꿔줘")
        assertThat(revised.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
        val pendingRecipient = revised.pendingConfirmation!!.proposals.single().resolvedArgs.values["recipient"]
        assertThat(pendingRecipient).isEqualTo("아빠")
    }

    @Test fun `generation exceeding the generation budget is cancelled and reported as timeout`() = runBlocking {
        val h = createHarness(
            budgets = TurnBudgets(generationWarnMs = 30L, generationTimeoutMs = 150L, turnTimeoutMs = 5_000L),
        )
        h.llm.neverCompletes = true
        val state = h.orchestrator.submitUtterance("카톡에서 문자를 보내줘")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("시간이 초과")
        assertThat(h.llm.cancelledRequests).hasSize(1)
        assertThat(h.turnDao.turns.single().status).isEqualTo("GENERATION_TIMEOUT")
        assertThat(h.turnDao.turns.single().responseText).contains("시간이 초과")
    }

    @Test fun `status line warns that generation is still running after the warning budget`() = runBlocking {
        val h = createHarness(
            budgets = TurnBudgets(generationWarnMs = 40L, generationTimeoutMs = 3_000L, turnTimeoutMs = 10_000L),
        )
        h.llm.delayMs = 700L
        val turn = launch(Dispatchers.Default) { h.orchestrator.submitUtterance("카톡에서 문자를 보내줘") }
        var warned = false
        withTimeout(2_000L) {
            while (!warned) {
                warned = h.orchestrator.uiState.value.statusMessage.contains("생성 중")
                if (!warned) delay(5L)
            }
        }
        turn.join()
        assertThat(warned).isTrue()
        assertThat(h.orchestrator.uiState.value.turnState).isEqualTo(TurnState.IDLE)
    }

    @Test fun `tool execution exceeding the tool budget fails safely without hanging the turn`() = runBlocking {
        val schema = ToolCatalogSchemas.schemaFor("task.create")!!
        val hangingTool = object : Tool {
            override val name: String = schema.toolName
            override val description: String = schema.description
            override val argsSchema: ToolArgsSchema = schema
            override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

            override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome =
                ResolveOutcome.Ready(
                    ActionProposal(
                        call = ToolCall("c1", name, args),
                        resolvedArgs = ResolvedArgs(values = emptyMap()),
                        risk = baseRisk,
                        humanSummary = name,
                    ),
                )

            override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult = awaitCancellation()
        }
        val h = createHarness(
            budgets = TurnBudgets(toolTimeoutMs = 120L),
            customTools = mapOf("task.create" to hangingTool),
        )
        h.llm.responder = {
            """{"type":"calls","calls":[{"id":"c1","tool":"task.create","args":{"title":"장보기"}}]}"""
        }
        val state = h.orchestrator.submitUtterance("장보기 할 일로 등록해")
        assertThat(state.turnState).isEqualTo(TurnState.IDLE)
        assertThat(state.lastAssistantText).contains("안전하게 중단")
        assertThat(h.turnDao.turns.single().status).isEqualTo("EXEC_FAIL")
    }

    @Test fun `cancelling an in-flight turn records CANCELLED and returns to idle`() = runBlocking {
        val h = createHarness(
            budgets = TurnBudgets(generationWarnMs = 1_000L, generationTimeoutMs = 20_000L, turnTimeoutMs = 60_000L),
        )
        h.llm.neverCompletes = true
        val turn = launch(Dispatchers.Default) { h.orchestrator.submitUtterance("카톡에서 문자를 보내줘") }
        withTimeout(2_000L) {
            while (h.orchestrator.uiState.value.turnState != TurnState.LLM_PLANNING) {
                delay(5L)
            }
        }
        turn.cancelAndJoin()
        assertThat(h.orchestrator.uiState.value.turnState).isEqualTo(TurnState.IDLE)
        assertThat(h.orchestrator.uiState.value.lastAssistantText).contains("그만뒀")
        assertThat(h.turnDao.turns.single().status).isEqualTo("CANCELLED")
    }

    private fun stubTool(
        schema: ToolArgsSchema,
        risk: RiskLevel,
        targetPackage: String? = null,
        targetFieldIsPassword: Boolean = false,
        executeResult: ToolResult = ToolResult.Success(kotlinx.serialization.json.buildJsonObject { }, "ok"),
    ): Tool = object : Tool {
        override val name: String = schema.toolName
        override val description: String = schema.description
        override val argsSchema: ToolArgsSchema = schema
        override val baseRisk: RiskLevel = risk

        override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome =
            ResolveOutcome.Ready(
                ActionProposal(
                    call = ToolCall("c1", name, args),
                    resolvedArgs = ResolvedArgs(values = emptyMap()),
                    risk = baseRisk,
                    humanSummary = name,
                    targetPackage = targetPackage,
                    targetFieldIsPassword = targetFieldIsPassword,
                ),
            )

        override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult = executeResult
    }
}
