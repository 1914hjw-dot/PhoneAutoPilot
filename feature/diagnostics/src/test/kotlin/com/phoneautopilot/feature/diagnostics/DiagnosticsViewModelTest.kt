package com.phoneautopilot.feature.diagnostics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.a11y.KakaoHealthChecker
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.ModelDownloadController
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelDownloadStartResult
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.llm.runtime.ModelManager
import com.phoneautopilot.core.model.KakaoHealthStatus
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeDeviceStateProvider
import com.phoneautopilot.core.testing.FakeLlmEngine
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryModelInfoDao
import com.phoneautopilot.core.testing.TestDispatcherProvider
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiagnosticsViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `checks ADR-007 security scans models manages downloads runs benchmark and checks Kakao health`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val settings = FakeSettingsRepository()
        val modelDao = InMemoryModelInfoDao()
        val manager = ModelManager(context, modelDao, clock, TestDispatcherProvider())
        val downloadController = FakeDiagnosticsDownloadController(manager)
        val llm = FakeLlmEngine()
        val healthChecker = mockk<KakaoHealthChecker> {
            coEvery { runSelfTest() } returns KakaoHealthStatus(
                kakaoVersionCode = 1L,
                passedTargets = listOf("search_button", "chat_input", "send_button"),
                failedTargets = emptyList(),
                degradedToHandoffOnly = false,
                checkedAtEpochMs = clock.nowMillis(),
            )
        }
        val uiDriver = mockk<UiAutomationDriver>(relaxed = true)
        val vm = DiagnosticsViewModel(
            context = context,
            modelManager = manager,
            modelDownloadController = downloadController,
            llmEngine = llm,
            settingsRepository = settings,
            kakaoHealthChecker = healthChecker,
            uiDriver = uiDriver,
            deviceStateProvider = FakeDeviceStateProvider(),
        )

        assertThat(vm.uiState.value.permissions.networkRestrictedToModelDownload).isTrue()
        vm.switchBackend(ModelBackend.CPU)
        assertThat(settings.current().preferredBackend).isEqualTo(ModelBackend.CPU)

        vm.startModelDownload("gemma-4-E2B-it")
        assertThat(downloadController.started).containsExactly("gemma-4-E2B-it")
        assertThat(settings.current().selectedModelId).isEqualTo("gemma-4-E2B-it")

        downloadController.nextResult = ModelDownloadStartResult.InsufficientStorage(3072L, 512L)
        vm.startModelDownload("gemma-4-E4B-it")
        assertThat(vm.uiState.value.statusMessage).contains("저장 공간이 부족")

        vm.cancelModelDownload("gemma-4-E2B-it")
        assertThat(downloadController.cancelled).containsExactly("gemma-4-E2B-it")

        val dummyModel = File(manager.modelsDirectory, "gemma-4-E2B-it-diag.litertlm")
        dummyModel.writeBytes("weights".toByteArray())
        try {
            vm.scanLocalModels()
            val model = modelDao.observeAll().first().single()
            vm.runBenchmark(model)
            assertThat(vm.uiState.value.lastBenchmark).isNotNull()
            assertThat(vm.uiState.value.isBenchmarking).isFalse()

            vm.deleteModel("gemma-4-E2B-it")
            assertThat(downloadController.deleted).containsExactly("gemma-4-E2B-it")

            vm.runKakaoHealthCheck()
            assertThat(vm.uiState.value.kakaoHealth?.degradedToHandoffOnly).isFalse()
            assertThat(vm.uiState.value.statusMessage).contains("통과")
        } finally {
            dummyModel.delete()
        }
    }
}

private class FakeDiagnosticsDownloadController(
    private val modelManager: ModelManager,
) : ModelDownloadController {
    var nextResult: ModelDownloadStartResult = ModelDownloadStartResult.Started
    val started = mutableListOf<String>()
    val cancelled = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    private val snapshots = MutableStateFlow(
        KnownModelCatalog.models.associate { spec ->
            spec.id to ModelDownloadSnapshot(
                modelId = spec.id,
                status = ModelInstallStatus.NOT_INSTALLED,
                totalBytes = spec.expectedSizeBytes,
            )
        },
    )

    override fun observeDownloads(): Flow<Map<String, ModelDownloadSnapshot>> = snapshots

    override suspend fun startDownload(modelId: String): ModelDownloadStartResult {
        started += modelId
        return nextResult
    }

    override suspend fun cancelDownload(modelId: String) {
        cancelled += modelId
    }

    override suspend fun deleteModel(modelId: String) {
        deleted += modelId
        modelManager.deleteModel(modelId)
    }
}
