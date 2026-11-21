package com.phoneautopilot

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.voice.WakeWordForegroundService
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppSecurityIntegrationTest {

    @Test
    fun `manifest declares zero network permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val permissions = info.requestedPermissions?.toList().orEmpty()
        assertThat(permissions).doesNotContain(Manifest.permission.INTERNET)
        assertThat(permissions).doesNotContain(Manifest.permission.ACCESS_NETWORK_STATE)
        assertThat(permissions).contains(Manifest.permission.READ_CALENDAR)
        assertThat(permissions).contains(Manifest.permission.WRITE_CALENDAR)
    }

    @Test
    fun `wake word open overlay intent resolves to AssistOverlayActivity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(WakeWordForegroundService.ACTION_OPEN_ASSISTANT_OVERLAY).setPackage(context.packageName)
        val resolved = context.packageManager.queryIntentActivities(intent, 0)
        assertThat(resolved.map { it.activityInfo.name }).contains("com.phoneautopilot.assistant.AssistOverlayActivity")
    }

    @Test
    fun `wake word matches quartz variants`() {
        assertThat(WakeWordForegroundService.matchesWakeWord("쿼츠")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("헤이 쿼츠 내일 일정")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("하이 빅스비")).isFalse()
    }
}
