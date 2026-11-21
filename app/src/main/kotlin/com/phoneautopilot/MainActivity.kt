package com.phoneautopilot

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.designsystem.AutoPilotTheme
import com.phoneautopilot.feature.chat.ChatScreen
import com.phoneautopilot.feature.diagnostics.DiagnosticsScreen
import com.phoneautopilot.feature.settings.SettingsScreen
import com.phoneautopilot.feature.tasks.TasksScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

private enum class MainTab(val label: String, val icon: ImageVector) {
    CHAT("대화", Icons.Default.ChatBubble),
    TASKS("할 일", Icons.Default.CheckBox),
    DIAGNOSTICS("진단", Icons.Default.Build),
    SETTINGS("설정", Icons.Default.Settings),
}

/**
 * Main host activity enforcing reactive FLAG_SECURE and routing between onboarding and 4 feature tabs.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = UserSettings())
            LaunchedEffect(settings.flagSecureEnabled) {
                if (settings.flagSecureEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            AutoPilotTheme {
                if (!settings.onboardingCompleted) {
                    OnboardingScreen()
                } else {
                    AutoPilotMainShell()
                }
            }
        }
    }
}

@Composable
private fun AutoPilotMainShell() {
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.CHAT) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        val mod = Modifier.padding(innerPadding)
        when (selectedTab) {
            MainTab.CHAT -> ChatScreen(modifier = mod)
            MainTab.TASKS -> TasksScreen(modifier = mod)
            MainTab.DIAGNOSTICS -> DiagnosticsScreen(modifier = mod)
            MainTab.SETTINGS -> SettingsScreen(
                onOpenDiagnostics = { selectedTab = MainTab.DIAGNOSTICS },
                modifier = mod,
            )
        }
    }
}
