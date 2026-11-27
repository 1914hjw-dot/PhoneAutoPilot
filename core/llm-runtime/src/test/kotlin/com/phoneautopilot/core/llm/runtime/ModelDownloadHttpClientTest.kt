package com.phoneautopilot.core.llm.runtime

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelDownloadHttpClientTest {

    private val client = ModelDownloadHttpClient()

    @Test
    fun `openStream rejects non-allowlisted URL immediately`() {
        assertThrows(SecurityException::class.java) {
            client.openStream("https://untrusted.example.com/model.litertlm", 0L)
        }
        assertThrows(SecurityException::class.java) {
            client.openStream("http://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm", 0L)
        }
    }

    @Test
    fun `resolveAndValidateRedirect accepts allowlisted cdn hops and rejects external redirects`() {
        val base = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
        val resolvedRelative = ModelDownloadHttpClient.resolveAndValidateRedirect(base, "/cdn/redirect/file.litertlm")
        assertThat(resolvedRelative).isEqualTo("https://huggingface.co/cdn/redirect/file.litertlm")

        val resolvedCdn = ModelDownloadHttpClient.resolveAndValidateRedirect(base, "https://us.aws.cdn.hf.co/xet-bridge-us/token")
        assertThat(resolvedCdn).isEqualTo("https://us.aws.cdn.hf.co/xet-bridge-us/token")

        assertThrows(SecurityException::class.java) {
            ModelDownloadHttpClient.resolveAndValidateRedirect(base, "http://us.aws.cdn.hf.co/downgrade")
        }
        assertThrows(SecurityException::class.java) {
            ModelDownloadHttpClient.resolveAndValidateRedirect(base, "https://evil.example.org/payload")
        }
    }

    @Test
    fun `parseContentRangeTotal supports 64-bit multi-GB sizes`() {
        assertThat(ModelDownloadHttpClient.parseContentRangeTotal("bytes 1024-2588147711/2588147712"))
            .isEqualTo(2_588_147_712L)
        assertThat(ModelDownloadHttpClient.parseContentRangeTotal("bytes 0-3659530239/3659530240"))
            .isEqualTo(3_659_530_240L)
        assertThat(ModelDownloadHttpClient.parseContentRangeTotal("bytes 0-10/*")).isNull()
        assertThat(ModelDownloadHttpClient.parseContentRangeTotal(null)).isNull()
    }
}
