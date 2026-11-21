package com.phoneautopilot.feature.calendar

import android.content.Context
import android.provider.CalendarContract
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
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CalendarRepositoryTest {

    @Test
    fun `all-day events use UTC timezone and ALL_DAY=1`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = CalendarRepository(context, KoreanNameMatcher(), FakeClock())
        val cv = repo.buildEventContentValues(
            CreateCalendarEventRequest(
                calendarId = 1L,
                title = "가족 여행",
                startMillis = 1_795_132_800_000L,
                endMillis = 1_795_219_200_000L,
                allDay = true,
                location = "제주도",
                description = "",
                rrule = null,
                durationIso = null,
                reminderMinutes = listOf(10),
            ),
        )
        assertThat(cv.getAsInteger(CalendarContract.Events.ALL_DAY)).isEqualTo(1)
        assertThat(cv.getAsString(CalendarContract.Events.EVENT_TIMEZONE)).isEqualTo("UTC")
        assertThat(cv.containsKey(CalendarContract.Events.DTEND)).isTrue()
    }

    @Test
    fun `recurring events use RRULE and DURATION and omit DTEND`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = CalendarRepository(context, KoreanNameMatcher(), FakeClock())
        val parsed = KoreanTimeParser().parse("매주 월요일 오전 9시", FakeClock().asJavaClock())
        assertThat(parsed).isInstanceOf(com.phoneautopilot.core.model.TimeResolution.Recurrence::class.java)
        val rec = parsed as com.phoneautopilot.core.model.TimeResolution.Recurrence

        val cv = repo.buildEventContentValues(
            CreateCalendarEventRequest(
                calendarId = 1L,
                title = "주간 회의",
                startMillis = rec.firstStartEpochMillis,
                endMillis = null,
                allDay = rec.isAllDay,
                location = "",
                description = "",
                rrule = rec.rrule,
                durationIso = rec.durationIso,
                reminderMinutes = listOf(10),
            ),
        )
        assertThat(cv.getAsString(CalendarContract.Events.RRULE)).isEqualTo("FREQ=WEEKLY;BYDAY=MO")
        assertThat(cv.getAsString(CalendarContract.Events.DURATION)).isEqualTo("PT1H")
        assertThat(cv.containsKey(CalendarContract.Events.DTEND)).isFalse()
    }

    @Test
    fun `calendar tools create query update delete detect conflicts and undo`() = runBlocking<Unit> {
        val clock = FakeClock()
        val timeParser = KoreanTimeParser()
        val settings = FakeSettingsRepository()
        val conflictEvent = CalendarEventSummary(9L, 1L, "기존 회의", 1_795_100_000_000L, 1_795_103_600_000L, false, "", "", null)
        val repo = mockk<CalendarRepository>(relaxed = true)
        every { repo.hasCalendarPermissions() } returns true
        every { repo.resolveCalendarId(any(), any()) } returns 1L
        every { repo.defaultSearchWindow() } returns (0L to 2_000_000_000_000L)
        every { repo.detectConflicts(any(), any()) } returns listOf(conflictEvent)
        every { repo.createEvent(any()) } returns 77L
        every { repo.getEventById(77L) } returns conflictEvent.copy(eventId = 77L, title = "치과")
        every { repo.buildEventViewUri(77L) } returns "content://com.android.calendar/events/77"
        every { repo.queryInstances(any(), any(), any()) } returns listOf(conflictEvent)
        every { repo.updateEvent(any(), any(), any(), any(), any()) } returns true
        every { repo.deleteEvent(any()) } returns true

        val ctx = TurnContext("t-cal", clock.nowMillis(), "캘린더", InputMode.TEXT)
        val createTool = CreateCalendarEventTool(repo, timeParser, settings, clock)
        val createReady = createTool.resolve(
            buildJsonObject { put("title", "치과"); put("start_expr", "내일 오후 3시") },
            ctx,
        ) as ResolveOutcome.Ready
        assertThat(createReady.proposal.resolvedArgs.warnings.single()).contains("기존 회의")
        val createRes = createTool.execute(createReady.proposal, ctx) as ToolResult.Success
        assertThat(createRes.deepLinkUri).contains("/77")
        assertThat(createTool.undo(mapOf("eventId" to "77"))).isTrue()

        val queryTool = QueryCalendarEventsTool(repo, timeParser, clock)
        val queryReady = queryTool.resolve(buildJsonObject { put("range_expr", "오늘") }, ctx) as ResolveOutcome.Ready
        val queryRes = queryTool.execute(queryReady.proposal, ctx) as ToolResult.Success
        assertThat(queryRes.userMessage).contains("기존 회의")

        val updateTool = UpdateCalendarEventTool(repo, timeParser, clock)
        val updateReady = updateTool.resolve(
            buildJsonObject {
                putJsonObject("target") { put("keyword", "기존 회의") }
                putJsonObject("changes") { put("title", "수정된 회의") }
            },
            ctx,
        ) as ResolveOutcome.Ready
        assertThat((updateTool.execute(updateReady.proposal, ctx) as ToolResult.Success).userMessage).contains("수정했어요")

        val deleteTool = DeleteCalendarEventTool(repo, timeParser, clock)
        val deleteReady = deleteTool.resolve(
            buildJsonObject { putJsonObject("target") { put("keyword", "기존 회의") } },
            ctx,
        ) as ResolveOutcome.Ready
        assertThat((deleteTool.execute(deleteReady.proposal, ctx) as ToolResult.Success).userMessage).contains("삭제했어요")
    }
}
