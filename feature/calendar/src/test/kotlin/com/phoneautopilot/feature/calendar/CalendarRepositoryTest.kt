package com.phoneautopilot.feature.calendar

import android.content.Context
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.testing.FakeClock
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
}
