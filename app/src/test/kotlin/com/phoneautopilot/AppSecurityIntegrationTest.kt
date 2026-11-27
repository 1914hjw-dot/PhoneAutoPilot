package com.phoneautopilot

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.ModelDownloadController
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelDownloadStartResult
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.llm.runtime.ModelManager
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryModelInfoDao
import com.phoneautopilot.core.testing.TestDispatcherProvider
import com.phoneautopilot.core.voice.WakeWordForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppSecurityIntegrationTest {

    @Before
    fun setUpDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDownDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `manifest restricts network to ADR-007 model downloads and blocks cleartext`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val permissions = info.requestedPermissions?.toList().orEmpty()
        assertThat(permissions).contains(Manifest.permission.INTERNET)
        assertThat(permissions).contains(Manifest.permission.ACCESS_NETWORK_STATE)
        assertThat(permissions).contains(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        assertThat(permissions).doesNotContain(Manifest.permission.ACCESS_WIFI_STATE)
        assertThat(permissions).doesNotContain(Manifest.permission.CHANGE_NETWORK_STATE)
        assertThat(permissions).contains(Manifest.permission.READ_CALENDAR)
        assertThat(permissions).contains(Manifest.permission.WRITE_CALENDAR)
        assertThat(context.applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC).isEqualTo(0)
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

    @Test
    fun `onboardingViewModel configures dual R1 mode retention TTL download and Kakao consent`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val settingsRepo = FakeSettingsRepository()
        val modelManager = ModelManager(context, InMemoryModelInfoDao(), clock, TestDispatcherProvider())
        val downloadController = FakeOnboardingDownloadController()
        val vm = OnboardingViewModel(settingsRepo, modelManager, downloadController, clock)

        assertThat(settingsRepo.current().selectedModelId).isEqualTo(KnownModelCatalog.DEFAULT_MODEL_ID)
        vm.startModelDownload(KnownModelCatalog.DEFAULT_MODEL_ID)
        assertThat(downloadController.startedIds).containsExactly(KnownModelCatalog.DEFAULT_MODEL_ID)
        vm.cancelModelDownload(KnownModelCatalog.DEFAULT_MODEL_ID)
        assertThat(downloadController.cancelledIds).containsExactly(KnownModelCatalog.DEFAULT_MODEL_ID)

        vm.setR1PolicyMode(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
        assertThat(settingsRepo.current().r1PolicyMode).isEqualTo(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)

        vm.setR1PolicyMode(R1PolicyMode.ALLOW_WITH_5S_UNDO)
        assertThat(settingsRepo.current().r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)

        vm.setRetentionTtl(RetentionTtl.HOURS_24)
        assertThat(settingsRepo.current().retentionTtl).isEqualTo(RetentionTtl.HOURS_24)

        clock.advanceBy(12_345L)
        vm.acceptKakaoRiskConsent(true)
        assertThat(settingsRepo.current().kakaoRiskConsentAccepted).isTrue()
        assertThat(settingsRepo.current().kakaoRiskConsentTimestampMs).isEqualTo(clock.nowMillis())

        vm.completeOnboarding()
        assertThat(settingsRepo.current().onboardingCompleted).isTrue()
    }

    @Test
    fun `wake word foreground service stops safely on ACTION_STOP or without mic permission`() {
        val controller = Robolectric.buildService(WakeWordForegroundService::class.java)
        val service = controller.create().get()

        val stopResult = service.onStartCommand(
            Intent().setAction(WakeWordForegroundService.ACTION_STOP),
            0,
            1,
        )
        assertThat(stopResult).isEqualTo(Service.START_NOT_STICKY)

        val noMicResult = service.onStartCommand(Intent(), 0, 2)
        assertThat(noMicResult).isEqualTo(Service.START_NOT_STICKY)
        controller.destroy()
    }
}

private class FakeOnboardingDownloadController : ModelDownloadController {
    val startedIds = mutableListOf<String>()
    val cancelledIds = mutableListOf<String>()
    private val state = MutableStateFlow(
        KnownModelCatalog.models.associate { spec ->
            spec.id to ModelDownloadSnapshot(
                modelId = spec.id,
                status = ModelInstallStatus.NOT_INSTALLED,
                totalBytes = spec.expectedSizeBytes,
            )
        },
    )

    override fun observeDownloads(): Flow<Map<String, ModelDownloadSnapshot>> = state

    override suspend fun startDownload(modelId: String): ModelDownloadStartResult {
        startedIds += modelId
        return ModelDownloadStartResult.Started
    }

    override suspend fun cancelDownload(modelId: String) {
        cancelledIds += modelId
    }

    override suspend fun deleteModel(modelId: String) = Unit
}
