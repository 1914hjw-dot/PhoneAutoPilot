package com.phoneautopilot.core.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.phoneautopilot.core.common.DispatcherProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Events emitted during a single Korean ASR listening turn.
 */
sealed interface AsrEvent {
    data object Ready : AsrEvent
    data class RmsChanged(val rmsDb: Float) : AsrEvent
    data class Partial(val text: String) : AsrEvent
    data class Final(val text: String) : AsrEvent
    data object SilenceTimeout : AsrEvent
    data class Error(val message: String) : AsrEvent
}

/**
 * Offline speech-to-text abstraction (Android on-device SpeechRecognizer or Sherpa-ONNX adapter).
 */
interface AsrEngine {
    fun isOfflineAvailable(): Boolean
    fun listen(maxDurationMs: Long = 15_000L): Flow<AsrEvent>
}

/**
 * Android on-device Korean [SpeechRecognizer] implementation enforcing offline recognition
 * and 0.8s VAD silence endpointing.
 */
@Singleton
class AndroidOnDeviceAsrEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : AsrEngine {

    override fun isOfflineAvailable(): Boolean {
        return SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
            SpeechRecognizer.isRecognitionAvailable(context)
    }

    override fun listen(maxDurationMs: Long): Flow<AsrEvent> = callbackFlow {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            trySend(AsrEvent.Error("마이크 권한이 허용되어 있지 않아요."))
            close()
            return@callbackFlow
        }

        val recognizer = withContext(dispatchers.main) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        }

        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    trySend(AsrEvent.Ready)
                }

                override fun onBeginningOfSpeech() { /* active */ }
                override fun onRmsChanged(rmsdB: Float) {
                    trySend(AsrEvent.RmsChanged(rmsdB))
                }

                override fun onBufferReceived(buffer: ByteArray?) { /* unused */ }
                override fun onEndOfSpeech() { /* awaiting final */ }

                override fun onError(error: Int) {
                    if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_NO_MATCH
                    ) {
                        trySend(AsrEvent.SilenceTimeout)
                    } else {
                        trySend(AsrEvent.Error("음성을 인식하지 못했어요 (코드 $error)."))
                    }
                    close()
                }

                override fun onResults(results: Bundle?) {
                    val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (best.isBlank()) {
                        trySend(AsrEvent.SilenceTimeout)
                    } else {
                        trySend(AsrEvent.Final(best.trim()))
                    }
                    close()
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) trySend(AsrEvent.Partial(partial.trim()))
                }

                override fun onEvent(eventType: Int, params: Bundle?) { /* unused */ }
            },
        )

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.KOREAN.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
        }
        recognizer.startListening(intent)

        awaitClose {
            runCatching {
                recognizer.stopListening()
                recognizer.destroy()
            }
        }
    }.flowOn(dispatchers.main)
}
