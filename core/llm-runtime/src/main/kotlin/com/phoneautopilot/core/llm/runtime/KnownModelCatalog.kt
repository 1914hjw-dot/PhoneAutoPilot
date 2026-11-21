package com.phoneautopilot.core.llm.runtime

import com.phoneautopilot.core.model.ModelBackend

/**
 * Metadata for officially supported free on-device Gemma 4 LiteRT-LM models.
 */
data class KnownModelSpec(
    val id: String,
    val displayName: String,
    val repoId: String,
    val expectedSizeBytes: Long,
    val defaultBackend: ModelBackend,
    val noteKo: String,
)

object KnownModelCatalog {
    val models: List<KnownModelSpec> =
        listOf(
            KnownModelSpec(
                id = "gemma-4-E4B-it",
                displayName = "Gemma 4 E4B (권장 · 고성능)",
                repoId = "litert-community/gemma-4-E4B-it-litert-lm",
                expectedSizeBytes = 3_930_000_000L,
                defaultBackend = ModelBackend.GPU,
                noteKo = "약 3.66GB, 한국어 도구 호출 정확도 최우선 (Galaxy S24 Ultra 12GB 권장)",
            ),
            KnownModelSpec(
                id = "gemma-4-E2B-it",
                displayName = "Gemma 4 E2B (경량 · 고속)",
                repoId = "litert-community/gemma-4-E2B-it-litert-lm",
                expectedSizeBytes = 2_770_000_000L,
                defaultBackend = ModelBackend.GPU,
                noteKo = "약 2.58GB, 빠른 로딩과 적은 메모리 사용",
            ),
        )
}
