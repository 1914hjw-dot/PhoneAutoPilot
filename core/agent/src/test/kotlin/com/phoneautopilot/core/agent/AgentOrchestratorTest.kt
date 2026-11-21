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
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.nlu.ConfirmReplyClassifier
import com.phoneautopilot.core.nlu.FastPathRouter
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.policy.BlocklistRegistry
import com.phoneautopilot.core.policy.DefaultPolicyEngine
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeDeviceStateProvider
import com.phoneautopilot.core.testing.FakeLlmEngine
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.RecordingFakeTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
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
        val tools: Map<String, RecordingFakeTool>,
    )

    private fun createHarness(
        r1Mode: R1PolicyMode = R1PolicyMode.ALLOW_WITH_5S_UNDO,
        clarifyKakao: Boolean = false,
        kakaoOrigin: DataOrigin = DataOrigin.USER_UTTERANCE,
    ): Harness {
        val clock = FakeClock()
        val settings = FakeSettingsRepository(UserSettings(r1PolicyMode = r1Mode))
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
        val registry = ToolRegistry(tools.values.toSet())
        val auditRepo = AuditRepository(auditDao, clock)
        val memoryRepo = MemoryRepository(memoryDao, KoreanNameMatcher(), clock)
        val undoManager = UndoManager(undoDao, registry, clock)
        val orchestrator = AgentOrchestrator(
            fastPathRouter = FastPathRouter(),
            promptBuilder = PromptBuilder(),
            llmEngine = llm,
            llmDecisionParser = LlmDecisionParser(),
            confirmReplyClassifier = ConfirmReplyClassifier(),
            toolRegistry = registry,
            policyEngine = DefaultPolicyEngine(BlocklistRegistry()),
            auditRepository = auditRepo,
            memoryRepository = memoryRepo,
            undoManager = undoManager,
            settingsRepository = settings,
            deviceStateProvider = deviceState,
            conversationTurnDao = turnDao,
            clock = clock,
        )
        return Harness(orchestrator, settings, llm, deviceState, clock, auditDao, turnDao, tools)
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
}
