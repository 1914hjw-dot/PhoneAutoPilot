package com.phoneautopilot.feature.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.KnownModelSpec
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelImportProgress
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.KakaoHealthStatus
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.ModelBenchmarkResult
import java.util.Locale

/**
 * Diagnostics console for on-device Gemma 4 model management, S24 Ultra benchmark,
 * KakaoTalk UI selector compatibility check, and permission verification.
 */
@Composable
fun DiagnosticsScreen(
    modifier: Modifier = Modifier,
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) viewModel.importModel(uri)
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusMessage()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        DiagnosticsContent(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            viewModel = viewModel,
            models = models,
            downloadStates = downloadStates,
            settings = settings,
            engineState = engineState,
            uiState = uiState,
            onPickSaf = { modelPickerLauncher.launch(arrayOf("*/*")) },
            onOpenSystemAction = { action, withPackage -> openSystemSettings(context, action, withPackage) },
        )
    }
}

@Composable
private fun DiagnosticsContent(
    modifier: Modifier,
    viewModel: DiagnosticsViewModel,
    models: List<ModelInfoEntity>,
    downloadStates: Map<String, ModelDownloadSnapshot>,
    settings: UserSettings,
    engineState: EngineState,
    uiState: DiagnosticsUiState,
    onPickSaf: () -> Unit,
    onOpenSystemAction: (String, Boolean) -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }
        item {
            ModelCatalogDownloadCard(
                downloadStates = downloadStates,
                selectedModelId = settings.selectedModelId,
                isBenchmarking = uiState.isBenchmarking,
                onStartDownload = viewModel::startModelDownload,
                onCancelDownload = viewModel::cancelModelDownload,
                onLoadModel = viewModel::selectAndLoadModel,
                onBenchmark = viewModel::runBenchmark,
                onDeleteModel = viewModel::deleteModel,
            )
        }
        item {
            ModelSectionCard(
                engineState = engineState,
                settings = settings,
                models = models,
                modelsFolderPath = viewModel.modelsFolderPath,
                importProgress = uiState.importProgress,
                benchmark = uiState.lastBenchmark,
                isBenchmarking = uiState.isBenchmarking,
                onPickSaf = onPickSaf,
                onScanLocal = viewModel::scanLocalModels,
                onSelectBackend = viewModel::switchBackend,
                onLoadModel = viewModel::selectAndLoadModel,
                onBenchmark = viewModel::runBenchmark,
                onDeleteModel = viewModel::deleteModel,
            )
        }
        item {
            KakaoHealthCard(
                status = uiState.kakaoHealth,
                kakaoVersionCode = uiState.permissions.kakaoVersionCode,
                isRunning = uiState.isRunningHealthCheck,
                onRunHealthCheck = viewModel::runKakaoHealthCheck,
            )
        }
        item {
            PermissionsDashboardCard(
                permissions = uiState.permissions,
                onRefresh = viewModel::refreshPermissions,
                onOpenSystemAction = onOpenSystemAction,
            )
        }
        item {
            UiTreeDebugCard(
                lines = uiState.uiTreePreviewLines,
                onCapture = viewModel::captureUiTreeSummary,
            )
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelSectionCard(
    engineState: EngineState,
    settings: UserSettings,
    models: List<ModelInfoEntity>,
    modelsFolderPath: String,
    importProgress: ModelImportProgress?,
    benchmark: ModelBenchmarkResult?,
    isBenchmarking: Boolean,
    onPickSaf: () -> Unit,
    onScanLocal: () -> Unit,
    onSelectBackend: (ModelBackend) -> Unit,
    onLoadModel: (ModelInfoEntity) -> Unit,
    onBenchmark: (ModelInfoEntity) -> Unit,
    onDeleteModel: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("온디바이스 AI 엔진 (:llm 격리 프로세스)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("엔진 상태: ${formatEngineState(engineState)}", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModelBackend.entries.forEach { backend ->
                    FilterChip(
                        selected = settings.preferredBackend == backend,
                        onClick = { onSelectBackend(backend) },
                        label = { Text(backend.name) },
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPickSaf, modifier = Modifier.weight(1f)) { Text("모델 파일 불러오기") }
                OutlinedButton(onClick = onScanLocal, modifier = Modifier.weight(1f)) { Text("폴더 스캔") }
            }
            Text("ADB 복사 경로: $modelsFolderPath", style = MaterialTheme.typography.bodySmall)
            ImportProgressView(importProgress)
            benchmark?.let {
                val tokSec = String.format(Locale.US, "%.1f", it.tokensPerSecond)
                Text(
                    "최근 벤치마크: ${it.backend.name}, 콜드 ${it.coldLoadMs}ms, TTFT ${it.ttftMs}ms, $tokSec tok/s",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (models.isEmpty()) {
                Text("등록된 .litertlm 모델이 없어요. 기본 결정적 로컬 NLU 엔진으로 동작해요.", style = MaterialTheme.typography.bodySmall)
            } else {
                models.forEach { model ->
                    ModelRow(
                        model = model,
                        isSelected = model.id == settings.selectedModelId,
                        isBenchmarking = isBenchmarking,
                        onLoad = { onLoadModel(model) },
                        onBenchmark = { onBenchmark(model) },
                        onDelete = { onDeleteModel(model.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportProgressView(progress: ModelImportProgress?) {
    when (progress) {
        is ModelImportProgress.Copying -> {
            val pct = if (progress.totalBytes > 0L) progress.bytesCopied.toFloat() / progress.totalBytes else 0f
            LinearProgressIndicator(progress = { pct.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        is ModelImportProgress.VerifyingSha256 -> {
            Text("SHA-256 무결성 검증 중...", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        is ModelImportProgress.Failed -> {
            Text(progress.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        else -> Unit
    }
}

@Composable
private fun ModelRow(
    model: ModelInfoEntity,
    isSelected: Boolean,
    isBenchmarking: Boolean,
    onLoad: () -> Unit,
    onBenchmark: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val sizeMb = model.sizeBytes / (1024 * 1024)
        Text("${model.fileName} (${sizeMb}MB)${if (isSelected) " · 선택됨" else ""}", fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onLoad) { Text("로드") }
            OutlinedButton(onClick = onBenchmark, enabled = !isBenchmarking) { Text("벤치마크") }
            OutlinedButton(onClick = onDelete) { Text("삭제") }
        }
    }
}

@Composable
private fun ModelCatalogDownloadCard(
    downloadStates: Map<String, ModelDownloadSnapshot>,
    selectedModelId: String,
    isBenchmarking: Boolean,
    onStartDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onLoadModel: (ModelInfoEntity) -> Unit,
    onBenchmark: (ModelInfoEntity) -> Unit,
    onDeleteModel: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("온디바이스 AI 모델 자동 다운로드", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "허용된 Hugging Face 주소에서 모델을 직접 내려받으며, 화면이 꺼지거나 연결이 끊겨도 이어받기와 SHA-256 검증을 지원해요.",
                style = MaterialTheme.typography.bodySmall,
            )
            KnownModelCatalog.models.forEach { spec ->
                val snapshot = downloadStates[spec.id] ?: ModelDownloadSnapshot(
                    modelId = spec.id,
                    status = ModelInstallStatus.NOT_INSTALLED,
                    totalBytes = spec.expectedSizeBytes,
                )
                ModelCatalogEntryRow(
                    spec = spec,
                    snapshot = snapshot,
                    isSelected = spec.id == selectedModelId,
                    isBenchmarking = isBenchmarking,
                    onStartDownload = { onStartDownload(spec.id) },
                    onCancelDownload = { onCancelDownload(spec.id) },
                    onLoadModel = { snapshot.installedEntity?.let(onLoadModel) },
                    onBenchmark = { snapshot.installedEntity?.let(onBenchmark) },
                    onDeleteModel = { onDeleteModel(spec.id) },
                )
            }
        }
    }
}

@Composable
private fun ModelCatalogEntryRow(
    spec: KnownModelSpec,
    snapshot: ModelDownloadSnapshot,
    isSelected: Boolean,
    isBenchmarking: Boolean,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onLoadModel: () -> Unit,
    onBenchmark: () -> Unit,
    onDeleteModel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val statusText = when (snapshot.status) {
            ModelInstallStatus.NOT_INSTALLED -> "미설치"
            ModelInstallStatus.DOWNLOADING -> "다운로드 중 · ${snapshot.progressPercent}%"
            ModelInstallStatus.VERIFYING -> "무결성 검증 중"
            ModelInstallStatus.INSTALLED -> if (isSelected) "설치 완료 · 선택됨" else "설치 완료"
            ModelInstallStatus.FAILED -> "실패"
        }
        Text("${spec.displayName} [$statusText]", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(spec.noteKo, style = MaterialTheme.typography.bodySmall)
        CatalogDownloadProgressSection(snapshot = snapshot)
        CatalogDownloadActions(
            snapshot = snapshot,
            isBenchmarking = isBenchmarking,
            onStartDownload = onStartDownload,
            onCancelDownload = onCancelDownload,
            onLoadModel = onLoadModel,
            onBenchmark = onBenchmark,
            onDeleteModel = onDeleteModel,
        )
    }
}

@Composable
private fun CatalogDownloadProgressSection(snapshot: ModelDownloadSnapshot) {
    when (snapshot.status) {
        ModelInstallStatus.DOWNLOADING -> {
            val doneMb = snapshot.downloadedBytes / (1024L * 1024L)
            val totalMb = snapshot.totalBytes.coerceAtLeast(1L) / (1024L * 1024L)
            LinearProgressIndicator(
                progress = { (snapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text("${snapshot.progressPercent}% (${doneMb}MB / ${totalMb}MB)", style = MaterialTheme.typography.labelSmall)
        }
        ModelInstallStatus.VERIFYING -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("SHA-256 무결성 검사 중...", style = MaterialTheme.typography.labelSmall)
        }
        ModelInstallStatus.FAILED -> {
            Text(
                snapshot.errorMessage ?: "다운로드 중 오류가 발생했어요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        else -> Unit
    }
}

@Composable
private fun CatalogDownloadActions(
    snapshot: ModelDownloadSnapshot,
    isBenchmarking: Boolean,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onLoadModel: () -> Unit,
    onBenchmark: () -> Unit,
    onDeleteModel: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (snapshot.status) {
            ModelInstallStatus.NOT_INSTALLED -> {
                Button(onClick = onStartDownload) {
                    Text(if (snapshot.hasPartialFile) "이어받기" else "다운로드 시작")
                }
                if (snapshot.hasPartialFile) {
                    OutlinedButton(onClick = onDeleteModel) { Text("임시 파일 삭제") }
                }
            }
            ModelInstallStatus.DOWNLOADING,
            ModelInstallStatus.VERIFYING,
            -> {
                OutlinedButton(onClick = onCancelDownload) { Text("다운로드 취소") }
            }
            ModelInstallStatus.FAILED -> {
                Button(onClick = onStartDownload) {
                    Text(if (snapshot.hasPartialFile) "이어받기 재시도" else "재시도")
                }
                if (snapshot.hasPartialFile) {
                    OutlinedButton(onClick = onDeleteModel) { Text("임시 파일 삭제") }
                }
            }
            ModelInstallStatus.INSTALLED -> {
                OutlinedButton(onClick = onLoadModel) { Text("로드") }
                OutlinedButton(onClick = onBenchmark, enabled = !isBenchmarking) { Text("벤치마크") }
                OutlinedButton(onClick = onDeleteModel) { Text("기존 모델 삭제") }
            }
        }
    }
}

@Composable
private fun KakaoHealthCard(
    status: KakaoHealthStatus?,
    kakaoVersionCode: Long?,
    isRunning: Boolean,
    onRunHealthCheck: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("카카오톡 호환성 셀프 체크 (K11)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("설치된 카카오톡 버전 코드: ${kakaoVersionCode ?: "미설치"}", style = MaterialTheme.typography.bodySmall)
            Text("'나와의 채팅' 화면의 입력창·전송 버튼 인식만 확인하며 메시지는 보내지 않아요.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onRunHealthCheck, enabled = !isRunning) {
                Text(if (isRunning) "점검 중..." else "카톡 셀프 체크 실행")
            }
            status?.let {
                val failed = it.failedTargets.joinToString().ifBlank { "없음" }
                Text(
                    "통과: ${it.passedTargets.joinToString()} | 실패: $failed",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PermissionsDashboardCard(
    permissions: PermissionStatusSummary,
    onRefresh: () -> Unit,
    onOpenSystemAction: (String, Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("권한·보안 상태 대시보드", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = onRefresh) { Text("새로고침") }
            }
            Text(
                statusLine("모델 다운로드 전용 HTTPS 제한 (추론·데이터 오프라인)", permissions.networkRestrictedToModelDownload),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(statusLine("캘린더 읽기/쓰기", permissions.calendarGranted), style = MaterialTheme.typography.bodySmall)
            Text(statusLine("마이크 음성 입력", permissions.microphoneGranted), style = MaterialTheme.typography.bodySmall)
            Text(statusLine("정확한 알람 예약", permissions.exactAlarmGranted), style = MaterialTheme.typography.bodySmall)
            Text(statusLine("알림 접근 (카톡 읽기/답장)", permissions.notificationListenerEnabled), style = MaterialTheme.typography.bodySmall)
            Text(statusLine("접근성 서비스 (카톡 자동 열기/입력)", permissions.accessibilityEnabled), style = MaterialTheme.typography.bodySmall)
            Text(statusLine("다른 앱 위에 표시 (플로팅 시트)", permissions.overlayGranted), style = MaterialTheme.typography.bodySmall)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onOpenSystemAction(Settings.ACTION_ACCESSIBILITY_SETTINGS, false) },
                    modifier = Modifier.weight(1f),
                ) { Text("접근성 설정") }
                OutlinedButton(
                    onClick = { onOpenSystemAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, false) },
                    modifier = Modifier.weight(1f),
                ) { Text("알림 접근 설정") }
            }
            OutlinedButton(
                onClick = { onOpenSystemAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("앱 정보 (제한된 설정 허용)") }
        }
    }
}

@Composable
private fun UiTreeDebugCard(
    lines: List<String>,
    onCapture: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("UI 트리 구조 스냅샷 (선택자 진단)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onCapture) { Text("현재 화면 구조 캡처") }
            lines.forEach { line -> Text(line, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

private fun statusLine(label: String, granted: Boolean): String =
    "${if (granted) "[허용됨]" else "[필요]"} $label"

private fun formatEngineState(state: EngineState): String = when (state) {
    EngineState.Unloaded -> "대기 (미로드 · 로컬 NLU 활성)"
    is EngineState.Loading -> "로딩 중 (${(state.progress * 100).toInt()}%)"
    is EngineState.Ready -> "준비 완료 (${state.modelName} / ${state.backend.name})"
    is EngineState.Error -> "오류 (${state.message})"
}

private fun openSystemSettings(
    context: Context,
    action: String,
    withPackageUri: Boolean,
) {
    val intent = Intent(action).apply {
        if (withPackageUri) data = "package:${context.packageName}".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
