package com.phoneautopilot.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phoneautopilot.core.model.RiskLevel

private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF075985),
    secondary = Color(0xFF0F766E),
    background = Color(0xFFF8FAFC),
    surface = Color.White,
    error = Color(0xFFDC2626),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF082F49),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF2DD4BF),
    background = Color(0xFF0F172A),
    surface = Color(0xFF1E293B),
    error = Color(0xFFF87171),
)

/**
 * Shared Material 3 theme for PhoneAutoPilot ("오토파일럿" / "쿼츠").
 */
@Composable
fun AutoPilotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}

/**
 * Compact pill showing the security risk tier of a tool proposal.
 */
@Composable
fun RiskBadge(risk: RiskLevel, modifier: Modifier = Modifier) {
    val (label, bg, fg) = when (risk) {
        RiskLevel.R0_READ -> Triple("R0 조회", Color(0xFFE2E8F0), Color(0xFF334155))
        RiskLevel.R1_LOCAL_CREATE -> Triple("R1 등록", Color(0xFFDCFCE7), Color(0xFF166534))
        RiskLevel.R2_LOCAL_MODIFY -> Triple("R2 수정·삭제", Color(0xFFFEF3C7), Color(0xFF92400E))
        RiskLevel.R3_EXTERNAL_SEND -> Triple("R3 외부 전송", Color(0xFFFEE2E2), Color(0xFF991B1B))
        RiskLevel.R4_FORBIDDEN -> Triple("R4 금지됨", Color(0xFF7F1D1D), Color.White)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier,
    ) {
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
