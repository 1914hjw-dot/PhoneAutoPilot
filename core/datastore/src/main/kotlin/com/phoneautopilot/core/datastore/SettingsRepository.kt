package com.phoneautopilot.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.userPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "autopilot_settings")

/**
 * Reactive store for user configuration and privacy settings.
 */
interface SettingsRepository {
    val settings: Flow<UserSettings>

    suspend fun current(): UserSettings

    suspend fun update(transform: (UserSettings) -> UserSettings)

    suspend fun resetAll()
}

/**
 * Preferences DataStore implementation of [SettingsRepository].
 */
@Singleton
class DataStoreSettingsRepository
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : SettingsRepository {
    override val settings: Flow<UserSettings> =
        context.userPrefsDataStore.data.map { prefs ->
            UserSettings(
                onboardingCompleted = prefs[KEY_ONBOARDING_COMPLETED] ?: false,
                r1PolicyMode =
                prefs[KEY_R1_POLICY_MODE]?.let { runCatching { R1PolicyMode.valueOf(it) }.getOrNull() }
                    ?: R1PolicyMode.ALLOW_WITH_5S_UNDO,
                r2ModifyAutoWithUndo = prefs[KEY_R2_MODIFY_UNDO] ?: false,
                retentionTtl =
                prefs[KEY_RETENTION_TTL]?.let { runCatching { RetentionTtl.valueOf(it) }.getOrNull() }
                    ?: RetentionTtl.HOURS_24,
                deleteKakaoCacheImmediatelyOnRead = prefs[KEY_DELETE_KAKAO_ON_READ] ?: false,
                kakaoRiskConsentAccepted = prefs[KEY_KAKAO_CONSENT] ?: false,
                kakaoRiskConsentTimestampMs = prefs[KEY_KAKAO_CONSENT_TS] ?: 0L,
                kakaoHandoffFallbackOnly = prefs[KEY_KAKAO_HANDOFF_ONLY] ?: false,
                defaultCalendarId = prefs[KEY_DEFAULT_CALENDAR_ID] ?: -1L,
                defaultCalendarName = prefs[KEY_DEFAULT_CALENDAR_NAME] ?: "",
                defaultEventDurationMinutes = prefs[KEY_DEFAULT_DURATION_MIN] ?: 60,
                defaultReminderMinutes = prefs[KEY_DEFAULT_REMINDER_MIN] ?: 10,
                taskCalendarMirrorEnabled = prefs[KEY_TASK_MIRROR_ENABLED] ?: true,
                wakeWordEnabled = prefs[KEY_WAKE_WORD_ENABLED] ?: false,
                ttsEnabled = prefs[KEY_TTS_ENABLED] ?: true,
                flagSecureEnabled = prefs[KEY_FLAG_SECURE] ?: true,
                selectedModelId = prefs[KEY_SELECTED_MODEL_ID] ?: "gemma-4-E4B-it",
                preferredBackend =
                prefs[KEY_PREFERRED_BACKEND]?.let { runCatching { ModelBackend.valueOf(it) }.getOrNull() }
                    ?: ModelBackend.GPU,
            )
        }

    override suspend fun current(): UserSettings = settings.first()

    override suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.userPrefsDataStore.edit { prefs ->
            val current =
                UserSettings(
                    onboardingCompleted = prefs[KEY_ONBOARDING_COMPLETED] ?: false,
                    r1PolicyMode =
                    prefs[KEY_R1_POLICY_MODE]?.let { runCatching { R1PolicyMode.valueOf(it) }.getOrNull() }
                        ?: R1PolicyMode.ALLOW_WITH_5S_UNDO,
                    r2ModifyAutoWithUndo = prefs[KEY_R2_MODIFY_UNDO] ?: false,
                    retentionTtl =
                    prefs[KEY_RETENTION_TTL]?.let { runCatching { RetentionTtl.valueOf(it) }.getOrNull() }
                        ?: RetentionTtl.HOURS_24,
                    deleteKakaoCacheImmediatelyOnRead = prefs[KEY_DELETE_KAKAO_ON_READ] ?: false,
                    kakaoRiskConsentAccepted = prefs[KEY_KAKAO_CONSENT] ?: false,
                    kakaoRiskConsentTimestampMs = prefs[KEY_KAKAO_CONSENT_TS] ?: 0L,
                    kakaoHandoffFallbackOnly = prefs[KEY_KAKAO_HANDOFF_ONLY] ?: false,
                    defaultCalendarId = prefs[KEY_DEFAULT_CALENDAR_ID] ?: -1L,
                    defaultCalendarName = prefs[KEY_DEFAULT_CALENDAR_NAME] ?: "",
                    defaultEventDurationMinutes = prefs[KEY_DEFAULT_DURATION_MIN] ?: 60,
                    defaultReminderMinutes = prefs[KEY_DEFAULT_REMINDER_MIN] ?: 10,
                    taskCalendarMirrorEnabled = prefs[KEY_TASK_MIRROR_ENABLED] ?: true,
                    wakeWordEnabled = prefs[KEY_WAKE_WORD_ENABLED] ?: false,
                    ttsEnabled = prefs[KEY_TTS_ENABLED] ?: true,
                    flagSecureEnabled = prefs[KEY_FLAG_SECURE] ?: true,
                    selectedModelId = prefs[KEY_SELECTED_MODEL_ID] ?: "gemma-4-E4B-it",
                    preferredBackend =
                    prefs[KEY_PREFERRED_BACKEND]?.let { runCatching { ModelBackend.valueOf(it) }.getOrNull() }
                        ?: ModelBackend.GPU,
                )
            val updated = transform(current)
            prefs[KEY_ONBOARDING_COMPLETED] = updated.onboardingCompleted
            prefs[KEY_R1_POLICY_MODE] = updated.r1PolicyMode.name
            prefs[KEY_R2_MODIFY_UNDO] = updated.r2ModifyAutoWithUndo
            prefs[KEY_RETENTION_TTL] = updated.retentionTtl.name
            prefs[KEY_DELETE_KAKAO_ON_READ] = updated.deleteKakaoCacheImmediatelyOnRead
            prefs[KEY_KAKAO_CONSENT] = updated.kakaoRiskConsentAccepted
            prefs[KEY_KAKAO_CONSENT_TS] = updated.kakaoRiskConsentTimestampMs
            prefs[KEY_KAKAO_HANDOFF_ONLY] = updated.kakaoHandoffFallbackOnly
            prefs[KEY_DEFAULT_CALENDAR_ID] = updated.defaultCalendarId
            prefs[KEY_DEFAULT_CALENDAR_NAME] = updated.defaultCalendarName
            prefs[KEY_DEFAULT_DURATION_MIN] = updated.defaultEventDurationMinutes
            prefs[KEY_DEFAULT_REMINDER_MIN] = updated.defaultReminderMinutes
            prefs[KEY_TASK_MIRROR_ENABLED] = updated.taskCalendarMirrorEnabled
            prefs[KEY_WAKE_WORD_ENABLED] = updated.wakeWordEnabled
            prefs[KEY_TTS_ENABLED] = updated.ttsEnabled
            prefs[KEY_FLAG_SECURE] = updated.flagSecureEnabled
            prefs[KEY_SELECTED_MODEL_ID] = updated.selectedModelId
            prefs[KEY_PREFERRED_BACKEND] = updated.preferredBackend.name
        }
    }

    override suspend fun resetAll() {
        context.userPrefsDataStore.edit { it.clear() }
    }

    private companion object {
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val KEY_R1_POLICY_MODE = stringPreferencesKey("r1_policy_mode")
        val KEY_R2_MODIFY_UNDO = booleanPreferencesKey("r2_modify_undo")
        val KEY_RETENTION_TTL = stringPreferencesKey("retention_ttl")
        val KEY_DELETE_KAKAO_ON_READ = booleanPreferencesKey("delete_kakao_on_read")
        val KEY_KAKAO_CONSENT = booleanPreferencesKey("kakao_consent")
        val KEY_KAKAO_CONSENT_TS = longPreferencesKey("kakao_consent_ts")
        val KEY_KAKAO_HANDOFF_ONLY = booleanPreferencesKey("kakao_handoff_only")
        val KEY_DEFAULT_CALENDAR_ID = longPreferencesKey("default_calendar_id")
        val KEY_DEFAULT_CALENDAR_NAME = stringPreferencesKey("default_calendar_name")
        val KEY_DEFAULT_DURATION_MIN = intPreferencesKey("default_duration_min")
        val KEY_DEFAULT_REMINDER_MIN = intPreferencesKey("default_reminder_min")
        val KEY_TASK_MIRROR_ENABLED = booleanPreferencesKey("task_mirror_enabled")
        val KEY_WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val KEY_TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val KEY_FLAG_SECURE = booleanPreferencesKey("flag_secure")
        val KEY_SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
        val KEY_PREFERRED_BACKEND = stringPreferencesKey("preferred_backend")
    }
}

/**
 * Hilt module binding [SettingsRepository].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class DatastoreModule {
    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: DataStoreSettingsRepository): SettingsRepository
}
