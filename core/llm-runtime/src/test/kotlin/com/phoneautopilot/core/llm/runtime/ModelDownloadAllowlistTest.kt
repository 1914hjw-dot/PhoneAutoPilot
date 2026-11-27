package com.phoneautopilot.core.llm.runtime

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelDownloadAllowlistTest {

    @Test
    fun `accepts official huggingface and hf cdn https urls`() {
        val valid = listOf(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm?download=true",
            "https://www.huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            "https://us.aws.cdn.hf.co/xet-bridge-us/abc/def",
            "https://cdn-lfs-us-1.hf.co/repos/1234",
        )
        valid.forEach { url ->
            assertThat(ModelDownloadAllowlist.isAllowedUrl(url)).isTrue()
        }
    }

    @Test
    fun `rejects cleartext spoofing userinfo and unauthorized hosts`() {
        val invalid = listOf(
            "",
            "   ",
            "http://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            "https://huggingface.co.evil.com/model.litertlm",
            "https://evil-hf.co/model.litertlm",
            "https://hf.co/model.litertlm",
            "https://user:pass@huggingface.co/model.litertlm",
            "https://huggingface.co:8443/model.litertlm",
            "https://example.com/gemma-4-E2B-it.litertlm",
            "https://huggingface.co/litert-community/a model.litertlm",
        )
        invalid.forEach { url ->
            assertThat(ModelDownloadAllowlist.isAllowedUrl(url)).isFalse()
            assertThrows(SecurityException::class.java) {
                ModelDownloadAllowlist.requireAllowedUrl(url)
            }
        }
    }
}
