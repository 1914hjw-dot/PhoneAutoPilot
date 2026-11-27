package com.phoneautopilot

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.llm.runtime.KnownModelCatalog
import com.phoneautopilot.core.llm.runtime.KnownModelSpec
import com.phoneautopilot.core.llm.runtime.ModelDownloadSnapshot
import com.phoneautopilot.core.llm.runtime.ModelImportProgress
import com.phoneautopilot.core.llm.runtime.ModelInstallStatus
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl

private const val TOTAL_ONBOARDING_STEPS = 9

/**
 * Guided 9-step offline setup wizard implementing all user preferences and One UI permissions.
 */
@Composable
fun OnboardingScreen(
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val downloadMessage by viewModel.downloadMessage.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    var step by remember { mutableIntStateOf(1) }
    val context = LocalContext.current

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importModel(uri)
    }
    val runtimePerms = buildList {
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.WRITE_CALENDAR)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { /* UI reflects next */ }

    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("오토파일럿 · 쿼츠 초기 설정 ($step / $TOTAL_ONBOARDING_STEPS)", style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(
                progress = { step.toFloat() / TOTAL_ONBOARDING_STEPS },
                modifier = Modifier.fillMaxWidth(),
            )
            OnboardingStepBody(
                step = step,
                settings = settings,
                modelCount = models.size,
                downloadStates = downloadStates,
                downloadMessage = downloadMessage,
                importProgress = importProgress,
                onStartDownload = viewModel::startModelDownload,
                onCancelDownload = viewModel::cancelModelDownload,
                onDeleteModel = viewModel::deleteModel,
                onPickModel = { modelPicker.launch(arrayOf("*/*")) },
                onScanModel = viewModel::scanModels,
                onSelectR1Mode = viewModel::setR1PolicyMode,
                onSelectTtl = viewModel::setRetentionTtl,
                onRequestRuntimePerms = { permLauncher.launch(runtimePerms) },
                onAcceptKakaoRisk = viewModel::acceptKakaoRiskConsent,
                onToggleWakeWord = viewModel::setWakeWordEnabled,
                onOpenSettingsAction = { action, withPkg -> openSettingsScreen(context, action, withPkg) },
            )
            Spacer(modifier = Modifier.weight(1f, fill = false))
            OnboardingFooter(
                step = step,
                canAdvance = step != 6 || settings.kakaoRiskConsentAccepted,
                onBack = { if (step > 1) step-- },
                onNext = {
                    if (step < TOTAL_ONBOARDING_STEPS) step++ else viewModel.completeOnboarding()
                },
            )
        }
    }
}

@Composable
private fun OnboardingStepBody(
    step: Int,
    settings: UserSettings,
    modelCount: Int,
    downloadStates: Map<String, ModelDownloadSnapshot>,
    downloadMessage: String?,
    importProgress: ModelImportProgress?,
    onStartDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onPickModel: () -> Unit,
    onScanModel: () -> Unit,
    onSelectR1Mode: (R1PolicyMode) -> Unit,
    onSelectTtl: (RetentionTtl) -> Unit,
    onRequestRuntimePerms: () -> Unit,
    onAcceptKakaoRisk: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onOpenSettingsAction: (String, Boolean) -> Unit,
) {
    when (step) {
        1 -> StepInfoCard(
            title = "100% 무료 · 100% 온디바이스 어시스턴트",
            body = "'오토파일럿'(호출어 '쿼츠')의 모든 AI 추론, 대화, 일정, 할 일, 카카오톡 요약은 Galaxy S24 Ultra 기기 안에서만 암호화 처리됩니다.\n" +
                "네트워크는 오직 Hugging Face 공식 저장소에서 AI 모델을 자동 다운로드할 때만 제한적으로 사용됩니다.",
        )
        2 -> StepModelCard(
            modelCount = modelCount,
            downloadStates = downloadStates,
            downloadMessage = downloadMessage,
            importProgress = importProgress,
            onStartDownload = onStartDownload,
            onCancelDownload = onCancelDownload,
            onDeleteModel = onDeleteModel,
            onPickModel = onPickModel,
            onScanModel = onScanModel,
        )
        3 -> StepR1PolicyCard(settings.r1PolicyMode, onSelectR1Mode)
        4 -> StepRetentionCard(settings.retentionTtl, onSelectTtl)
        5 -> StepRuntimePermissionsCard(onRequestRuntimePerms, onOpenSettingsAction)
        6 -> StepKakaoConsentCard(settings.kakaoRiskConsentAccepted, onAcceptKakaoRisk, onOpenSettingsAction)
        7 -> StepAccessibilityGuideCard(onOpenSettingsAction)
        8 -> StepVoiceTriggerCard(settings.wakeWordEnabled, onToggleWakeWord, onOpenSettingsAction)
        else -> StepInfoCard(
            title = "모든 준비가 끝났어요!",
            body = "이제 '내일 오후 3시 팀 미팅 등록해줘', '안 읽은 카톡 요약해줘', '오늘 할 일 뭐 남았어?' 등을 바로 사용할 수 있습니다.",
        )
    }
}

@Composable
private fun StepInfoCard(title: String, body: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun StepModelCard(
    modelCount: Int,
    downloadStates: Map<String, ModelDownloadSnapshot>,
    downloadMessage: String?,
    importProgress: ModelImportProgress?,
    onStartDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onPickModel: () -> Unit,
    onScanModel: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Gemma 4 온디바이스 모델 설치", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "권장 모델(Gemma 4 E2B, 약 2.59GB)을 앱 내에서 바로 다운로드하거나 기존 파일을 선택하세요. " +
                    "화면이 꺼져도 백그라운드 이어받기로 안전하게 진행되며, 모델 없이도 기본 기능은 작동합니다.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("현재 등록된 모델: ${modelCount}개", style = MaterialTheme.typography.bodySmall)
            downloadMessage?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            KnownModelCatalog.models.forEach { spec ->
                val snapshot = downloadStates[spec.id] ?: ModelDownloadSnapshot(
                    modelId = spec.id,
                    status = ModelInstallStatus.NOT_INSTALLED,
                    totalBytes = spec.expectedSizeBytes,
                )
                OnboardingModelDownloadRow(
                    spec = spec,
                    snapshot = snapshot,
                    onStartDownload = { onStartDownload(spec.id) },
                    onCancelDownload = { onCancelDownload(spec.id) },
                    onDeleteModel = { onDeleteModel(spec.id) },
                )
            }
            if (importProgress is ModelImportProgress.Copying || importProgress is ModelImportProgress.VerifyingSha256) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickModel) { Text("수동 파일 선택") }
                OutlinedButton(onClick = onScanModel) { Text("폴더 스캔") }
            }
        }
    }
}

@Composable
private fun OnboardingModelDownloadRow(
    spec: KnownModelSpec,
    snapshot: ModelDownloadSnapshot,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val label = "${spec.displayName} · ${snapshot.status.labelKo}"
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(spec.noteKo, style = MaterialTheme.typography.bodySmall)
        if (snapshot.status == ModelInstallStatus.DOWNLOADING) {
            LinearProgressIndicator(
                progress = { (snapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text("${snapshot.progressPercent}% 다운로드 중", style = MaterialTheme.typography.labelSmall)
        } else if (snapshot.status == ModelInstallStatus.VERIFYING) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("SHA-256 무결성 검증 중...", style = MaterialTheme.typography.labelSmall)
        } else if (snapshot.status == ModelInstallStatus.FAILED) {
            Text(
                snapshot.errorMessage ?: "다운로드에 실패했어요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (snapshot.status) {
                ModelInstallStatus.NOT_INSTALLED -> {
                    Button(onClick = onStartDownload) {
                        Text(if (snapshot.hasPartialFile) "이어받기" else "다운로드 시작")
                    }
                }
                ModelInstallStatus.DOWNLOADING,
                ModelInstallStatus.VERIFYING,
                -> {
                    OutlinedButton(onClick = onCancelDownload) { Text("취소") }
                }
                ModelInstallStatus.FAILED -> {
                    Button(onClick = onStartDownload) { Text("재시도") }
                    if (snapshot.hasPartialFile) {
                        OutlinedButton(onClick = onDeleteModel) { Text("임시 파일 삭제") }
                    }
                }
                ModelInstallStatus.INSTALLED -> {
                    OutlinedButton(onClick = onDeleteModel) { Text("모델 삭제") }
                }
            }
        }
    }
}

@Composable
private fun StepR1PolicyCard(selected: R1PolicyMode, onSelect: (R1PolicyMode) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("일정·할 일 등록 방식 선택", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onSelect(R1PolicyMode.ALLOW_WITH_5S_UNDO) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = selected == R1PolicyMode.ALLOW_WITH_5S_UNDO,
                    onClick = { onSelect(R1PolicyMode.ALLOW_WITH_5S_UNDO) },
                )
                Text("바로 실행 + 5초간 취소 버튼 표시 (기본 · 권장)")
            }
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onSelect(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = selected == R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION,
                    onClick = { onSelect(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION) },
                )
                Text("매번 실행 전 확인 카드 받기")
            }
            Text("두 방식 모두 설정 화면에서 언제든지 바꿀 수 있어요.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepRetentionCard(selected: RetentionTtl, onSelect: (RetentionTtl) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("대화 기록 보존 기간", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("설정한 시간이 지나면 대화·카톡 알림 캐시가 자동 영구 삭제됩니다. (기본: 24시간)", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RetentionTtl.entries.forEach { ttl ->
                    FilterChip(selected = selected == ttl, onClick = { onSelect(ttl) }, label = { Text(ttl.labelKo) })
                }
            }
        }
    }
}

@Composable
private fun StepRuntimePermissionsCard(
    onRequestRuntimePerms: () -> Unit,
    onOpenSettingsAction: (String, Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("캘린더 · 마이크 · 알림 권한", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("기기 캘린더 등록, 음성 입력, 할 일 알림을 위해 기본 권한을 허용해 주세요.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onRequestRuntimePerms) { Text("캘린더·마이크·알림 권한 요청") }
            OutlinedButton(onClick = { onOpenSettingsAction(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, true) }) {
                Text("정확한 알람 권한 열기")
            }
        }
    }
}

@Composable
private fun StepKakaoConsentCard(
    accepted: Boolean,
    onAccept: (Boolean) -> Unit,
    onOpenSettingsAction: (String, Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("카카오톡 자동화 위험 고지 및 알림 접근", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "카카오톡은 공식 자동 발송 API가 없어 알림 리스너 및 UI 접근성 제어를 사용합니다. " +
                    "카카오톡 앱 업데이트 시 UI 인식이 바뀔 수 있으며, 전송 동작은 항상 사용자의 최종 확인 후에만 실행됩니다.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(modifier = Modifier.fillMaxWidth().clickable { onAccept(!accepted) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = accepted, onCheckedChange = onAccept)
                Text("카카오톡 자동화 위험 고지를 이해하고 동의합니다.", fontWeight = FontWeight.Medium)
            }
            OutlinedButton(onClick = { onOpenSettingsAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, false) }) {
                Text("알림 접근 허용 설정 열기")
            }
        }
    }
}

@Composable
private fun StepAccessibilityGuideCard(onOpenSettingsAction: (String, Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("One UI 제한된 설정 및 접근성 안내", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "1) '앱 정보' 우측 상단(⋮)에서 '제한된 설정 허용'을 누르세요.\n" +
                    "2) '접근성 → 설치된 앱 → 오토파일럿'을 켜면 카톡 자동 입력이 동작합니다.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpenSettingsAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true) }) { Text("앱 정보 열기") }
                Button(onClick = { onOpenSettingsAction(Settings.ACTION_ACCESSIBILITY_SETTINGS, false) }) { Text("접근성 설정") }
            }
        }
    }
}

@Composable
private fun StepVoiceTriggerCard(
    wakeWordEnabled: Boolean,
    onToggleWakeWord: (Boolean) -> Unit,
    onOpenSettingsAction: (String, Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("호출어('쿼츠') 및 측면 버튼 설정", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "S24 Ultra 설정 → 기본 앱 → 디지털 어시스턴트 앱에서 '오토파일럿'을 선택하면 " +
                    "측면 버튼 길게 누르기로 바로 실행됩니다.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("'쿼츠' 음성 상시 대기 켜기 (선택)")
                Switch(checked = wakeWordEnabled, onCheckedChange = onToggleWakeWord)
            }
            OutlinedButton(onClick = { onOpenSettingsAction(Settings.ACTION_VOICE_INPUT_SETTINGS, false) }) {
                Text("기본 어시스턴트 설정 열기")
            }
        }
    }
}

@Composable
private fun OnboardingFooter(
    step: Int,
    canAdvance: Boolean,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        OutlinedButton(onClick = onBack, enabled = step > 1) { Text("이전") }
        Button(onClick = onNext, enabled = canAdvance) {
            Text(if (step < TOTAL_ONBOARDING_STEPS) "다음" else "시작하기")
        }
    }
}

private fun openSettingsScreen(
    context: Context,
    action: String,
    withPackage: Boolean,
) {
    val intent = Intent(action).apply {
        if (withPackage) data = "package:${context.packageName}".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
