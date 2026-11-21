package com.phoneautopilot.feature.tasks

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryTaskItemDao
import com.phoneautopilot.feature.tasks.reminder.TaskAlarmScheduler
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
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

    @Test
    fun `task tools create query update complete delete and undo tasks`() = runBlocking<Unit> {
        val timeParser = KoreanTimeParser()
        val createTool = CreateTaskTool(repo, timeParser, clock)
        val queryTool = QueryTasksTool(repo)
        val completeTool = CompleteTaskTool(repo)
        val updateTool = UpdateTaskTool(repo, timeParser, clock)
        val deleteTool = DeleteTaskTool(repo)
        val ctx = TurnContext("t-task", clock.nowMillis(), "할 일", InputMode.TEXT)

        val createOutcome = createTool.resolve(
            buildJsonObject {
                put("title", "보고서 작성")
                put("due_expr", "오늘 오후 5시")
                put("priority", "high")
            },
            ctx,
        ) as ResolveOutcome.Ready
        val createResult = createTool.execute(createOutcome.proposal, ctx) as ToolResult.Success
        val createdId = createResult.data["taskId"]?.jsonPrimitive?.content.orEmpty()
        assertThat(createdId).isNotEmpty()
        assertThat(repo.queryTasks("all")).hasSize(1)

        assertThat(createTool.undo(mapOf("taskId" to createdId))).isTrue()
        assertThat(repo.queryTasks("all")).isEmpty()

        val created2 = (
            createTool.resolve(buildJsonObject { put("title", "장보기") }, ctx) as ResolveOutcome.Ready
            ).let { createTool.execute(it.proposal, ctx) as ToolResult.Success }
        assertThat(created2.userMessage).contains("장보기")

        val queryOut = (queryTool.resolve(buildJsonObject { put("filter", "all") }, ctx) as ResolveOutcome.Ready)
            .let { queryTool.execute(it.proposal, ctx) as ToolResult.Success }
        assertThat(queryOut.userMessage).contains("장보기")

        val updateOut = (
            updateTool.resolve(
                buildJsonObject {
                    put("target", "장보기")
                    putJsonObject("changes") { put("title", "마트 장보기") }
                },
                ctx,
            ) as ResolveOutcome.Ready
            ).let { updateTool.execute(it.proposal, ctx) as ToolResult.Success }
        assertThat(updateOut.userMessage).contains("수정했어요")
        assertThat(repo.queryTasks("all").map { it.title }).containsExactly("마트 장보기")

        val completeReady = completeTool.resolve(buildJsonObject { put("target", "마트 장보기") }, ctx) as ResolveOutcome.Ready
        val completeRes = completeTool.execute(completeReady.proposal, ctx) as ToolResult.Success
        assertThat(completeRes.userMessage).contains("마트 장보기")
        assertThat(repo.queryTasks("completed")).hasSize(1)

        val deleteReady = deleteTool.resolve(buildJsonObject { put("target", "마트 장보기") }, ctx) as ResolveOutcome.Ready
        deleteTool.execute(deleteReady.proposal, ctx)
        assertThat(repo.queryTasks("all")).isEmpty()
    }
}
