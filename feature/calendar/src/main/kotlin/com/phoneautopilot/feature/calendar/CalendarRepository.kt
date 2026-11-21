package com.phoneautopilot.feature.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

data class CalendarAccountInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val isPrimary: Boolean,
)

data class CalendarEventSummary(
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val location: String,
    val description: String,
    val rrule: String?,
)

data class CreateCalendarEventRequest(
    val calendarId: Long,
    val title: String,
    val startMillis: Long,
    val endMillis: Long?,
    val allDay: Boolean,
    val location: String,
    val description: String,
    val rrule: String?,
    val durationIso: String?,
    val reminderMinutes: List<Int>,
)

/**
 * Encapsulates Android [CalendarContract] read/write operations shared with Samsung Calendar & Google Calendar.
 */
@Singleton
class CalendarRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nameMatcher: KoreanNameMatcher,
    private val clock: AppClock,
) {
    fun hasCalendarPermissions(): Boolean {
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val write = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        return read && write
    }

    fun listWritableCalendars(): List<CalendarAccountInfo> {
        if (!hasCalendarPermissions()) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val args = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        val list = mutableListOf<CalendarAccountInfo>()
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, selection, args, null)?.use { c ->
            while (c.moveToNext()) {
                list += CalendarAccountInfo(
                    id = c.getLong(0),
                    displayName = c.getString(1).orEmpty(),
                    accountName = c.getString(2).orEmpty(),
                    isPrimary = c.getInt(3) == 1,
                )
            }
        }
        return list
    }

    fun resolveCalendarId(preferredId: Long, hint: String?): Long? {
        val calendars = listWritableCalendars()
        if (calendars.isEmpty()) return null
        if (!hint.isNullOrBlank()) {
            val matched = nameMatcher.match(hint, calendars, { it.displayName }, minScore = 0.5).firstOrNull()?.item
            if (matched != null) return matched.id
        }
        return calendars.firstOrNull { it.id == preferredId }?.id
            ?: calendars.firstOrNull { it.isPrimary }?.id
            ?: calendars.first().id
    }

    fun createEvent(req: CreateCalendarEventRequest): Long? {
        if (!hasCalendarPermissions()) return null
        val values = buildEventContentValues(req)
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return null
        val eventId = ContentUris.parseId(uri)
        if (eventId > 0L) {
            for (mins in req.reminderMinutes.distinct()) {
                val remValues = ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, eventId)
                    put(CalendarContract.Reminders.MINUTES, mins)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
                context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues)
            }
        }
        return eventId
    }

    internal fun buildEventContentValues(req: CreateCalendarEventRequest): ContentValues = ContentValues().apply {
        put(CalendarContract.Events.CALENDAR_ID, req.calendarId)
        put(CalendarContract.Events.TITLE, req.title)
        put(CalendarContract.Events.EVENT_LOCATION, req.location)
        put(CalendarContract.Events.DESCRIPTION, req.description)
        put(CalendarContract.Events.DTSTART, req.startMillis)
        if (req.allDay) {
            put(CalendarContract.Events.ALL_DAY, 1)
            put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
        } else {
            put(CalendarContract.Events.ALL_DAY, 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getTimeZone("Asia/Seoul").id)
        }
        if (!req.rrule.isNullOrBlank()) {
            // Android CalendarProvider requires DURATION and forbids DTEND when RRULE is specified.
            put(CalendarContract.Events.RRULE, req.rrule)
            put(CalendarContract.Events.DURATION, req.durationIso ?: if (req.allDay) "P1D" else "PT1H")
        } else {
            val fallbackEnd = req.startMillis + if (req.allDay) 86_400_000L else 3_600_000L
            put(CalendarContract.Events.DTEND, req.endMillis ?: fallbackEnd)
        }
    }

    fun queryInstances(startMillis: Long, endMillis: Long, keyword: String? = null): List<CalendarEventSummary> {
        if (!hasCalendarPermissions()) return emptyList()
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startMillis)
        ContentUris.appendId(builder, endMillis)
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.RRULE,
        )
        val out = mutableListOf<CalendarEventSummary>()
        context.contentResolver.query(builder.build(), projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                val item = CalendarEventSummary(
                    eventId = c.getLong(0),
                    calendarId = c.getLong(1),
                    title = c.getString(2).orEmpty(),
                    beginMillis = c.getLong(3),
                    endMillis = c.getLong(4),
                    allDay = c.getInt(5) == 1,
                    location = c.getString(6).orEmpty(),
                    description = c.getString(7).orEmpty(),
                    rrule = c.getString(8),
                )
                if (keyword.isNullOrBlank() || item.title.contains(keyword, ignoreCase = true) ||
                    nameMatcher.similarity(keyword, item.title) >= 0.6
                ) {
                    out += item
                }
            }
        }
        return out
    }

    fun detectConflicts(startMillis: Long, endMillis: Long): List<CalendarEventSummary> {
        return queryInstances(startMillis, endMillis).filter { !it.allDay && it.endMillis > startMillis && it.beginMillis < endMillis }
    }

    fun getEventById(eventId: Long): CalendarEventSummary? {
        if (!hasCalendarPermissions()) return null
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.RRULE,
        )
        context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                return CalendarEventSummary(
                    eventId = c.getLong(0),
                    calendarId = c.getLong(1),
                    title = c.getString(2).orEmpty(),
                    beginMillis = c.getLong(3),
                    endMillis = c.getLong(4),
                    allDay = c.getInt(5) == 1,
                    location = c.getString(6).orEmpty(),
                    description = c.getString(7).orEmpty(),
                    rrule = c.getString(8),
                )
            }
        }
        return null
    }

    fun updateEvent(eventId: Long, title: String?, startMillis: Long?, endMillis: Long?, location: String?): Boolean {
        if (!hasCalendarPermissions()) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val values = ContentValues().apply {
            if (!title.isNullOrBlank()) put(CalendarContract.Events.TITLE, title)
            if (startMillis != null) put(CalendarContract.Events.DTSTART, startMillis)
            if (endMillis != null) put(CalendarContract.Events.DTEND, endMillis)
            if (location != null) put(CalendarContract.Events.EVENT_LOCATION, location)
        }
        return context.contentResolver.update(uri, values, null, null) > 0
    }

    fun deleteEvent(eventId: Long): Boolean {
        if (!hasCalendarPermissions()) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return context.contentResolver.delete(uri, null, null) > 0
    }

    fun defaultSearchWindow(): Pair<Long, Long> {
        val now = clock.nowMillis()
        return (now - 7L * 86_400_000L) to (now + 30L * 86_400_000L)
    }

    fun buildEventViewUri(eventId: Long): String {
        return ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId).toString()
    }
}
