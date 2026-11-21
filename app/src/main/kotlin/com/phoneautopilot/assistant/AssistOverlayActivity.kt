package com.phoneautopilot.assistant

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.designsystem.AutoPilotTheme
import com.phoneautopilot.feature.overlay.AssistantOverlayContent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Translucent BottomSheet overlay invoked by Galaxy side button, Quick Tile, Widget, or "쿼츠".
 */
@AndroidEntryPoint
class AssistOverlayActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(
                initialValue = com.phoneautopilot.core.datastore.UserSettings(),
            )
            LaunchedEffect(settings.flagSecureEnabled) {
                if (settings.flagSecureEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            AutoPilotTheme {
                val scrimInteraction = remember { MutableInteractionSource() }
                val cardInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable(interactionSource = scrimInteraction, indication = null) { finish() }
                        .imePadding(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier.clickable(interactionSource = cardInteraction, indication = null) {
                            // Intentionally absorb clicks inside overlay card so outside scrim dismisses.
                        },
                    ) {
                        AssistantOverlayContent(onDismiss = { finish() })
                    }
                }
            }
        }
    }
}
