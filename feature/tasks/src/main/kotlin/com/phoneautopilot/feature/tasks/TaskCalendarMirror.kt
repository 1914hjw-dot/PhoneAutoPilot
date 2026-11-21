package com.phoneautopilot.feature.tasks

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mirrors due-dated tasks into a local Android calendar ("오토파일럿 할 일") so they also
 * appear inside Samsung Calendar without requiring any network account.
 */
@Singleton
class TaskCalendarMirror @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun hasCalendarPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun upsertMirrorEvent(existingEventId: Long?, title: String, dueAtEpochMs: Long, completed: Boolean): Long? {
        if (!hasCalendarPermission()) return null
        val calendarId = findOrCreateLocalTaskCalendar() ?: return null
        val localDate = Instant.ofEpochMilli(dueAtEpochMs).atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
        val utcStart = localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val utcEnd = utcStart + 86_400_000L
        val displayTitle = if (completed) "[완료] $title" else "[할 일] $title"

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, displayTitle)
            put(CalendarContract.Events.DTSTART, utcStart)
            put(CalendarContract.Events.DTEND, utcEnd)
            put(CalendarContract.Events.ALL_DAY, 1)
            put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
        }

        if (existingEventId != null && existingEventId > 0L) {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingEventId)
            val updated = context.contentResolver.update(uri, values, null, null)
            if (updated > 0) return existingEventId
        }
        val inserted = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return null
        return ContentUris.parseId(inserted)
    }

    fun deleteMirrorEvent(eventId: Long?) {
        if (eventId == null || eventId <= 0L || !hasCalendarPermission()) return
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        context.contentResolver.delete(uri, null, null)
    }

    private fun findOrCreateLocalTaskCalendar(): Long? {
        val proj = arrayOf(CalendarContract.Calendars._ID)
        val sel = "${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND ${CalendarContract.Calendars.ACCOUNT_TYPE} = ?"
        val args = arrayOf(LOCAL_ACCOUNT_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL)
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, sel, args, null)?.use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val cv = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, LOCAL_CALENDAR_DISPLAY)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_CALENDAR_DISPLAY)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF0284C7.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
        }
        return context.contentResolver.insert(uri, cv)?.let { ContentUris.parseId(it) }
    }

    private companion object {
        const val LOCAL_ACCOUNT_NAME = "PhoneAutoPilotLocal"
        const val LOCAL_CALENDAR_DISPLAY = "오토파일럿 할 일"
    }
}
