package com.phoneautopilot.feature.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryAuditEntryDao
import com.phoneautopilot.core.testing.InMemoryConversationTurnDao
import com.phoneautopilot.core.testing.InMemoryKakaoMessageDao
import com.phoneautopilot.core.testing.InMemoryPendingUndoDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TtlCleanupWorkerTest {

    private lateinit var context: Context
    private lateinit var turnsDao: InMemoryConversationTurnDao
    private lateinit var kakaoDao: InMemoryKakaoMessageDao
    private lateinit var auditDao: InMemoryAuditEntryDao
    private lateinit var undoDao: InMemoryPendingUndoDao
    private lateinit var runner: RetentionCleanupRunner
    private val clock = FakeClock(currentMillis = 1_700_100_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        turnsDao = InMemoryConversationTurnDao()
        kakaoDao = InMemoryKakaoMessageDao()
        auditDao = InMemoryAuditEntryDao()
        undoDao = InMemoryPendingUndoDao()
        runner = RetentionCleanupRunner(
            settingsRepository = FakeSettingsRepository(UserSettings(retentionTtl = RetentionTtl.HOURS_24)),
            conversationTurnDao = turnsDao,
            kakaoMessageDao = kakaoDao,
            pendingUndoDao = undoDao,
            auditRepository = AuditRepository(auditDao, clock),
            clock = clock,
        )
    }

    @Test
    fun `purges rows older than 24h while keeping fresh entries`() = runBlocking<Unit> {
        val now = clock.nowMillis()
        seedTestRows(now = now, staleTs = now - (25L * 3_600_000L), freshTs = now - (2L * 3_600_000L))

        val worker = TestListenableWorkerBuilder<TtlCleanupWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = TtlCleanupWorker(appContext, workerParameters, runner)
            })
            .build()

        val result = worker.doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(turnsDao.observeRecent().first().map { it.id }).containsExactly("fresh-turn")
        assertThat(kakaoDao.observeRecent().first().map { it.sender }).containsExactly("B")
        assertThat(auditDao.observeRecent().first().map { it.turnId }).containsExactly("fresh-turn")
        assertThat(undoDao.getById(1L)).isNull()
    }

    private suspend fun seedTestRows(
        now: Long,
        staleTs: Long,
        freshTs: Long,
    ) {
        turnsDao.upsert(
            ConversationTurnEntity("old-turn", staleTs, "옛날", "VOICE", "[]", "RESPONDING", "답", false),
        )
        turnsDao.upsert(
            ConversationTurnEntity("fresh-turn", freshTs, "최근", "TEXT", "[]", "RESPONDING", "답", false),
        )
        kakaoDao.insertIfNew(
            KakaoMessageEntity(
                roomKey = "r1",
                roomName = "방",
                isGroup = false,
                sender = "A",
                text = "구",
                postedAtEpochMs = staleTs,
                contentHidden = false,
                readByAssistant = false,
                dedupHash = "h1",
            ),
        )
        kakaoDao.insertIfNew(
            KakaoMessageEntity(
                roomKey = "r2",
                roomName = "방2",
                isGroup = false,
                sender = "B",
                text = "신",
                postedAtEpochMs = freshTs,
                contentHidden = false,
                readByAssistant = false,
                dedupHash = "h2",
            ),
        )
        auditDao.insert(
            AuditEntryEntity(
                turnId = "old-turn",
                tsEpochMs = staleTs,
                tool = "t",
                risk = "R0_READ",
                summary = "s",
                argsJson = "{}",
                decision = "AUTO",
                result = "SUCCESS",
                errorCode = null,
            ),
        )
        auditDao.insert(
            AuditEntryEntity(
                turnId = "fresh-turn",
                tsEpochMs = freshTs,
                tool = "t",
                risk = "R0_READ",
                summary = "s",
                argsJson = "{}",
                decision = "AUTO",
                result = "SUCCESS",
                errorCode = null,
            ),
        )
        undoDao.insert(PendingUndoEntity(auditId = 1L, undoSpecJson = "{}", expiresAtEpochMs = now - 1_000L))
    }
}
