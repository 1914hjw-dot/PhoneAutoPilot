package com.phoneautopilot.core.voice

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.common.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceComponentsTest {

    @Test
    fun `matchesWakeWord recognizes quartz variants and rejects other wake words`() {
        assertThat(WakeWordForegroundService.WAKE_WORD).isEqualTo("쿼츠")
        assertThat(WakeWordForegroundService.matchesWakeWord("쿼츠")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("헤이 쿼츠 오늘 일정")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("쿼 쯔")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("Quartz")).isTrue()
        assertThat(WakeWordForegroundService.matchesWakeWord("하이 빅스비")).isFalse()
        assertThat(WakeWordForegroundService.matchesWakeWord("시리야")).isFalse()
    }

    @Test
    fun `WakeWordForegroundService action constants and binder contract are valid`() {
        assertThat(WakeWordForegroundService.ACTION_STOP).isEqualTo("com.phoneautopilot.action.STOP_WAKE_WORD")
        assertThat(WakeWordForegroundService.ACTION_OPEN_ASSISTANT_OVERLAY)
            .isEqualTo("com.phoneautopilot.action.OPEN_OVERLAY")
        assertThat(WakeWordForegroundService().onBind(Intent())).isNull()
    }

    @Test
    fun `ASR emits Error without mic permission and TTS handles uninitialized state safely`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }
        val asr = AndroidOnDeviceAsrEngine(context, dispatchers)
        val firstEvent = asr.listen().first()
        assertThat(firstEvent).isInstanceOf(AsrEvent.Error::class.java)
        assertThat((firstEvent as AsrEvent.Error).message).contains("마이크 권한")

        val tts = AndroidTtsEngine(context)
        assertThat(tts.isReady).isFalse()
        tts.speak("안녕하세요")
        tts.stop()
    }
}
