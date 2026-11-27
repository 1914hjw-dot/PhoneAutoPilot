package com.phoneautopilot.core.llm.runtime

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection

/**
 * Only ADR-007-audited network client in PhoneAutoPilot.
 * Uses Android's built-in [HttpsURLConnection], validates every redirect hop against
 * [ModelDownloadAllowlist], and propagates HTTP Range headers for multi-GB resume.
 */
@Singleton
class ModelDownloadHttpClient @Inject constructor() : ModelDownloadTransport {

    override fun openStream(
        url: String,
        rangeStartBytes: Long,
    ): DownloadHttpResponse {
        var currentUrl = ModelDownloadAllowlist.requireAllowedUrl(url)
        repeat(MAX_REDIRECTS) {
            val conn = openHopConnection(currentUrl, rangeStartBytes)
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                currentUrl = resolveAndValidateRedirect(currentUrl, location)
                return@repeat
            }
            return handleTerminalStatus(conn, code)
        }
        throw IOException("리다이렉트 횟수($MAX_REDIRECTS)를 초과했어요.")
    }

    private fun openHopConnection(
        url: String,
        rangeStartBytes: Long,
    ): HttpsURLConnection {
        ModelDownloadAllowlist.requireAllowedUrl(url)
        val conn =
            URL(url).openConnection() as? HttpsURLConnection
                ?: throw SecurityException("ADR-007 차단: HTTPS 연결만 허용됩니다.")
        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (rangeStartBytes > 0L) {
            conn.setRequestProperty("Range", "bytes=$rangeStartBytes-")
        }
        return conn
    }

    private fun handleTerminalStatus(
        conn: HttpsURLConnection,
        code: Int,
    ): DownloadHttpResponse {
        val rangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
        if (code == HTTP_RANGE_NOT_SATISFIABLE) {
            conn.disconnect()
            return DownloadHttpResponse(code, -1L, rangeTotal, ByteArrayInputStream(ByteArray(0))) {}
        }
        if (code != HttpsURLConnection.HTTP_OK && code != HttpsURLConnection.HTTP_PARTIAL) {
            conn.disconnect()
            throw IOException("서버 응답 오류 (HTTP $code)")
        }
        val contentLength =
            conn.getHeaderField("Content-Length")?.toLongOrNull()
                ?: conn.contentLengthLong
        return DownloadHttpResponse(
            statusCode = code,
            contentLength = contentLength,
            contentRangeTotal = rangeTotal,
            inputStream = conn.inputStream,
            closeAction = { conn.disconnect() },
        )
    }

    internal companion object {
        private const val MAX_REDIRECTS = 6
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val USER_AGENT = "PhoneAutoPilot/1.0 (Android; OnDeviceModelDownload)"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+(?:\*|\d+-\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        fun resolveAndValidateRedirect(
            baseUrl: String,
            location: String,
        ): String {
            if (location.isBlank()) throw IOException("리다이렉트 위치가 비어 있어요.")
            val resolved = URI(baseUrl).resolve(location.trim()).toString()
            return ModelDownloadAllowlist.requireAllowedUrl(resolved)
        }

        fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val totalStr = CONTENT_RANGE_TOTAL_REGEX.find(header)?.groupValues?.getOrNull(1) ?: return null
            return if (totalStr == "*") null else totalStr.toLongOrNull()
        }
    }
}
