package com.phoneautopilot.core.llm.runtime

import androidx.core.net.toUri

/**
 * Enforces ADR-007 HTTPS host allowlist for on-device model downloads.
 * Rejects plain HTTP, userinfo smuggling, non-443 ports, and non-Hugging-Face hosts.
 */
object ModelDownloadAllowlist {
    private val exactHosts = setOf("huggingface.co", "www.huggingface.co")
    private const val HF_CDN_SUFFIX = ".hf.co"
    private const val HTTPS_PORT = 443

    fun isAllowedUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrBlank()) return false
        if (uri.port != -1 && uri.port != HTTPS_PORT) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.contains("..")) return false
        if (host in exactHosts) return true
        return host.endsWith(HF_CDN_SUFFIX) &&
            host.length > HF_CDN_SUFFIX.length &&
            !host.startsWith('.')
    }

    fun requireAllowedUrl(url: String): String {
        if (!isAllowedUrl(url)) {
            throw SecurityException("ADR-007 차단: 허용되지 않은 모델 다운로드 주소입니다.")
        }
        return url
    }
}
