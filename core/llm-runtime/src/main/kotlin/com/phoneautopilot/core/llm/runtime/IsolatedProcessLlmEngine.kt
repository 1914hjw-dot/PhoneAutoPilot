package com.phoneautopilot.core.llm.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.phoneautopilot.core.common.DispatcherProvider
import com.phoneautopilot.core.llm.api.ILlmService
import com.phoneautopilot.core.llm.api.ILlmStreamCallback
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.llm.api.LlmGenerationException
import com.phoneautopilot.core.llm.api.LlmTimeoutException
import com.phoneautopilot.core.model.EngineState
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.LlmResponse
import com.phoneautopilot.core.model.ModelBackend
import com.phoneautopilot.core.model.ModelBenchmarkResult
import com.phoneautopilot.core.model.ModelConfig
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Main-process client binding over AIDL to [LlmService] in `:llm`.
 * Handles warm-up, reconnection, 5-minute idle unbinding to reclaim RAM, and fallback execution.
 *
 * Generation goes through the asynchronous `generateAsync`/`cancelGenerate` AIDL pair (ADR-009):
 * a caller timeout or user stop cancels the coroutine, which requests cancellation of the remote
 * inference before rethrowing, so `withTimeout` finally has a real upper bound.
 */
@Singleton
class IsolatedProcessLlmEngine
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : LlmEngine {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    @Volatile
    private var service: ILlmService? = null

    @Volatile
    private var bindDeferred: CompletableDeferred<ILlmService?>? = null
    private var idleUnbindJob: Job? = null

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                binder: IBinder?,
            ) {
                val stub = ILlmService.Stub.asInterface(binder)
                service = stub
                bindDeferred?.complete(stub)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                _state.value = EngineState.Unloaded
            }
        }

    override suspend fun load(config: ModelConfig) =
        withContext(dispatchers.io) {
            scheduleIdleUnbind()
            _state.value = EngineState.Loading(0.2f)
            val svc = ensureBound()
            if (svc == null) {
                _state.value = EngineState.Ready("로컬 폴백 모드", ModelBackend.FALLBACK_DETERMINISTIC)
                return@withContext
            }
            runCatching {
                svc.loadModel(json.encodeToString(config))
                val remoteState = json.decodeFromString(EngineState.serializer(), svc.stateJson)
                _state.value = remoteState
            }.onFailure { err ->
                Timber.w(err, "Remote :llm load failed; remaining ready in fallback")
                _state.value = EngineState.Ready("로컬 폴백 모드", ModelBackend.FALLBACK_DETERMINISTIC)
            }
            Unit
        }

    override suspend fun generate(request: LlmRequest): LlmResponse =
        withContext(dispatchers.io) {
            scheduleIdleUnbind()
            val svc = ensureBound() ?: return@withContext deterministicFallback(request)
            requestAsync(svc, request)
        }

    override fun stream(request: LlmRequest): Flow<String> =
        callbackFlow {
            scheduleIdleUnbind()
            val svc = ensureBound()
            if (svc == null) {
                trySend(DeterministicLocalFallback.generate(request.userPrompt, request.allowTools))
                close()
                awaitClose { }
                return@callbackFlow
            }
            val callback =
                object : ILlmStreamCallback.Stub() {
                    override fun onToken(chunk: String) {
                        trySend(chunk)
                    }

                    override fun onComplete(responseJson: String) {
                        close()
                    }

                    override fun onError(message: String) {
                        close(LlmGenerationException(message))
                    }
                }
            runCatching {
                svc.generateAsync(json.encodeToString(request), callback)
            }.onFailure { error ->
                Timber.w(error, "streamGenerate dispatch failed; using deterministic fallback")
                trySend(DeterministicLocalFallback.generate(request.userPrompt, request.allowTools))
                close()
            }
            awaitClose {
                // 수집이 끝났거나 취소됐으면 :llm의 추론도 함께 멈춘다(정상 완료 시에는 no-op).
                runCatching { svc.cancelGenerate(request.requestId) }
            }
        }

    override suspend fun unload() =
        withContext(dispatchers.io) {
            idleUnbindJob?.cancel()
            runCatching { service?.unloadModel() }
            if (service != null) {
                runCatching { context.unbindService(connection) }
                service = null
            }
            _state.value = EngineState.Unloaded
        }

    override suspend fun benchmark(config: ModelConfig): ModelBenchmarkResult =
        withContext(dispatchers.io) {
            val svc = ensureBound()
            if (svc != null) {
                val resJson = runCatching { svc.runBenchmark(json.encodeToString(config)) }.getOrNull()
                if (resJson != null) {
                    return@withContext json.decodeFromString(ModelBenchmarkResult.serializer(), resJson)
                }
            }
            val start = System.currentTimeMillis()
            DeterministicLocalFallback.generate("내일 오후 3시 회의 일정 잡아줘", true)
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            ModelBenchmarkResult(
                modelFileName = "fallback",
                backend = ModelBackend.FALLBACK_DETERMINISTIC,
                coldLoadMs = 1L,
                ttftMs = elapsed,
                tokensPerSecond = 0.0,
                peakRssMb = 0L,
                measuredAtEpochMs = System.currentTimeMillis(),
            )
        }

    /**
     * Dispatches one async generation and waits for the callback. Awaiting is cancellable, so the
     * caller's `withTimeout`/job cancellation reaches `:llm` through [cancelRemote].
     */
    private suspend fun requestAsync(
        svc: ILlmService,
        request: LlmRequest,
    ): LlmResponse {
        val response = CompletableDeferred<LlmResponse>()
        val callback =
            object : ILlmStreamCallback.Stub() {
                override fun onToken(chunk: String) {
                    // 토큰 스트리밍은 stream() 경로에서만 쓴다.
                }

                override fun onComplete(responseJson: String) {
                    runCatching { json.decodeFromString(LlmResponse.serializer(), responseJson) }
                        .onSuccess { response.complete(it) }
                        .onFailure { response.completeExceptionally(LlmGenerationException("응답을 해석하지 못했어요", it)) }
                }

                override fun onError(message: String) {
                    response.completeExceptionally(LlmGenerationException(message))
                }
            }
        val dispatched =
            runCatching {
                svc.generateAsync(json.encodeToString(request), callback)
            }
        if (dispatched.isFailure) {
            Timber.w(dispatched.exceptionOrNull(), "generateAsync dispatch failed; using deterministic fallback")
            return deterministicFallback(request)
        }

        val result =
            try {
                withTimeoutOrNull(CLIENT_GENERATE_TIMEOUT_MS) { response.await() }
            } catch (cancelled: CancellationException) {
                // 사용자 중단/상위 타임아웃: 네이티브 추론을 실제로 멈춘다.
                cancelRemote(svc, request.requestId)
                throw cancelled
            }
        if (result == null) {
            cancelRemote(svc, request.requestId)
            throw LlmTimeoutException("로컬 AI 생성이 ${CLIENT_GENERATE_TIMEOUT_MS}ms를 넘어 중단됐어요")
        }
        return result
    }

    private suspend fun cancelRemote(
        svc: ILlmService,
        requestId: String,
    ) {
        withContext(NonCancellable) {
            runCatching { svc.cancelGenerate(requestId) }
                .onFailure { Timber.w(it, "cancelGenerate failed req=%s", requestId) }
        }
    }

    private fun deterministicFallback(request: LlmRequest): LlmResponse {
        val start = System.currentTimeMillis()
        val out = DeterministicLocalFallback.generate(request.userPrompt, request.allowTools)
        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        return LlmResponse(
            requestId = request.requestId,
            text = out,
            promptTokens = (request.userPrompt.length / 2.2).toInt().coerceAtLeast(1),
            outputTokens = (out.length / 2.2).toInt().coerceAtLeast(1),
            ttftMs = elapsed,
            totalMs = elapsed,
            backendUsed = ModelBackend.FALLBACK_DETERMINISTIC,
        )
    }

    private suspend fun ensureBound(): ILlmService? {
        service?.let { return it }
        val deferred = CompletableDeferred<ILlmService?>()
        bindDeferred = deferred
        val intent = Intent(context, LlmService::class.java)
        val bound =
            runCatching {
                context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
        if (!bound) return null
        return withTimeoutOrNull(BIND_TIMEOUT_MS) { deferred.await() }
    }

    private fun scheduleIdleUnbind() {
        idleUnbindJob?.cancel()
        idleUnbindJob =
            scope.launch {
                delay(IDLE_UNBIND_MS)
                unload()
            }
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 5_000L
        const val IDLE_UNBIND_MS = 5 * 60 * 1000L
        const val CLIENT_GENERATE_TIMEOUT_MS = 60_000L
    }
}

/**
 * Hilt module binding [LlmEngine] to the process-isolated implementation.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LlmRuntimeModule {
    @Binds
    @Singleton
    abstract fun bindLlmEngine(impl: IsolatedProcessLlmEngine): LlmEngine

    @Binds
    @Singleton
    abstract fun bindModelDownloadTransport(impl: ModelDownloadHttpClient): ModelDownloadTransport

    @Binds
    @Singleton
    abstract fun bindModelDownloadController(impl: WorkManagerModelDownloadController): ModelDownloadController
}
