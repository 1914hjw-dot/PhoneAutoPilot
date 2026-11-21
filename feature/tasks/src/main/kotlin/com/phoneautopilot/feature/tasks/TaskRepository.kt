package com.phoneautopilot.feature.tasks

import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.TaskItemDao
import com.phoneautopilot.core.database.entity.TaskItemEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.feature.tasks.reminder.TaskAlarmScheduler
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local encrypted task repository coordinating Room persistence, exact reminder alarms,
 * and optional Samsung Calendar mirroring.
 */
@Singleton
class TaskRepository @Inject constructor(
    private val taskItemDao: TaskItemDao,
    private val alarmScheduler: TaskAlarmScheduler,
    private val calendarMirror: TaskCalendarMirror,
    private val settingsRepository: SettingsRepository,
    private val nameMatcher: KoreanNameMatcher,
    private val clock: AppClock,
) {
    fun observeAll(): Flow<List<TaskItemEntity>> = taskItemDao.observeAll()

    suspend fun createTask(
        title: String,
        dueAtEpochMs: Long? = null,
        dueAllDay: Boolean = false,
        remindAtEpochMs: Long? = null,
        priority: String = "normal",
        listName: String = "기본",
        notes: String = "",
    ): TaskItemEntity {
        val now = clock.nowMillis()
        val settings = settingsRepository.current()
        val mirrorId = if (settings.taskCalendarMirrorEnabled && dueAtEpochMs != null) {
            calendarMirror.upsertMirrorEvent(null, title, dueAtEpochMs, completed = false)
        } else {
            null
        }
        val entity = TaskItemEntity(
            title = title,
            notes = notes,
            dueAtEpochMs = dueAtEpochMs,
            dueAllDay = dueAllDay,
            remindAtEpochMs = remindAtEpochMs,
            priority = priority,
            listName = listName,
            completedAtEpochMs = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            calendarMirrorEventId = mirrorId,
        )
        val id = taskItemDao.insert(entity)
        val saved = entity.copy(id = id)
        if (remindAtEpochMs != null && remindAtEpochMs > now) {
            alarmScheduler.scheduleReminder(id, remindAtEpochMs, title)
        }
        return saved
    }

    suspend fun queryTasks(filter: String = "all", keyword: String? = null): List<TaskItemEntity> {
        val all = taskItemDao.getAll()
        val nowZdt = clock.nowZoned()
        val todayStart = nowZdt.toLocalDate().atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli()
        val todayEnd = nowZdt.toLocalDate().atTime(LocalTime.MAX).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli()

        val filtered = when (filter) {
            "completed" -> all.filter { it.completedAtEpochMs != null }
            "today" -> all.filter { task ->
                val due = task.dueAtEpochMs
                task.completedAtEpochMs == null && (due == null || due in todayStart..todayEnd)
            }
            "overdue" -> all.filter { task ->
                val due = task.dueAtEpochMs
                task.completedAtEpochMs == null && due != null && due < todayStart
            }
            else -> all.filter { it.completedAtEpochMs == null }
        }
        if (keyword.isNullOrBlank()) return filtered
        return filtered.filter { it.title.contains(keyword, ignoreCase = true) || nameMatcher.similarity(keyword, it.title) >= 0.6 }
    }

    suspend fun findMatches(keyword: String): List<TaskItemEntity> {
        val active = taskItemDao.getAll()
        return nameMatcher.match(keyword, active, { it.title }, minScore = 0.55).map { it.item }
    }

    suspend fun completeTask(taskId: Long): Boolean {
        val item = taskItemDao.getById(taskId) ?: return false
        val now = clock.nowMillis()
        taskItemDao.update(item.copy(completedAtEpochMs = now, updatedAtEpochMs = now))
        alarmScheduler.cancelReminder(taskId)
        val mirrorId = item.calendarMirrorEventId
        val dueAt = item.dueAtEpochMs
        if (mirrorId != null && dueAt != null) {
            calendarMirror.upsertMirrorEvent(mirrorId, item.title, dueAt, completed = true)
        }
        return true
    }

    suspend fun reopenTask(taskId: Long): Boolean {
        val item = taskItemDao.getById(taskId) ?: return false
        val now = clock.nowMillis()
        taskItemDao.update(item.copy(completedAtEpochMs = null, updatedAtEpochMs = now))
        val remindAt = item.remindAtEpochMs
        if (remindAt != null && remindAt > now) {
            alarmScheduler.scheduleReminder(taskId, remindAt, item.title)
        }
        return true
    }

    suspend fun updateTask(taskId: Long, title: String? = null, dueAtEpochMs: Long? = null, priority: String? = null): Boolean {
        val item = taskItemDao.getById(taskId) ?: return false
        val now = clock.nowMillis()
        val updated = item.copy(
            title = title?.takeIf { it.isNotBlank() } ?: item.title,
            dueAtEpochMs = dueAtEpochMs ?: item.dueAtEpochMs,
            priority = priority ?: item.priority,
            updatedAtEpochMs = now,
        )
        taskItemDao.update(updated)
        val updatedDue = updated.dueAtEpochMs
        if (updatedDue != null && settingsRepository.current().taskCalendarMirrorEnabled) {
            val newMirror = calendarMirror.upsertMirrorEvent(
                updated.calendarMirrorEventId,
                updated.title,
                updatedDue,
                updated.completedAtEpochMs != null,
            )
            if (newMirror != updated.calendarMirrorEventId) {
                taskItemDao.update(updated.copy(calendarMirrorEventId = newMirror))
            }
        }
        return true
    }

    suspend fun deleteTask(taskId: Long): Boolean {
        val item = taskItemDao.getById(taskId) ?: return false
        alarmScheduler.cancelReminder(taskId)
        calendarMirror.deleteMirrorEvent(item.calendarMirrorEventId)
        taskItemDao.deleteById(taskId)
        return true
    }

    suspend fun snoozeReminder(taskId: Long, delayMinutes: Int = 10): Boolean {
        val item = taskItemDao.getById(taskId) ?: return false
        val nextAt = clock.nowMillis() + delayMinutes * 60_000L
        taskItemDao.update(item.copy(remindAtEpochMs = nextAt, updatedAtEpochMs = clock.nowMillis()))
        alarmScheduler.scheduleReminder(taskId, nextAt, item.title)
        return true
    }

    suspend fun rescheduleAllUpcomingReminders() {
        val now = clock.nowMillis()
        val upcoming = taskItemDao.getUpcomingReminders(now)
        for (task in upcoming) {
            val at = task.remindAtEpochMs ?: continue
            alarmScheduler.scheduleReminder(task.id, at, task.title)
        }
    }

    fun formatDueLabel(dueAtEpochMs: Long?): String {
        if (dueAtEpochMs == null) return "기한 없음"
        return Instant.ofEpochMilli(dueAtEpochMs).atZone(ZoneId.of("Asia/Seoul")).toLocalDate().toString()
    }
}
