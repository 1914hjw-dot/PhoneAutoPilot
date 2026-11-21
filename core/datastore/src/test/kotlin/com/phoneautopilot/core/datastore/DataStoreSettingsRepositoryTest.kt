package com.phoneautopilot.core.datastore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataStoreSettingsRepositoryTest {

    private lateinit var repo: DataStoreSettingsRepository

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        repo = DataStoreSettingsRepository(context)
        repo.resetAll()
    }

    @Test
    fun `defaults enforce 24h retention and 5s undo R1 mode and unaccepted Kakao consent`() = runBlocking<Unit> {
        val defaults = repo.current()
        assertThat(defaults.r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)
        assertThat(defaults.retentionTtl).isEqualTo(RetentionTtl.HOURS_24)
        assertThat(defaults.kakaoRiskConsentAccepted).isFalse()
        assertThat(defaults.wakeWordEnabled).isFalse()
        assertThat(defaults.flagSecureEnabled).isTrue()
    }

    @Test
    fun `persists updated user preferences and resets cleanly`() = runBlocking<Unit> {
        repo.update {
            it.copy(
                onboardingCompleted = true,
                r1PolicyMode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION,
                retentionTtl = RetentionTtl.DAYS_7,
                kakaoRiskConsentAccepted = true,
                kakaoRiskConsentTimestampMs = 1_795_000_000_000L,
                wakeWordEnabled = true,
                preferredBackend = ModelBackend.CPU,
            )
        }

        val updated = repo.current()
        assertThat(updated.onboardingCompleted).isTrue()
        assertThat(updated.r1PolicyMode).isEqualTo(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
        assertThat(updated.retentionTtl).isEqualTo(RetentionTtl.DAYS_7)
        assertThat(updated.kakaoRiskConsentAccepted).isTrue()
        assertThat(updated.kakaoRiskConsentTimestampMs).isEqualTo(1_795_000_000_000L)
        assertThat(updated.wakeWordEnabled).isTrue()
        assertThat(updated.preferredBackend).isEqualTo(ModelBackend.CPU)

        repo.resetAll()
        val reset = repo.current()
        assertThat(reset.onboardingCompleted).isFalse()
        assertThat(reset.r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)
        assertThat(reset.retentionTtl).isEqualTo(RetentionTtl.HOURS_24)
    }
}
