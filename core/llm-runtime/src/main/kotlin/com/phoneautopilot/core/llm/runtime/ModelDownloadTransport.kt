package com.phoneautopilot.core.llm.runtime

import java.io.Closeable
import java.io.InputStream

/**
 * Response stream metadata returned by [ModelDownloadTransport].
 */
data class DownloadHttpResponse(
    val statusCode: Int,
    val contentLength: Long,
    val contentRangeTotal: Long?,
    val inputStream: InputStream,
    private val closeAction: () -> Unit,
) : Closeable {
    override fun close() {
        runCatching { inputStream.close() }
        runCatching { closeAction() }
    }
}

/**
 * Minimal HTTP stream abstraction allowing deterministic unit tests for download resumption.
 */
interface ModelDownloadTransport {
    fun openStream(
        url: String,
        rangeStartBytes: Long,
    ): DownloadHttpResponse
}
