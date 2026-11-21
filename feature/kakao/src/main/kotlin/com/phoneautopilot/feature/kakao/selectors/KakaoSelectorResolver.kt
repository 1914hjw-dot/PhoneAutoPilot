package com.phoneautopilot.feature.kakao.selectors

import android.content.Context
import com.phoneautopilot.core.database.dao.KakaoSelectorStatDao
import com.phoneautopilot.core.database.entity.KakaoSelectorStatEntity
import com.phoneautopilot.core.model.KakaoSelectorConfig
import com.phoneautopilot.core.model.SelectorCandidate
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loads versioned KakaoTalk UI selector strategies from `assets/kakao_selectors.json` and
 * orders candidate strategies using per-version historical success metrics.
 */
@Singleton
class KakaoSelectorResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val statDao: KakaoSelectorStatDao,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val config: KakaoSelectorConfig by lazy {
        val text = context.assets.open("kakao_selectors.json").bufferedReader().use { it.readText() }
        json.decodeFromString(KakaoSelectorConfig.serializer(), text)
    }

    fun candidatesFor(target: String): List<SelectorCandidate> {
        return config.targets[target].orEmpty()
    }

    fun allTargetNames(): Set<String> = config.targets.keys

    suspend fun preferredOrder(versionCode: Long, target: String): List<Int> {
        val stats = statDao.getStats(versionCode, target)
        return stats.filter { it.successCount > it.failCount }.map { it.candidateIndex }
    }

    suspend fun recordOutcome(versionCode: Long, target: String, candidateIndex: Int, success: Boolean) {
        val existing = statDao.getStats(versionCode, target).firstOrNull { it.candidateIndex == candidateIndex }
        val updated = if (existing != null) {
            existing.copy(
                successCount = existing.successCount + if (success) 1 else 0,
                failCount = existing.failCount + if (success) 0 else 1,
            )
        } else {
            KakaoSelectorStatEntity(
                kakaoVersionCode = versionCode,
                target = target,
                candidateIndex = candidateIndex,
                successCount = if (success) 1 else 0,
                failCount = if (success) 0 else 1,
            )
        }
        statDao.upsert(updated)
    }
}
