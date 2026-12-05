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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * Isolated `:llm` process service hosting LiteRT-LM model weights and inference loops.
 * Unloads automatically on idle timeout or critical system memory pressure.
 *
 * Generation is asynchronous ([ILlmService.generateAsync]) and cancellable ([ILlmService.cancelGenerate]),
 * so the main process never blocks its binder thread on inference and a client timeout or user stop
 * reaches [LiteRtLmRunner], which calls `Conversation.cancelProcess()` (ADR-009).
 */
class LlmService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var runner: LiteRtLmRunner
    private val idleHandler = Handler(Looper.getMainLooper())
    private val activeGenerations = ConcurrentHashMap<String, Job>()

    private val idleUnloadRunnable: Runnable =
        object : Runnable {
            override fun run() {
                if (activeGenerations.isNotEmpty()) {
                    // 추론 중에는 엔진을 닫지 않는다(닫으면 native 추론이 hang/크래시 상태로 남는다).
                    Timber.i("LlmService idle timeout deferred: %d active generations", activeGenerations.size)
                    idleHandler.postDelayed(this, IDLE_RECHECK_MS)
                    return
                }
                Timber.i("LlmService idle timeout reached; unloading model")
                runner.unload()
                stopSelf()
            }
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

            override fun generateAsync(
                requestJson: String,
                callback: ILlmStreamCallback,
            ) {
                resetIdleTimer()
                val request =
                    runCatching { json.decodeFromString(LlmRequest.serializer(), requestJson) }
                        .getOrElse { error ->
                            runCatching { callback.onError(error.message ?: "invalid request") }
                            return
                        }
                val job =
                    serviceScope.launch {
                        try {
                            val response = runner.generate(request) { chunk -> runCatching { callback.onToken(chunk) } }
                            runCatching { callback.onComplete(json.encodeToString(response)) }
                        } catch (cancelled: CancellationException) {
                            Timber.i("llm/generate/cancelled req=%s", request.requestId)
                            throw cancelled
                        } catch (error: Exception) {
                            Timber.w(error, "llm/generate/failed req=%s", request.requestId)
                            runCatching { callback.onError(error.message ?: "generation failed") }
                        } finally {
                            activeGenerations.remove(request.requestId)
                        }
                    }
                activeGenerations[request.requestId] = job
            }

            override fun cancelGenerate(requestId: String) {
                val job = activeGenerations.remove(requestId)
                if (job != null) {
                    Timber.i("llm/generate/cancel-requested req=%s", requestId)
                    job.cancel()
                }
            }

            override fun unloadModel() {
                idleHandler.removeCallbacks(idleUnloadRunnable)
                cancelAllGenerations()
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
            if (activeGenerations.isNotEmpty()) {
                Timber.w("Trim memory critical (%d) in :llm, but generation is running; keeping model", level)
                return
            }
            Timber.w("Trim memory critical (%d) in :llm; unloading model", level)
            runner.unload()
        }
    }

    override fun onDestroy() {
        idleHandler.removeCallbacks(idleUnloadRunnable)
        cancelAllGenerations()
        runner.unload()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cancelAllGenerations() {
        for (requestId in activeGenerations.keys.toList()) {
            activeGenerations.remove(requestId)?.cancel()
        }
    }

    private fun resetIdleTimer() {
        idleHandler.removeCallbacks(idleUnloadRunnable)
        idleHandler.postDelayed(idleUnloadRunnable, IDLE_TIMEOUT_MS)
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L
        const val IDLE_RECHECK_MS = 30 * 1000L
    }
}
