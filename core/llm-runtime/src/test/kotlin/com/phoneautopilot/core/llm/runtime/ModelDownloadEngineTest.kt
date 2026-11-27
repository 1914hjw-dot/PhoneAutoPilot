package com.phoneautopilot.core.llm.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.InMemoryModelInfoDao
import com.phoneautopilot.core.testing.TestDispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelDownloadEngineTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dao = InMemoryModelInfoDao()
    private val manager = ModelManager(context, dao, FakeClock(), TestDispatcherProvider())

    @After
    fun cleanUp() {
        manager.modelsDirectory.listFiles()?.forEach { it.delete() }
    }

    @Test
    fun `downloads full model emits progress verifies sha256 and skips duplicate download`() = runBlocking<Unit> {
        val payload = ByteArray(16_384) { (it % 251).toByte() }
        val spec = testSpec(payload)
        var requests = 0
        val transport = object : ModelDownloadTransport {
            override fun openStream(url: String, rangeStartBytes: Long): DownloadHttpResponse {
                requests++
                return DownloadHttpResponse(
                    statusCode = 200,
                    contentLength = payload.size.toLong(),
                    contentRangeTotal = null,
                    inputStream = ByteArrayInputStream(payload),
                    closeAction = {},
                )
            }
        }
        val engine = ModelDownloadEngine(manager, transport) { 10L * 1024L * 1024L * 1024L }

        val percents = mutableListOf<Int>()
        var verified = false
        val first = engine.download(
            spec = spec,
            isCancelled = { false },
            onProgress = { _, _, pct -> percents += pct },
            onVerifying = { verified = true },
        )

        assertThat(first).isInstanceOf(ModelDownloadOutcome.Completed::class.java)
        assertThat(verified).isTrue()
        assertThat(percents).contains(100)
        assertThat(manager.targetFileFor(spec).exists()).isTrue()
        assertThat(manager.partialFileFor(spec).exists()).isFalse()
        assertThat(dao.observeAll().first()).hasSize(1)

        val second = engine.download(
            spec = spec,
            isCancelled = { false },
            onProgress = { _, _, _ -> },
            onVerifying = {},
        )
        assertThat(second).isInstanceOf(ModelDownloadOutcome.AlreadyInstalled::class.java)
        assertThat(requests).isEqualTo(1)
    }

    @Test
    fun `checks storage headroom before downloading`() = runBlocking<Unit> {
        val payload = ByteArray(4096) { 7 }
        val spec = testSpec(payload)
        var calls = 0
        val transport = object : ModelDownloadTransport {
            override fun openStream(url: String, rangeStartBytes: Long): DownloadHttpResponse {
                calls++
                error("should not open network")
            }
        }
        val engine = ModelDownloadEngine(manager, transport) { 128L * 1024L * 1024L }

        val outcome = engine.download(spec, { false }, { _, _, _ -> }, {})
        assertThat(outcome).isInstanceOf(ModelDownloadOutcome.Failed::class.java)
        assertThat((outcome as ModelDownloadOutcome.Failed).message).contains("저장 공간")
        assertThat(calls).isEqualTo(0)
    }

    @Test
    fun `resumes via HTTP 206 after mid-stream IOException and deletes corrupted sha mismatch`() = runBlocking<Unit> {
        val payload = ByteArray(10_000) { (it % 199).toByte() }
        val spec = testSpec(payload)
        val recordedRanges = mutableListOf<Long>()
        var attempt = 0
        val transport = object : ModelDownloadTransport {
            override fun openStream(url: String, rangeStartBytes: Long): DownloadHttpResponse {
                recordedRanges += rangeStartBytes
                attempt++
                if (attempt == 1) {
                    val brokenStream = object : InputStream() {
                        private var sent = 0
                        override fun read(): Int = -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (sent >= 4_000) throw IOException("connection reset")
                            val chunk = minOf(len, 4_000 - sent)
                            payload.copyInto(b, off, sent, sent + chunk)
                            sent += chunk
                            return chunk
                        }
                    }
                    return DownloadHttpResponse(200, payload.size.toLong(), null, brokenStream) {}
                }
                val start = rangeStartBytes.toInt()
                val rest = payload.copyOfRange(start, payload.size)
                return DownloadHttpResponse(
                    statusCode = 206,
                    contentLength = rest.size.toLong(),
                    contentRangeTotal = payload.size.toLong(),
                    inputStream = ByteArrayInputStream(rest),
                    closeAction = {},
                )
            }
        }
        val engine = ModelDownloadEngine(manager, transport) { 10L * 1024L * 1024L * 1024L }

        val first = engine.download(spec, { false }, { _, _, _ -> }, {})
        assertThat(first).isInstanceOf(ModelDownloadOutcome.RetryableFailure::class.java)
        assertThat(manager.partialFileFor(spec).length()).isEqualTo(4_000L)

        val resumed = engine.download(spec, { false }, { _, _, _ -> }, {})
        assertThat(resumed).isInstanceOf(ModelDownloadOutcome.Completed::class.java)
        assertThat(recordedRanges).containsExactly(0L, 4_000L).inOrder()
        assertThat(manager.targetFileFor(spec).readBytes()).isEqualTo(payload)

        // Now test SHA-256 mismatch cleanup
        manager.deleteModel(spec.id)
        val badTransport = object : ModelDownloadTransport {
            override fun openStream(url: String, rangeStartBytes: Long): DownloadHttpResponse =
                DownloadHttpResponse(
                    statusCode = 200,
                    contentLength = payload.size.toLong(),
                    contentRangeTotal = null,
                    inputStream = ByteArrayInputStream(ByteArray(payload.size) { 9 }),
                    closeAction = {},
                )
        }
        val badEngine = ModelDownloadEngine(manager, badTransport) { 10L * 1024L * 1024L * 1024L }
        val corrupted = badEngine.download(spec, { false }, { _, _, _ -> }, {})
        assertThat(corrupted).isInstanceOf(ModelDownloadOutcome.Failed::class.java)
        assertThat((corrupted as ModelDownloadOutcome.Failed).message).contains("SHA-256")
        assertThat(manager.partialFileFor(spec).exists()).isFalse()
        assertThat(manager.targetFileFor(spec).exists()).isFalse()
    }

    @Test
    fun `cancellation aborts stream and throws CancellationException`() {
        val payload = ByteArray(8_192) { 3 }
        val spec = testSpec(payload)
        val transport = object : ModelDownloadTransport {
            override fun openStream(url: String, rangeStartBytes: Long): DownloadHttpResponse =
                DownloadHttpResponse(200, payload.size.toLong(), null, ByteArrayInputStream(payload)) {}
        }
        val engine = ModelDownloadEngine(manager, transport) { 10L * 1024L * 1024L * 1024L }

        assertThrows(CancellationException::class.java) {
            runBlocking {
                engine.download(spec, { true }, { _, _, _ -> }, {})
            }
        }
    }

    private fun testSpec(payload: ByteArray): KnownModelSpec {
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }
        return KnownModelCatalog.defaultModel.copy(
            displayName = "Gemma 4 E2B Test",
            sha256 = sha,
            expectedSizeBytes = payload.size.toLong(),
            noteKo = "test",
        )
    }
}
