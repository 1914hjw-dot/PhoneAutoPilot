package com.phoneautopilot.core.voice

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.phoneautopilot.core.datastore.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Optional foreground microphone service listening for the wake word "쿼츠".
 * Disabled by default to preserve battery (< 0.2%/hr standby budget); runs strictly offline
 * and discards all audio buffers immediately without writing to storage.
 */
@AndroidEntryPoint
class WakeWordForegroundService : Service() {

    @Inject lateinit var asrEngine: AsrEngine

    @Inject lateinit var settingsRepository: SettingsRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var listenJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundWithNotification()
        startWakeWordLoop()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        listenJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "쿼츠 호출어 대기", NotificationManager.IMPORTANCE_LOW),
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("쿼츠 호출어 대기 중")
            .setContentText("'쿼츠'라고 부르면 어시스턴트가 열려요.")
            .setOngoing(true)
            .addAction(0, "끄기", stopIntent)
            .build()
        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun startWakeWordLoop() {
        listenJob?.cancel()
        listenJob = scope.launch {
            while (isActive) {
                if (!settingsRepository.current().wakeWordEnabled) {
                    stopSelf()
                    return@launch
                }
                asrEngine.listen(maxDurationMs = 8_000L).collect { event ->
                    val candidate = when (event) {
                        is AsrEvent.Partial -> event.text
                        is AsrEvent.Final -> event.text
                        else -> ""
                    }
                    if (matchesWakeWord(candidate)) {
                        Timber.i("Wake word detected")
                        val launch = Intent(ACTION_OPEN_ASSISTANT_OVERLAY).apply {
                            `package` = packageName
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { startActivity(launch) }
                    }
                }
                delay(500L)
            }
        }
    }

    companion object {
        const val WAKE_WORD = "쿼츠"
        const val ACTION_STOP = "com.phoneautopilot.action.STOP_WAKE_WORD"
        const val ACTION_OPEN_ASSISTANT_OVERLAY = "com.phoneautopilot.action.OPEN_OVERLAY"
        private const val CHANNEL_ID = "autopilot_wake_word"
        private const val NOTIF_ID = 7002

        fun matchesWakeWord(transcript: String): Boolean {
            val clean = transcript.replace(" ", "")
            return clean.contains("쿼츠") || clean.contains("쿼쯔") || clean.equals("quartz", ignoreCase = true)
        }
    }
}
