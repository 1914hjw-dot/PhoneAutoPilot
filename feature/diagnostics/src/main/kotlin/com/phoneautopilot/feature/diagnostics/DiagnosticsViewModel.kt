package com.phoneautopilot.feature.diagnostics

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoneautopilot.core.a11y.AutoPilotAccessibilityService
import com.phoneautopilot.core.a11y.KakaoHealthChecker
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.common.DeviceStateProvider
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.ModelDownloadController
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelDownloadStartResult
import com.phoneautopilot.core.llm.runtime.ModelImportProgress
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.llm.runtime.ModelManager
import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.KakaoHealthStatus
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.ModelBenchmarkResult
import com.phoneautopilot.core.model.ModelConfig
import com.phoneautopilot.core.model.UiNodeSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.Locale
import javax.inject.Inject

/**
 * Snapshot of all Android runtime and special permissions needed for PhoneAutoPilot.
 */
data class PermissionStatusSummary(
    val calendarGranted: Boolean = false,
    val microphoneGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val exactAlarmGranted: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val kakaoVersionCode: Long? = null,
    val networkRestrictedToModelDownload: Boolean = true,
)

/**
 * UI state for model management, benchmarking, Kakao selector verification, and permissions.
 */
data class DiagnosticsUiState(
    val permissions: PermissionStatusSummary = PermissionStatusSummary(),
    val importProgress: ModelImportProgress? = null,
    val lastBenchmark: ModelBenchmarkResult? = null,
    val kakaoHealth: KakaoHealthStatus? = null,
    val isRunningHealthCheck: Boolean = false,
    val isBenchmarking: Boolean = false,
    val uiTreePreviewLines: List<String> = emptyList(),
    val statusMessage: String? = null,
)

/**
 * ViewModel backing [DiagnosticsScreen].
 */
@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelManager: ModelManager,
    private val modelDownloadController: ModelDownloadController,
    private val llmEngine: LlmEngine,
    private val settingsRepository: SettingsRepository,
    private val kakaoHealthChecker: KakaoHealthChecker,
    private val uiDriver: UiAutomationDriver,
    private val deviceStateProvider: DeviceStateProvider,
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true }

    val models: StateFlow<List<ModelInfoEntity>> = modelManager.observeModels().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList(),
    )

    val downloadStates: StateFlow<Map<String, ModelDownloadSnapshot>> =
        modelDownloadController.observeDownloads().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = KnownModelCatalog.models.associate { spec ->
                spec.id to ModelDownloadSnapshot(
                    modelId = spec.id,
                    status = ModelInstallStatus.NOT_INSTALLED,
                    totalBytes = spec.expectedSizeBytes,
                )
            },
        )

    val settings: StateFlow<UserSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UserSettings(),
    )

    val engineState: StateFlow<EngineState> = llmEngine.state

    val modelsFolderPath: String
        get() = modelManager.modelsDirectory.absolutePath

    private val uiStateMutable = MutableStateFlow(DiagnosticsUiState())
    val uiState: StateFlow<DiagnosticsUiState> = uiStateMutable.asStateFlow()

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val calendarOk = hasPermission(Manifest.permission.READ_CALENDAR) &&
            hasPermission(Manifest.permission.WRITE_CALENDAR)
        val micOk = hasPermission(Manifest.permission.RECORD_AUDIO)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val alarmMgr = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val exactAlarmOk = alarmMgr?.canScheduleExactAlarms() ?: false
        val listenerOk = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        val overlayOk = Settings.canDrawOverlays(context)
        val kakaoVer = deviceStateProvider.getPackageVersionCode(AutoPilotAccessibilityService.KAKAOTALK_PACKAGE)
        val cleartextDisabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) == 0
        val noExtraNetPerms = !hasDeclaredPermission(Manifest.permission.ACCESS_WIFI_STATE) &&
            !hasDeclaredPermission(Manifest.permission.CHANGE_NETWORK_STATE)

        uiStateMutable.update {
            it.copy(
                permissions = PermissionStatusSummary(
                    calendarGranted = calendarOk,
                    microphoneGranted = micOk,
                    notificationsGranted = notifOk,
                    exactAlarmGranted = exactAlarmOk,
                    notificationListenerEnabled = listenerOk,
                    accessibilityEnabled = uiDriver.isServiceConnected,
                    overlayGranted = overlayOk,
                    kakaoVersionCode = kakaoVer,
                    networkRestrictedToModelDownload = cleartextDisabled && noExtraNetPerms,
                ),
            )
        }
    }

    fun scanLocalModels() {
        viewModelScope.launch {
            val found = modelManager.scanLocalModels()
            uiStateMutable.update {
                it.copy(statusMessage = "로컬 모델 스캔 완료: ${found.size}개 발견")
            }
        }
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch {
            modelManager.importFromUri(uri).collect { progress ->
                val msg = when (progress) {
                    is ModelImportProgress.Completed -> "모델 가져오기 완료: ${progress.model.fileName}"
                    is ModelImportProgress.Failed -> progress.reason
                    else -> null
                }
                uiStateMutable.update { state ->
                    state.copy(
                        importProgress = progress,
                        statusMessage = msg ?: state.statusMessage,
                    )
                }
            }
        }
    }

    fun selectAndLoadModel(model: ModelInfoEntity) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(selectedModelId = model.id) }
            val backend = settings.value.preferredBackend
            llmEngine.load(
                ModelConfig(
                    modelId = model.id,
                    modelPath = model.localPath,
                    preferredBackend = backend,
                ),
            )
            uiStateMutable.update { it.copy(statusMessage = "${model.fileName} (${backend.name}) 로드를 요청했어요.") }
        }
    }

    fun switchBackend(backend: ModelBackend) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(preferredBackend = backend) }
        }
    }

    fun runBenchmark(model: ModelInfoEntity) {
        viewModelScope.launch {
            uiStateMutable.update { it.copy(isBenchmarking = true) }
            val backend = settings.value.preferredBackend
            val result = llmEngine.benchmark(
                ModelConfig(
                    modelId = model.id,
                    modelPath = model.localPath,
                    preferredBackend = backend,
                ),
            )
            modelManager.saveBenchmark(model.id, json.encodeToString(result))
            val tokSec = String.format(Locale.US, "%.1f", result.tokensPerSecond)
            uiStateMutable.update {
                it.copy(
                    isBenchmarking = false,
                    lastBenchmark = result,
                    statusMessage = "벤치마크 완료: TTFT ${result.ttftMs}ms / $tokSec tok/s",
                )
            }
        }
    }

    fun startModelDownload(modelId: String) {
        viewModelScope.launch {
            val result = modelDownloadController.startDownload(modelId)
            val message = when (result) {
                ModelDownloadStartResult.Started -> {
                    settingsRepository.update { it.copy(selectedModelId = modelId) }
                    "백그라운드 모델 다운로드를 시작했어요. 화면이 꺼져도 이어받기로 안전하게 진행돼요."
                }
                ModelDownloadStartResult.AlreadyInstalled -> {
                    settingsRepository.update { it.copy(selectedModelId = modelId) }
                    "이미 무결성이 검증된 모델이 설치되어 있어요."
                }
                is ModelDownloadStartResult.InsufficientStorage ->
                    "저장 공간이 부족해요. 최소 ${result.requiredMb}MB 여유 공간이 필요해요. (현재 ${result.availableMb}MB)"
                ModelDownloadStartResult.InvalidModel ->
                    "지원하지 않는 모델 ID입니다."
            }
            uiStateMutable.update { it.copy(statusMessage = message) }
        }
    }

    fun cancelModelDownload(modelId: String) {
        viewModelScope.launch {
            modelDownloadController.cancelDownload(modelId)
            uiStateMutable.update { it.copy(statusMessage = "모델 다운로드를 취소하고 임시 파일을 정리했어요.") }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            if (settings.value.selectedModelId == modelId) {
                llmEngine.unload()
            }
            modelDownloadController.deleteModel(modelId)
            uiStateMutable.update { it.copy(statusMessage = "모델 파일을 삭제했어요.") }
        }
    }

    fun runKakaoHealthCheck() {
        viewModelScope.launch {
            uiStateMutable.update { it.copy(isRunningHealthCheck = true) }
            val status = kakaoHealthChecker.runSelfTest()
            uiStateMutable.update {
                it.copy(
                    isRunningHealthCheck = false,
                    kakaoHealth = status,
                    statusMessage = if (status.degradedToHandoffOnly) {
                        "일부 카톡 UI 요소가 달라져 공유 화면 모드로 안전 전환했어요."
                    } else {
                        "카톡 UI 호환성 점검 통과 (${status.passedTargets.size}/${status.passedTargets.size + status.failedTargets.size})"
                    },
                )
            }
        }
    }

    fun captureUiTreeSummary() {
        val tree = uiDriver.snapshot()
        if (tree == null) {
            uiStateMutable.update {
                it.copy(uiTreePreviewLines = listOf("접근성 서비스가 꺼져 있거나 현재 창 트리를 읽을 수 없어요."))
            }
            return
        }
        val lines = mutableListOf("패키지: ${tree.packageName}")
        tree.root?.let { flattenNodes(it, depth = 0, out = lines, maxLines = 25) }
        uiStateMutable.update { it.copy(uiTreePreviewLines = lines) }
    }

    fun clearStatusMessage() {
        uiStateMutable.update { it.copy(statusMessage = null) }
    }

    private fun flattenNodes(
        node: UiNodeSnapshot,
        depth: Int,
        out: MutableList<String>,
        maxLines: Int,
    ) {
        if (out.size >= maxLines) return
        val indent = "  ".repeat(depth.coerceAtMost(6))
        val idPart = node.viewId?.substringAfter(":id/") ?: "-"
        val flags = buildList {
            if (node.clickable) add("click")
            if (node.editable) add("edit")
        }.joinToString(",")
        val simpleClass = node.className?.substringAfterLast('.').orEmpty()
        out += "$indent[$idPart] $simpleClass ($flags)"
        node.children.forEach { child -> flattenNodes(child, depth + 1, out, maxLines) }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasDeclaredPermission(permission: String): Boolean =
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
            info.requestedPermissions?.contains(permission) == true
        }.getOrDefault(false)
}
