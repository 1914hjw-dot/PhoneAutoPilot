package com.phoneautopilot.feature.chat

import android.content.Intent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.agent.AgentUiState
import com.phoneautopilot.core.agent.TurnResultCard
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.designsystem.ConfirmationCard
import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.TurnState

@Composable
fun ChatScreen(
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel = hiltViewModel(),
) {
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val isListening by viewModel.isListening.collectAsStateWithLifecycle()
    val partial by viewModel.partialTranscript.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(agentState.activeUndoBanner) {
        val banner = agentState.activeUndoBanner ?: return@LaunchedEffect
        val res = snackbarHostState.showSnackbar(
            message = banner.summary,
            actionLabel = "실행 취소",
            duration = SnackbarDuration.Short,
        )
        if (res == SnackbarResult.ActionPerformed) viewModel.triggerUndo()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(12.dp)) {
            if (agentState.turnState != TurnState.IDLE) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (agentState.statusMessage.isNotBlank()) {
                    Text(agentState.statusMessage, style = MaterialTheme.typography.labelMedium)
                }
            }
            ChatTimeline(
                history = history,
                agentState = agentState,
                onConfirm = viewModel::confirmPending,
                onCancel = viewModel::cancelPending,
                onClarifySelect = viewModel::selectClarifyOption,
                modifier = Modifier.weight(1f),
            )
            if (partial.isNotBlank()) {
                Text("듣고 있어요: $partial", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            ChatComposerBar(
                input = input,
                isListening = isListening,
                onInputChange = { input = it },
                onSend = {
                    viewModel.submitText(input)
                    input = ""
                },
                onToggleMic = viewModel::startVoiceInput,
            )
        }
    }
}

@Composable
private fun ChatTimeline(
    history: List<ConversationTurnEntity>,
    agentState: AgentUiState,
    onConfirm: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    onClarifySelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        reverseLayout = true,
    ) {
        agentState.pendingConfirmation?.let { pending ->
            item(key = "pending_${pending.turnId}") {
                ConfirmationCard(
                    turnId = pending.turnId,
                    proposals = pending.proposals,
                    reason = pending.reason,
                    onConfirm = onConfirm,
                    onCancel = onCancel,
                )
            }
        }
        agentState.clarifyQuestion?.let { clarify ->
            item(key = "clarify") {
                ClarifyCard(clarify = clarify, onSelect = onClarifySelect)
            }
        }
        items(agentState.lastCards, key = { "${it.toolName}_${it.title}" }) { card ->
            ResultActionCard(card)
        }
        items(history, key = { it.id }) { turn ->
            TurnBubblePair(turn)
        }
    }
}

@Composable
private fun TurnBubblePair(turn: ConversationTurnEntity) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            modifier = Modifier.fillMaxWidth(0.88f).align(Alignment.End),
        ) {
            Text(turn.inputText, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(0.92f).align(Alignment.Start),
        ) {
            Text(turn.responseText, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClarifyCard(clarify: LlmDecision.Clarify, onSelect: (String) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(clarify.question, style = MaterialTheme.typography.bodyLarge)
            if (clarify.options.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    clarify.options.forEach { opt ->
                        AssistChip(onClick = { onSelect(opt) }, label = { Text(opt) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultActionCard(card: TurnResultCard) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleSmall)
            Text(card.subtitle, style = MaterialTheme.typography.bodySmall)
            card.deepLinkUri?.let { uri ->
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                ) { Text("캘린더에서 보기") }
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    input: String,
    isListening: Boolean,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onToggleMic: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = onInputChange,
            placeholder = { Text("쿼츠에게 명령하기 (예: 내일 3시 치과)") },
            modifier = Modifier.weight(1f),
            singleLine = true,
        )
        IconButton(
            onClick = onToggleMic,
            modifier = Modifier.semantics { contentDescription = if (isListening) "음성 듣기 중지" else "음성 명령" },
        ) {
            Icon(
                imageVector = if (isListening) Icons.Default.Stop else Icons.Default.Mic,
                contentDescription = "음성",
            )
        }
        IconButton(
            onClick = onSend,
            enabled = input.isNotBlank(),
            modifier = Modifier.semantics { contentDescription = "보내기" },
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "보내기")
        }
    }
}
