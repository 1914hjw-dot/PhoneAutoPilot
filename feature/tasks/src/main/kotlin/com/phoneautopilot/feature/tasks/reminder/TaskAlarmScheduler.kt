package com.phoneautopilot.feature.tasks.reminder

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules and cancels exact reminder alarms for local tasks with Doze-safe delivery.
 */
@Singleton
class TaskAlarmScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val alarmManager: AlarmManager?
        get() = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    @SuppressLint("MissingPermission")
    fun scheduleReminder(taskId: Long, triggerAtEpochMs: Long, title: String) {
        val manager = alarmManager ?: return
        val pendingIntent = buildPendingIntent(taskId, title)
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }
        if (canExact) {
            runCatching {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pendingIntent)
            }.onFailure {
                manager.setWindow(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, 60_000L, pendingIntent)
            }
        } else {
            manager.setWindow(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, 60_000L, pendingIntent)
        }
    }

    fun cancelReminder(taskId: Long) {
        val manager = alarmManager ?: return
        manager.cancel(buildPendingIntent(taskId, ""))
    }

    private fun buildPendingIntent(taskId: Long, title: String): PendingIntent {
        val intent = Intent(context, TaskReminderReceiver::class.java).apply {
            action = ACTION_TASK_REMINDER
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_TASK_TITLE, title)
        }
        return PendingIntent.getBroadcast(
            context,
            taskId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_TASK_REMINDER = "com.phoneautopilot.action.TASK_REMINDER"
        const val ACTION_TASK_COMPLETE = "com.phoneautopilot.action.TASK_COMPLETE"
        const val ACTION_TASK_SNOOZE = "com.phoneautopilot.action.TASK_SNOOZE"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_TASK_TITLE = "extra_task_title"
    }
}
