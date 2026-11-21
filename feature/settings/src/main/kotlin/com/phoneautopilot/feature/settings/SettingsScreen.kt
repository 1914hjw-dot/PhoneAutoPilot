package com.phoneautopilot.feature.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.security.Redactor
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val AUDIT_TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

/**
 * Main settings hub exposing dual R1 policy modes, 24h retention TTL, memory manager,
 * encrypted audit log inspection, and full cryptographic data wipe.
 */
@Composable
fun SettingsScreen(
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val audits by viewModel.recentAudits.collectAsStateWithLifecycle()
    val statusMsg by viewModel.statusMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showWipeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(statusMsg) {
        val msg = statusMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusMessage()
    }

    if (showWipeDialog) {
        WipeConfirmDialog(
            onConfirmWipe = {
                showWipeDialog = false
                viewModel.wipeAllDataCryptographically()
            },
            onDismiss = { showWipeDialog = false },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(modifier = Modifier.height(4.dp)) }
            item { PolicySectionCard(settings = settings, viewModel = viewModel) }
            item { RetentionAndPrivacyCard(settings = settings, viewModel = viewModel) }
            item { VoiceAndCalendarCard(settings = settings, viewModel = viewModel) }
            item { MemoryManagerCard(memories = memories, viewModel = viewModel) }
            item { AuditLogCard(audits = audits) }
            item {
                DataMaintenanceCard(
                    onManualCleanup = viewModel::runManualCleanup,
                    onSoftClear = viewModel::clearHistoryAndMemoriesSoft,
                    onRequestFullWipe = { showWipeDialog = true },
                    onOpenDiagnostics = onOpenDiagnostics,
                )
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun PolicySectionCard(
    settings: UserSettings,
    viewModel: SettingsViewModel,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("실행 정책 (R1 일정·할 일 등록 방식)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            R1ModeRow(
                selected = settings.r1PolicyMode == R1PolicyMode.ALLOW_WITH_5S_UNDO,
                title = "즉시 실행 + 5초 실행 취소 (기본)",
                subtitle = "캘린더·할 일·알람을 바로 등록하고 5초 동안 되돌릴 수 있어요.",
                onClick = { viewModel.setR1PolicyMode(R1PolicyMode.ALLOW_WITH_5S_UNDO) },
            )
            R1ModeRow(
                selected = settings.r1PolicyMode == R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION,
                title = "매번 확인 받기",
                subtitle = "일정·할 일·알람도 실행 전에 반드시 확인 카드를 띄워요.",
                onClick = { viewModel.setR1PolicyMode(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION) },
            )
            SettingSwitchRow(
                title = "R2 수정·완료도 5초 취소로 바로 실행",
                subtitle = "끄면 수정·삭제·완료는 항상 확인 후 실행해요.",
                checked = settings.r2ModifyAutoWithUndo,
                onCheckedChange = viewModel::setR2ModifyAutoWithUndo,
            )
        }
    }
}

@Composable
private fun R1ModeRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RetentionAndPrivacyCard(
    settings: UserSettings,
    viewModel: SettingsViewModel,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("개인정보·대화 보존 (100% 오프라인)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("대화·알림 캐시 보존 기간", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RetentionTtl.entries.forEach { ttl ->
                    FilterChip(
                        selected = settings.retentionTtl == ttl,
                        onClick = { viewModel.setRetentionTtl(ttl) },
                        label = { Text(ttl.labelKo) },
                    )
                }
            }
            SettingSwitchRow(
                title = "카톡 읽은 직후 캐시 즉시 삭제",
                subtitle = "오토파일럿이 안 읽은 카톡을 읽어드리면 바로 암호화 캐시를 비워요.",
                checked = settings.deleteKakaoCacheImmediatelyOnRead,
                onCheckedChange = viewModel::setDeleteKakaoOnRead,
            )
            SettingSwitchRow(
                title = "카톡 전송은 공유 화면(Handoff)만 사용",
                subtitle = "접근성 자동 전송 대신 카카오톡 앱 선택 화면만 열어요.",
                checked = settings.kakaoHandoffFallbackOnly,
                onCheckedChange = viewModel::setKakaoHandoffOnly,
            )
            SettingSwitchRow(
                title = "화면 보안 보호 (FLAG_SECURE)",
                subtitle = "스크린샷 및 최근 앱 미리보기에서 대화 내용을 가려요.",
                checked = settings.flagSecureEnabled,
                onCheckedChange = viewModel::setFlagSecure,
            )
            val consentLabel = if (settings.kakaoRiskConsentAccepted) "동의함" else "미동의"
            Text(
                text = "카톡 자동화 위험 고지 상태: $consentLabel",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceAndCalendarCard(
    settings: UserSettings,
    viewModel: SettingsViewModel,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("음성(\"쿼츠\") 및 일정 기본값", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            SettingSwitchRow(
                title = "호출어 '쿼츠' 상시 대기",
                subtitle = "마이크 포그라운드 서비스로 '쿼츠'를 감지해요.",
                checked = settings.wakeWordEnabled,
                onCheckedChange = viewModel::setWakeWordEnabled,
            )
            SettingSwitchRow(
                title = "응답 음성 읽기 (TTS)",
                subtitle = "음성으로 질문했을 때 결과를 소리로 안내해요.",
                checked = settings.ttsEnabled,
                onCheckedChange = viewModel::setTtsEnabled,
            )
            SettingSwitchRow(
                title = "할 일 마감일 캘린더 자동 표시",
                subtitle = "마감일이 있는 할 일을 기기 캘린더에도 미러링해요.",
                checked = settings.taskCalendarMirrorEnabled,
                onCheckedChange = viewModel::setTaskCalendarMirror,
            )
            Text("기본 일정 길이(분)", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30, 60, 90).forEach { mins ->
                    FilterChip(
                        selected = settings.defaultEventDurationMinutes == mins,
                        onClick = { viewModel.setDefaultDurationMinutes(mins) },
                        label = { Text("${mins}분") },
                    )
                }
            }
            Text("기본 알림(분 전)", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 10, 30).forEach { mins ->
                    FilterChip(
                        selected = settings.defaultReminderMinutes == mins,
                        onClick = { viewModel.setDefaultReminderMinutes(mins) },
                        label = { Text(if (mins == 0) "없음" else "${mins}분 전") },
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryManagerCard(
    memories: List<MemoryFactEntity>,
    viewModel: SettingsViewModel,
) {
    var keyText by remember { mutableStateOf("") }
    var valueText by remember { mutableStateOf("") }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("별칭·기억 관리 (${memories.size}건)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it },
                    label = { Text("호칭 (예: 엄마)") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = valueText,
                    onValueChange = { valueText = it },
                    label = { Text("실제 이름") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
            }
            OutlinedButton(
                onClick = {
                    viewModel.addAlias(keyText, valueText)
                    keyText = ""
                    valueText = ""
                },
                enabled = keyText.isNotBlank() && valueText.isNotBlank(),
            ) { Text("별칭 추가") }

            memories.take(15).forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${item.key} → ${item.value}", style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = { viewModel.deleteMemory(item.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "별칭 삭제")
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditLogCard(audits: List<AuditEntryEntity>) {
    var expanded by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("실행 감사 로그 (${audits.size}건)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "접기" else "최근 보기") }
            }
            val visible = if (expanded) audits.take(20) else audits.take(3)
            if (visible.isEmpty()) {
                Text("아직 실행 이력이 없어요.", style = MaterialTheme.typography.bodySmall)
            } else {
                visible.forEach { entry ->
                    val ts = AUDIT_TIME_FMT.format(Instant.ofEpochMilli(entry.tsEpochMs))
                    Text(
                        text = "$ts [${entry.risk}] ${entry.tool} (${entry.decision}/${entry.result}) · ${Redactor.redact(entry.summary)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun DataMaintenanceCard(
    onManualCleanup: () -> Unit,
    onSoftClear: () -> Unit,
    onRequestFullWipe: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("진단 및 데이터 관리", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("모델·권한·카톡 호환 진단 화면 열기")
            }
            OutlinedButton(onClick = onManualCleanup, modifier = Modifier.fillMaxWidth()) {
                Text("보존 기간 지난 기록 지금 정리")
            }
            OutlinedButton(onClick = onSoftClear, modifier = Modifier.fillMaxWidth()) {
                Text("대화·캐시·기억·감사 로그 비우기")
            }
            Button(
                onClick = onRequestFullWipe,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text("모든 데이터 및 암호화 키 완전 삭제")
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun WipeConfirmDialog(
    onConfirmWipe: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("모든 데이터를 삭제할까요?") },
        text = { Text("암호화 DB, Keystore 키, 대화 기록, 별칭, 감사 로그, 설정이 모두 삭제되며 되돌릴 수 없어요.") },
        confirmButton = {
            TextButton(onClick = onConfirmWipe) { Text("완전 삭제") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        },
    )
}
