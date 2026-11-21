package com.phoneautopilot.core.llm.runtime

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.phoneautopilot.core.llm.api.ILlmService
import com.phoneautopilot.core.llm.api.ILlmStreamCallback
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.ModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * Isolated `:llm` process service hosting LiteRT-LM model weights and inference loops.
 * Unloads automatically on idle timeout or critical system memory pressure.
 */
class LlmService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var runner: LiteRtLmRunner
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleUnloadRunnable =
        Runnable {
            Timber.i("LlmService idle timeout reached; unloading model")
            runner.unload()
            stopSelf()
        }

    private val binder =
        object : ILlmService.Stub() {
            override fun getStateJson(): String {
                return json.encodeToString(runner.state.value)
            }

            override fun loadModel(configJson: String) {
                resetIdleTimer()
                val config = json.decodeFromString(ModelConfig.serializer(), configJson)
                runner.load(config)
            }

            override fun generate(requestJson: String): String {
                resetIdleTimer()
                val request = json.decodeFromString(LlmRequest.serializer(), requestJson)
                return runBlocking {
                    val response = runner.generate(request)
                    json.encodeToString(response)
                }
            }

            override fun streamGenerate(
                requestJson: String,
                callback: ILlmStreamCallback,
            ) {
                resetIdleTimer()
                val request = json.decodeFromString(LlmRequest.serializer(), requestJson)
                serviceScope.launch {
                    val full = StringBuilder()
                    val startMs = System.currentTimeMillis()
                    runner.stream(request)
                        .catch { err ->
                            runCatching { callback.onError(err.message ?: "Stream error") }
                        }
                        .collect { chunk ->
                            full.append(chunk)
                            runCatching { callback.onToken(chunk) }
                        }
                    val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    val finalResponse =
                        com.phoneautopilot.core.model.LlmResponse(
                            requestId = request.requestId,
                            text = full.toString(),
                            promptTokens = (request.userPrompt.length / 2.2).toInt().coerceAtLeast(1),
                            outputTokens = (full.length / 2.2).toInt().coerceAtLeast(1),
                            ttftMs = totalMs,
                            totalMs = totalMs,
                            backendUsed = com.phoneautopilot.core.model.ModelBackend.GPU,
                        )
                    runCatching { callback.onComplete(json.encodeToString(finalResponse)) }
                }
            }

            override fun unloadModel() {
                idleHandler.removeCallbacks(idleUnloadRunnable)
                runner.unload()
            }

            override fun runBenchmark(configJson: String): String {
                resetIdleTimer()
                val config = json.decodeFromString(ModelConfig.serializer(), configJson)
                return runBlocking {
                    val result = runner.benchmark(config)
                    json.encodeToString(result)
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        runner = LiteRtLmRunner(applicationContext)
        resetIdleTimer()
    }

    override fun onBind(intent: Intent?): IBinder {
        resetIdleTimer()
        return binder
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            Timber.w("Trim memory critical (%d) in :llm; unloading model", level)
            runner.unload()
        }
    }

    override fun onDestroy() {
        idleHandler.removeCallbacks(idleUnloadRunnable)
        runner.unload()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resetIdleTimer() {
        idleHandler.removeCallbacks(idleUnloadRunnable)
        idleHandler.postDelayed(idleUnloadRunnable, IDLE_TIMEOUT_MS)
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
