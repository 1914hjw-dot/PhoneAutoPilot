package com.phoneautopilot.feature.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.audit.AuditRepository
import com.phoneautopilot.core.database.DatabaseWiper
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.MemoryKind
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryAuditEntryDao
import com.phoneautopilot.core.testing.InMemoryConversationTurnDao
import com.phoneautopilot.core.testing.InMemoryKakaoMessageDao
import com.phoneautopilot.core.testing.InMemoryPendingUndoDao
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `toggles R1 policy mode adds aliases runs TTL cleanup and wipes all data`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val settings = FakeSettingsRepository(UserSettings())
        val turnDao = InMemoryConversationTurnDao()
        val kakaoDao = InMemoryKakaoMessageDao()
        val auditDao = InMemoryAuditEntryDao()
        val undoDao = InMemoryPendingUndoDao()
        val auditRepo = AuditRepository(auditDao, clock)
        val memoryRepo = mockk<MemoryRepository>(relaxed = true) {
            every { observeAll() } returns MutableStateFlow(emptyList())
        }
        val cleanupRunner = RetentionCleanupRunner(settings, turnDao, kakaoDao, undoDao, auditRepo, clock)
        val wiper = mockk<DatabaseWiper>(relaxed = true)

        turnDao.upsert(
            ConversationTurnEntity(
                id = "old",
                startedAtEpochMs = clock.nowMillis() - 90_000_000L,
                inputText = "어제 대화",
                inputMode = "TEXT",
                decisionJson = null,
                status = "DONE",
                responseText = "응답",
                tainted = false,
            ),
        )
        val vm = SettingsViewModel(context, settings, auditRepo, memoryRepo, turnDao, kakaoDao, wiper, cleanupRunner)

        vm.setR1PolicyMode(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
        assertThat(settings.current().r1PolicyMode).isEqualTo(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)

        vm.addAlias("팀방", "개발팀 단톡방")
        coVerify(exactly = 1) { memoryRepo.remember("팀방", "개발팀 단톡방", MemoryKind.ALIAS, any()) }

        vm.setRetentionTtl(RetentionTtl.OFF)
        assertThat(turnDao.getRecent(10)).isEmpty()
        assertThat(vm.statusMessage.value).contains("정리")

        vm.wipeAllDataCryptographically()
        coVerify(exactly = 1) { wiper.wipeAllData() }
        assertThat(settings.current().r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)
    }
}
