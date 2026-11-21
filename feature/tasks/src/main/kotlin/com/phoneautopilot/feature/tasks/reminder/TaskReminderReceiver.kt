package com.phoneautopilot.feature.tasks.reminder

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phoneautopilot.feature.tasks.TaskRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles task reminder triggers and inline notification actions ("완료" / "10분 뒤 다시").
 */
@AndroidEntryPoint
class TaskReminderReceiver : BroadcastReceiver() {

    @Inject lateinit var taskRepository: TaskRepository

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getLongExtra(TaskAlarmScheduler.EXTRA_TASK_ID, -1L)
        if (taskId <= 0L) return
        val title = intent.getStringExtra(TaskAlarmScheduler.EXTRA_TASK_TITLE) ?: "할 일 알림"

        when (intent.action) {
            TaskAlarmScheduler.ACTION_TASK_REMINDER -> showNotification(context, taskId, title)
            TaskAlarmScheduler.ACTION_TASK_COMPLETE -> handleAsync(goAsync()) {
                taskRepository.completeTask(taskId)
                NotificationManagerCompat.from(context).cancel(taskId.toInt())
            }
            TaskAlarmScheduler.ACTION_TASK_SNOOZE -> handleAsync(goAsync()) {
                taskRepository.snoozeReminder(taskId, delayMinutes = 10)
                NotificationManagerCompat.from(context).cancel(taskId.toInt())
            }
        }
    }

    private fun handleAsync(pendingResult: PendingResult, block: suspend () -> Unit) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                block()
            } finally {
                pendingResult.finish()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun showNotification(context: Context, taskId: Long, title: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "할 일 리마인더",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = "오토파일럿 할 일 알림" }
        nm.createNotificationChannel(channel)

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val completeIntent = PendingIntent.getBroadcast(
            context,
            taskId.toInt() * 10 + 1,
            Intent(context, TaskReminderReceiver::class.java).apply {
                action = TaskAlarmScheduler.ACTION_TASK_COMPLETE
                putExtra(TaskAlarmScheduler.EXTRA_TASK_ID, taskId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozeIntent = PendingIntent.getBroadcast(
            context,
            taskId.toInt() * 10 + 2,
            Intent(context, TaskReminderReceiver::class.java).apply {
                action = TaskAlarmScheduler.ACTION_TASK_SNOOZE
                putExtra(TaskAlarmScheduler.EXTRA_TASK_ID, taskId)
                putExtra(TaskAlarmScheduler.EXTRA_TASK_TITLE, title)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("할 일 알림")
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "완료", completeIntent)
            .addAction(0, "10분 뒤 다시", snoozeIntent)
            .build()

        NotificationManagerCompat.from(context).notify(taskId.toInt(), notification)
    }

    private companion object {
        const val CHANNEL_ID = "autopilot_task_reminders"
    }
}

/**
 * Reschedules pending local task reminders across reboot, clock/timezone shifts, and app updates.
 */
@AndroidEntryPoint
class BootCompletedReceiver : BroadcastReceiver() {

    @Inject lateinit var taskRepository: TaskRepository

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action in SUPPORTED_ACTIONS) {
            val pending = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    taskRepository.rescheduleAllUpcomingReminders()
                } finally {
                    pending.finish()
                }
            }
        }
    }

    private companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
