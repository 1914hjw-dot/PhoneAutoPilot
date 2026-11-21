package com.phoneautopilot.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline Korean text-to-speech abstraction.
 */
interface TtsEngine {
    val isReady: Boolean
    fun hasOfflineKoreanVoice(): Boolean
    fun speak(text: String)
    fun stop()
}

/**
 * Android [TextToSpeech] wrapper configured for concise Korean responses using Samsung/Google offline voices.
 */
@Singleton
class AndroidTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : TtsEngine {

    private var tts: TextToSpeech? = null

    @Volatile
    override var isReady: Boolean = false
        private set

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val langResult = tts?.setLanguage(Locale.KOREAN)
                    isReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                        langResult != TextToSpeech.LANG_NOT_SUPPORTED
                }
            }
        }
    }

    override fun hasOfflineKoreanVoice(): Boolean {
        val voices = runCatching { tts?.voices }.getOrNull() ?: return false
        return voices.any { v -> v.locale.language == "ko" && !v.isNetworkConnectionRequired }
    }

    override fun speak(text: String) {
        if (!isReady || text.isBlank()) return
        val concise = text.lines().take(2).joinToString(" ").take(180)
        tts?.speak(concise, TextToSpeech.QUEUE_FLUSH, null, "autopilot-${System.currentTimeMillis()}")
    }

    override fun stop() {
        tts?.stop()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class VoiceModule {
    @Binds
    @Singleton
    abstract fun bindAsrEngine(impl: AndroidOnDeviceAsrEngine): AsrEngine

    @Binds
    @Singleton
    abstract fun bindTtsEngine(impl: AndroidTtsEngine): TtsEngine
}
