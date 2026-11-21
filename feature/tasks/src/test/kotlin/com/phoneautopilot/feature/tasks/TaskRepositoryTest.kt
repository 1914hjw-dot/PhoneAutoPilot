package com.phoneautopilot.feature.tasks

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryTaskItemDao
import com.phoneautopilot.feature.tasks.reminder.TaskAlarmScheduler
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskRepositoryTest {

    private lateinit var repo: TaskRepository
    private val clock = FakeClock()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        repo = TaskRepository(
            taskItemDao = InMemoryTaskItemDao(),
            alarmScheduler = TaskAlarmScheduler(context),
            calendarMirror = TaskCalendarMirror(context),
            settingsRepository = FakeSettingsRepository(),
            nameMatcher = KoreanNameMatcher(),
            clock = clock,
        )
    }

    @Test
    fun `creates queries completes snoozes and deletes tasks cleanly`() = runBlocking<Unit> {
        val todayMs = clock.nowMillis() + 3_600_000L
        val overdueMs = clock.nowMillis() - 3L * 86_400_000L
        val created = repo.createTask(title = "우유 사기", dueAtEpochMs = todayMs, remindAtEpochMs = todayMs)
        repo.createTask(title = "밀린 세금 납부", dueAtEpochMs = overdueMs)

        assertThat(repo.queryTasks("today").map { it.title }).containsExactly("우유 사기")
        assertThat(repo.queryTasks("overdue").map { it.title }).containsExactly("밀린 세금 납부")

        assertThat(repo.snoozeReminder(created.id, 10)).isTrue()
        assertThat(repo.completeTask(created.id)).isTrue()
        assertThat(repo.queryTasks("completed").map { it.title }).containsExactly("우유 사기")

        assertThat(repo.deleteTask(created.id)).isTrue()
        assertThat(repo.queryTasks("completed")).isEmpty()
    }
}
