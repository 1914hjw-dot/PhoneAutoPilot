package com.phoneautopilot.core.datastore

import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import kotlinx.serialization.Serializable

/**
 * Persistent non-secret user preferences stored via DataStore.
 */
@Serializable
data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val r1PolicyMode: R1PolicyMode = R1PolicyMode.ALLOW_WITH_5S_UNDO,
    val r2ModifyAutoWithUndo: Boolean = false,
    val retentionTtl: RetentionTtl = RetentionTtl.HOURS_24,
    val deleteKakaoCacheImmediatelyOnRead: Boolean = false,
    val kakaoRiskConsentAccepted: Boolean = false,
    val kakaoRiskConsentTimestampMs: Long = 0L,
    val kakaoHandoffFallbackOnly: Boolean = false,
    val defaultCalendarId: Long = -1L,
    val defaultCalendarName: String = "",
    val defaultEventDurationMinutes: Int = 60,
    val defaultReminderMinutes: Int = 10,
    val taskCalendarMirrorEnabled: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val ttsEnabled: Boolean = true,
    val flagSecureEnabled: Boolean = true,
    val selectedModelId: String = "gemma-4-E4B-it",
    val preferredBackend: ModelBackend = ModelBackend.GPU,
)
