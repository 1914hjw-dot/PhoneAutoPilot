package com.phoneautopilot.feature.kakao.health

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phoneautopilot.core.a11y.AutoPilotAccessibilityService
import com.phoneautopilot.core.a11y.KakaoHealthChecker
import com.phoneautopilot.core.a11y.SelectorMatcher
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.KakaoHealthStatus
import com.phoneautopilot.feature.kakao.a11y.KakaoFlowOutcome
import com.phoneautopilot.feature.kakao.a11y.KakaoSendStateMachine
import com.phoneautopilot.feature.kakao.selectors.KakaoSelectorResolver
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verifies KakaoTalk UI selectors against "나와의 채팅" without sending any message (K11).
 * Automatically degrades K4-K7 to Handoff mode if any critical selector breaks.
 */
@Singleton
class KakaoHealthCheck @Inject constructor(
    private val stateMachine: KakaoSendStateMachine,
    private val driver: UiAutomationDriver,
    private val selectorResolver: KakaoSelectorResolver,
    private val deviceStateProvider: DeviceStateProvider,
    private val settingsRepository: SettingsRepository,
    private val clock: AppClock,
) : KakaoHealthChecker {
    override suspend fun runSelfTest(): KakaoHealthStatus {
        val version = deviceStateProvider.getPackageVersionCode(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) ?: 0L
        val openOutcome = stateMachine.openChat(recipient = "나와의 채팅", recipientType = "self")
        val criticalTargets = listOf("chat_input", "send_button", "message_list")
        val passed = mutableListOf<String>()
        val failed = mutableListOf<String>()

        if (openOutcome is KakaoFlowOutcome.Opened) {
            val tree = driver.snapshot()
            if (tree != null) {
                for (target in criticalTargets) {
                    val found = SelectorMatcher.findFirst(tree, selectorResolver.candidatesFor(target))
                    if (found != null) passed += target else failed += target
                }
            } else {
                failed += criticalTargets
            }
        } else {
            failed += criticalTargets
        }

        val degraded = failed.isNotEmpty()
        settingsRepository.update { it.copy(kakaoHandoffFallbackOnly = degraded) }
        return KakaoHealthStatus(
            kakaoVersionCode = version,
            passedTargets = passed,
            failedTargets = failed,
            degradedToHandoffOnly = degraded,
            checkedAtEpochMs = clock.nowMillis(),
        )
    }

    /** Evaluates selector compatibility against an offline snapshot tree (used in JVM tests & diagnostics). */
    fun evaluateSnapshot(versionCode: Long, tree: com.phoneautopilot.core.model.UiTree): KakaoHealthStatus {
        val targets = listOf("chat_input", "send_button", "message_list")
        val passed = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (t in targets) {
            if (SelectorMatcher.findFirst(tree, selectorResolver.candidatesFor(t)) != null) {
                passed += t
            } else {
                failed += t
            }
        }
        return KakaoHealthStatus(
            kakaoVersionCode = versionCode,
            passedTargets = passed,
            failedTargets = failed,
            degradedToHandoffOnly = failed.isNotEmpty(),
            checkedAtEpochMs = clock.nowMillis(),
        )
    }
}

/**
 * Detects KakaoTalk app updates (`PACKAGE_REPLACED`) and notifies the user to run Health Check (K11).
 */
class KakaoPackageUpdateReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_REPLACED) return
        val pkg = intent.data?.schemeSpecificPart ?: return
        if (pkg != AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) return
        Timber.i("KakaoTalk package update detected; notifying user for health check")

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "카카오톡 호환성 점검",
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        nm.createNotificationChannel(channel)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("카카오톡이 업데이트되었어요")
            .setContentText("오토파일럿 설정 > 진단에서 '카카오 헬스체크'를 실행해 주세요.")
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIF_ID, notif)
    }

    private companion object {
        const val CHANNEL_ID = "autopilot_kakao_health"
        const val NOTIF_ID = 7001
    }
}
