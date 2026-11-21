package com.phoneautopilot.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phoneautopilot.core.model.ActionProposal

private val FIELD_LABELS_KO = mapOf(
    "recipient" to "받는 사람/방",
    "message" to "보낼 메시지",
    "content" to "공유 내용",
    "title" to "제목",
    "newTitle" to "새 제목",
    "location" to "장소",
    "priority" to "우선순위",
)

/**
 * Editable confirmation card shown prior to R2, R3, tainted, or always-confirm R1 executions.
 */
@Composable
fun ConfirmationCard(
    turnId: String,
    proposals: List<ActionProposal>,
    reason: String,
    onConfirm: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val first = proposals.firstOrNull() ?: return
    val edits = remember(turnId) {
        mutableStateMapOf<String, String>().apply {
            first.resolvedArgs.editableFields.forEach { field ->
                put(field, first.resolvedArgs.values[field].orEmpty())
            }
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("실행 전 확인", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                RiskBadge(first.risk)
            }
            Text(first.humanSummary, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (proposals.size > 1) {
                Text(
                    text = "외 ${proposals.size - 1}개 추가 작업 포함",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ConfirmationDetails(first = first, edits = edits)
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("취소") }
                Button(
                    onClick = { onConfirm(edits.toMap()) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("실행") }
            }
        }
    }
}

@Composable
private fun ConfirmationDetails(
    first: ActionProposal,
    edits: MutableMap<String, String>,
) {
    first.resolvedArgs.warnings.forEach { warn ->
        Text(warn, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    first.resolvedArgs.displayFields.forEach { (k, v) ->
        if (k !in edits.keys) {
            Text("$k: $v", style = MaterialTheme.typography.bodyMedium)
        }
    }
    first.resolvedArgs.editableFields.forEach { field ->
        OutlinedTextField(
            value = edits[field].orEmpty(),
            onValueChange = { edits[field] = it },
            label = { Text(FIELD_LABELS_KO[field] ?: field) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
