package com.phoneautopilot.feature.overlay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.designsystem.ConfirmationCard
import com.phoneautopilot.core.model.TurnState

/**
 * Floating BottomSheet assistant surface triggered by Galaxy side-button, Quick Tile, Widget, or "쿼츠".
 */
@Composable
fun AssistantOverlayContent(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AssistantOverlayViewModel = hiltViewModel(),
) {
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val isListening by viewModel.isListening.collectAsStateWithLifecycle()
    val partial by viewModel.partialText.collectAsStateWithLifecycle()
    var typed by remember { mutableStateOf("") }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 8.dp,
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("쿼츠 · 온디바이스 어시스턴트", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { viewModel.stopAll(); onDismiss() }) {
                    Icon(Icons.Default.Close, contentDescription = "닫기")
                }
            }

            if (isListening) {
                Text(
                    text = partial.ifBlank { "말씀하세요..." },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (agentState.turnState != TurnState.IDLE && agentState.statusMessage.isNotBlank()) {
                Text(agentState.statusMessage, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            agentState.pendingConfirmation?.let { pending ->
                ConfirmationCard(
                    turnId = pending.turnId,
                    proposals = pending.proposals,
                    reason = pending.reason,
                    onConfirm = viewModel::confirm,
                    onCancel = viewModel::cancel,
                )
            }

            agentState.clarifyQuestion?.let { clarify ->
                Text(clarify.question, style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    clarify.options.forEach { opt ->
                        AssistChip(onClick = { viewModel.submitText(opt) }, label = { Text(opt) })
                    }
                }
            }

            if (agentState.lastAssistantText.isNotBlank() && agentState.pendingConfirmation == null) {
                Text(agentState.lastAssistantText, style = MaterialTheme.typography.bodyLarge)
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    placeholder = { Text("직접 입력하기") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                IconButton(onClick = viewModel::startListening) {
                    Icon(Icons.Default.Mic, contentDescription = "다시 듣기")
                }
                IconButton(
                    onClick = { viewModel.submitText(typed); typed = "" },
                    enabled = typed.isNotBlank(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "보내기")
                }
            }
        }
    }
}
