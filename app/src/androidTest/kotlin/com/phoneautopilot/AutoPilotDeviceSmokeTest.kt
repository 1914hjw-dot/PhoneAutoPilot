package com.phoneautopilot

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.agent.AgentOrchestrator
import com.phoneautopilot.core.agent.MemoryForgetTool
import com.phoneautopilot.core.agent.MemoryRememberTool
import com.phoneautopilot.core.agent.ToolRegistry
import com.phoneautopilot.core.agent.ToolSelector
import com.phoneautopilot.core.agent.UndoManager
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.common.AndroidDeviceStateProvider
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DefaultDispatcherProvider
import com.phoneautopilot.core.common.SystemAppClock
import com.phoneautopilot.core.database.AutoPilotDatabase
import com.phoneautopilot.core.database.DatabaseModule
import com.phoneautopilot.core.database.DatabaseWiper
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.datastore.DataStoreSettingsRepository
import com.phoneautopilot.core.llm.runtime.IsolatedProcessLlmEngine
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.model.TurnState
import com.phoneautopilot.core.nlu.ConfirmReplyClassifier
import com.phoneautopilot.core.nlu.FastPathRouter
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.policy.BlocklistRegistry
import com.phoneautopilot.core.policy.DefaultPolicyEngine
import com.phoneautopilot.core.prompt.KoreanEnumNormalizer
import com.phoneautopilot.core.prompt.LlmDecisionParser
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.security.DatabasePassphraseProvider
import com.phoneautopilot.core.security.KeystoreManager
import com.phoneautopilot.feature.settings.RetentionCleanupRunner
import com.phoneautopilot.feature.tasks.CompleteTaskTool
import com.phoneautopilot.feature.tasks.CreateTaskTool
import com.phoneautopilot.feature.tasks.DeleteTaskTool
import com.phoneautopilot.feature.tasks.QueryTasksTool
import com.phoneautopilot.feature.tasks.TaskCalendarMirror
import com.phoneautopilot.feature.tasks.TaskRepository
import com.phoneautopilot.feature.tasks.UpdateTaskTool
import com.phoneautopilot.feature.tasks.reminder.TaskAlarmScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class AutoPilotDeviceSmokeTest {

    @Test
    fun devicePackageAppNameWakeWordAndAdr007NetworkPolicy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThat(context.packageName).startsWith("com.phoneautopilot")
        assertThat(context.getString(R.string.app_name)).isEqualTo("오토파일럿")
        assertThat(context.getString(R.string.wake_word)).isEqualTo("쿼츠")
        assertThat(KnownModelCatalog.defaultModel.id).isEqualTo("gemma-4-E2B-it")

        val info =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
        val permissions = info.requestedPermissions?.toList().orEmpty()
        assertThat(permissions).contains(Manifest.permission.INTERNET)
        assertThat(permissions).contains(Manifest.permission.ACCESS_NETWORK_STATE)
        assertThat(permissions).contains(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        assertThat(permissions).doesNotContain(Manifest.permission.ACCESS_WIFI_STATE)
        assertThat(permissions).doesNotContain(Manifest.permission.CHANGE_NETWORK_STATE)
        assertThat(context.applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC).isEqualTo(0)
    }

    @Test
    fun encryptedSqlCipherDatabaseHeaderIsNotPlaintextAndSupportsCrudAndWipe() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val passphraseProvider = DatabasePassphraseProvider(context, KeystoreManager(context))
        val db1 = DatabaseModule.provideDatabase(context, passphraseProvider)
        db1.conversationTurnDao().upsert(sampleTurn("smoke-turn-1", 1_795_000_000_000L))
        db1.memoryFactDao().upsert(sampleMemory())
        assertThat(db1.conversationTurnDao().getRecent(10).map { it.id }).contains("smoke-turn-1")
        db1.close()

        val dbFile = context.getDatabasePath(AutoPilotDatabase.DATABASE_NAME)
        assertThat(dbFile.exists()).isTrue()
        assertThat(dbFile.length()).isAtLeast(16L)
        val header = dbFile.inputStream().use { it.readNBytes(16).toString(Charsets.US_ASCII) }
        assertThat(header).doesNotContain("SQLite format 3")

        val db2 = DatabaseModule.provideDatabase(context, passphraseProvider)
        try {
            assertThat(db2.memoryFactDao().findByKey("ALIAS", "엄마")?.value).isEqualTo("우리엄마❤️")
            DatabaseWiper(context, db2, passphraseProvider).wipeAllData()
            assertThat(db2.conversationTurnDao().getRecent(10)).isEmpty()
            assertThat(db2.memoryFactDao().getAll()).isEmpty()
            assertThat(dbFile.exists()).isFalse()
        } finally {
            db2.close()
        }
    }

    @Test
    fun isolatedLlmProcessBindsOverAidlAndGeneratesResponse() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = IsolatedProcessLlmEngine(context, DefaultDispatcherProvider())
        try {
            val response = engine.generate(
                LlmRequest(
                    requestId = "device-smoke-1",
                    systemPrompt = "sys",
                    userPrompt = "내일 오후 3시 치과 등록해줘",
                    allowTools = true,
                ),
            )
            assertThat(response.text).contains("calendar.create_event")
        } finally {
            engine.unload()
        }
    }

    @Test
    fun isolatedLlmAidlCancellationKeepsServiceHealthy() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = IsolatedProcessLlmEngine(context, DefaultDispatcherProvider())
        try {
            val job = launch(Dispatchers.IO) {
                runCatching {
                    engine.generate(
                        LlmRequest(
                            requestId = "device-cancel-1",
                            systemPrompt = "sys",
                            userPrompt = "내일 오전 9시 회의 등록해줘",
                            allowTools = true,
                        ),
                    )
                }
            }
            delay(200L)
            job.cancelAndJoin()
            val followUp = engine.generate(
                LlmRequest(
                    requestId = "device-cancel-2",
                    systemPrompt = "sys",
                    userPrompt = "내일 오후 3시 치과 등록해줘",
                    allowTools = true,
                ),
            )
            assertThat(followUp.text).contains("calendar.create_event")
        } finally {
            engine.unload()
        }
    }

    @Test
    fun dataStoreSettingsEnforcesDualR1ModesAnd24hRetentionOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = DataStoreSettingsRepository(context)
        repo.resetAll()
        try {
            val defaults = repo.current()
            assertThat(defaults.r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)
            assertThat(defaults.retentionTtl).isEqualTo(RetentionTtl.HOURS_24)
            assertThat(defaults.kakaoRiskConsentAccepted).isFalse()

            repo.update {
                it.copy(
                    r1PolicyMode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION,
                    kakaoRiskConsentAccepted = true,
                    kakaoRiskConsentTimestampMs = 1_795_000_000_000L,
                )
            }
            val updated = repo.current()
            assertThat(updated.r1PolicyMode).isEqualTo(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
            assertThat(updated.kakaoRiskConsentAccepted).isTrue()
        } finally {
            repo.resetAll()
        }
    }

    @Test
    fun agentOrchestratorAndSqlCipherTasksVerifyDualR1UndoAndConfirmOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val passphrase = DatabasePassphraseProvider(context, KeystoreManager(context))
        val db = DatabaseModule.provideDatabase(context, passphrase)
        val settings = DataStoreSettingsRepository(context)
        val engine = IsolatedProcessLlmEngine(context, DefaultDispatcherProvider())
        settings.resetAll()
        try {
            val orchestrator = buildDeviceOrchestrator(context, db, settings, engine, SystemAppClock())
            val immediate = orchestrator.submitUtterance("할 일에 'S24U즉시실행' 추가해줘")
            assertThat(immediate.turnState).isEqualTo(TurnState.IDLE)
            assertThat(immediate.activeUndoBanner).isNotNull()
            assertThat(db.taskItemDao().getAll().map { it.title }).contains("S24U즉시실행")

            orchestrator.triggerUndo()
            assertThat(db.taskItemDao().getAll().map { it.title }).doesNotContain("S24U즉시실행")

            settings.update { it.copy(r1PolicyMode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION) }
            val paused = orchestrator.submitUtterance("할 일에 'S24U확인모드' 추가해줘")
            assertThat(paused.turnState).isEqualTo(TurnState.AWAITING_CONFIRMATION)
            assertThat(db.taskItemDao().getAll().map { it.title }).doesNotContain("S24U확인모드")

            val confirmed = orchestrator.confirmPending()
            assertThat(confirmed.turnState).isEqualTo(TurnState.IDLE)
            assertThat(db.taskItemDao().getAll().map { it.title }).contains("S24U확인모드")
        } finally {
            DatabaseWiper(context, db, passphrase).wipeAllData()
            settings.resetAll()
            engine.unload()
            db.close()
        }
    }

    @Test
    fun retention24hCleanupAndKakaoPackageResolutionOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clock = SystemAppClock()
        val now = clock.nowMillis()
        val passphrase = DatabasePassphraseProvider(context, KeystoreManager(context))
        val db = DatabaseModule.provideDatabase(context, passphrase)
        val settings = DataStoreSettingsRepository(context)
        settings.resetAll()
        try {
            db.conversationTurnDao().upsert(sampleTurn("expired-25h", now - 90_000_000L))
            db.conversationTurnDao().upsert(sampleTurn("fresh-1m", now - 60_000L))
            val runner = RetentionCleanupRunner(
                settingsRepository = settings,
                conversationTurnDao = db.conversationTurnDao(),
                kakaoMessageDao = db.kakaoMessageDao(),
                pendingUndoDao = db.pendingUndoDao(),
                auditRepository = AuditRepository(db.auditEntryDao(), clock),
                clock = clock,
            )
            val result = runner.runCleanup()
            assertThat(result.deletedTurns).isAtLeast(1)
            assertThat(db.conversationTurnDao().getRecent(10).map { it.id }).containsExactly("fresh-1m")

            val deviceState = AndroidDeviceStateProvider(context)
            assertThat(deviceState.isPackageInstalled("com.kakao.talk")).isTrue()
            assertThat(deviceState.getPackageVersionCode("com.kakao.talk")).isGreaterThan(0L)
        } finally {
            DatabaseWiper(context, db, passphrase).wipeAllData()
            settings.resetAll()
            db.close()
        }
    }

    @Test
    fun accessibilityServiceConfigRestrictsPackageScopeToKakaoTalk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val parser = context.resources.getXml(com.phoneautopilot.core.a11y.R.xml.accessibility_service_config)
        var packageNames: String? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "accessibility-service") {
                packageNames = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "packageNames")
            }
            parser.next()
        }
        assertThat(packageNames).isEqualTo("com.kakao.talk")
    }

    private fun buildDeviceOrchestrator(
        context: Context,
        db: AutoPilotDatabase,
        settings: DataStoreSettingsRepository,
        engine: IsolatedProcessLlmEngine,
        clock: AppClock,
    ): AgentOrchestrator {
        val matcher = KoreanNameMatcher()
        val timeParser = KoreanTimeParser()
        val memoryRepo = MemoryRepository(db.memoryFactDao(), matcher, clock)
        val taskRepo = TaskRepository(
            db.taskItemDao(),
            TaskAlarmScheduler(context),
            TaskCalendarMirror(context),
            settings,
            matcher,
            clock,
        )
        val registry = ToolRegistry(
            setOf(
                CreateTaskTool(taskRepo, timeParser, clock),
                QueryTasksTool(taskRepo),
                CompleteTaskTool(taskRepo),
                UpdateTaskTool(taskRepo, timeParser, clock),
                DeleteTaskTool(taskRepo),
                MemoryRememberTool(memoryRepo),
                MemoryForgetTool(memoryRepo),
            ),
        )
        return AgentOrchestrator(
            fastPathRouter = FastPathRouter(),
            promptBuilder = PromptBuilder(),
            llmEngine = engine,
            llmDecisionParser = LlmDecisionParser(KoreanEnumNormalizer()),
            confirmReplyClassifier = ConfirmReplyClassifier(),
            toolRegistry = registry,
            policyEngine = DefaultPolicyEngine(BlocklistRegistry()),
            auditRepository = AuditRepository(db.auditEntryDao(), clock),
            memoryRepository = memoryRepo,
            undoManager = UndoManager(db.pendingUndoDao(), registry, clock),
            settingsRepository = settings,
            deviceStateProvider = AndroidDeviceStateProvider(context),
            conversationTurnDao = db.conversationTurnDao(),
            toolSelector = ToolSelector(),
            clock = clock,
        )
    }

    private fun sampleTurn(id: String, ts: Long): ConversationTurnEntity =
        ConversationTurnEntity(
            id = id,
            startedAtEpochMs = ts,
            inputText = "내일 오후 3시 치과 일정 잡아줘",
            inputMode = "TEXT",
            decisionJson = null,
            status = "DONE",
            responseText = "일정을 등록했어요.",
            tainted = false,
        )

    private fun sampleMemory(): MemoryFactEntity =
        MemoryFactEntity(
            kind = "ALIAS",
            key = "엄마",
            value = "우리엄마❤️",
            source = "user_confirmed",
            createdAtEpochMs = 1_795_000_000_000L,
            lastUsedAtEpochMs = 1_795_000_000_000L,
            useCount = 1,
        )
}
