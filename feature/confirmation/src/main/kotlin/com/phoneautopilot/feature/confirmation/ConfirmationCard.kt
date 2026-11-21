package com.phoneautopilot.feature.confirmation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.phoneautopilot.core.agent.PendingConfirmation
import com.phoneautopilot.core.designsystem.ConfirmationCard as DesignConfirmationCard

/**
 * Feature wrapper delegating to the shared `:core:designsystem` [DesignConfirmationCard].
 */
@Composable
fun ConfirmationCard(
    pending: PendingConfirmation,
    onConfirm: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DesignConfirmationCard(
        turnId = pending.turnId,
        proposals = pending.proposals,
        reason = pending.reason,
        onConfirm = onConfirm,
        onCancel = onCancel,
        modifier = modifier,
    )
}
