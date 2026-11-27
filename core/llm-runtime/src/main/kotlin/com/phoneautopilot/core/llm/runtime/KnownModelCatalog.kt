package com.phoneautopilot.core.llm.runtime

import com.phoneautopilot.core.model.ModelBackend

/**
 * Metadata and verified integrity manifest for supported on-device LiteRT-LM models.
 */
data class KnownModelSpec(
    val id: String,
    val displayName: String,
    val fileName: String,
    val repoId: String,
    val downloadUrl: String,
    val sha256: String,
    val expectedSizeBytes: Long,
    val defaultBackend: ModelBackend,
    val isRecommended: Boolean,
    val noteKo: String,
)

/**
 * Curated catalog of free, ungated Apache-2.0 LiteRT-LM models verified for Galaxy S24 Ultra.
 */
object KnownModelCatalog {
    const val DEFAULT_MODEL_ID = "gemma-4-E2B-it"

    val models: List<KnownModelSpec> =
        listOf(
            KnownModelSpec(
                id = DEFAULT_MODEL_ID,
                displayName = "Gemma 4 E2B (권장 · 균형형)",
                fileName = "gemma-4-E2B-it.litertlm",
                repoId = "litert-community/gemma-4-E2B-it-litert-lm",
                downloadUrl =
                "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm" +
                    "/resolve/main/gemma-4-E2B-it.litertlm?download=true",
                sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
                expectedSizeBytes = 2_588_147_712L,
                defaultBackend = ModelBackend.GPU,
                isRecommended = true,
                noteKo = "약 2.59GB · 빠른 응답(2.4~3배)·낮은 발열·안정적 메모리 균형 (기본 권장)",
            ),
            KnownModelSpec(
                id = "gemma-4-E4B-it",
                displayName = "Gemma 4 E4B (선택 · 고정밀)",
                fileName = "gemma-4-E4B-it.litertlm",
                repoId = "litert-community/gemma-4-E4B-it-litert-lm",
                downloadUrl =
                "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm" +
                    "/resolve/main/gemma-4-E4B-it.litertlm?download=true",
                sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
                expectedSizeBytes = 3_659_530_240L,
                defaultBackend = ModelBackend.GPU,
                isRecommended = false,
                noteKo = "약 3.66GB · 복합 추론·긴 요약 정밀도 우선 (메모리·발열 부담 높음)",
            ),
        )

    val defaultModel: KnownModelSpec
        get() = models.first { it.isRecommended }

    fun findById(id: String): KnownModelSpec? = models.firstOrNull { it.id == id }
}
