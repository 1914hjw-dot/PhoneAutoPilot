package com.phoneautopilot.core.memory

import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.MemoryFactDao
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.model.MemoryKind
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages long-term user-confirmed alias mappings (e.g. "엄마" -> "우리엄마❤️") and preferences.
 */
@Singleton
class MemoryRepository @Inject constructor(
    private val memoryFactDao: MemoryFactDao,
    private val nameMatcher: KoreanNameMatcher,
    private val clock: AppClock,
) {
    fun observeAll(): Flow<List<MemoryFactEntity>> = memoryFactDao.observeAll()

    suspend fun remember(
        key: String,
        value: String,
        kind: MemoryKind = MemoryKind.ALIAS,
        source: String = "user_confirmed",
    ): Long {
        val now = clock.nowMillis()
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        val existing = memoryFactDao.findByKey(kind.name, cleanKey)
        val entity = if (existing != null) {
            existing.copy(value = cleanValue, lastUsedAtEpochMs = now, useCount = existing.useCount + 1)
        } else {
            MemoryFactEntity(
                kind = kind.name,
                key = cleanKey,
                value = cleanValue,
                source = source,
                createdAtEpochMs = now,
                lastUsedAtEpochMs = now,
                useCount = 1,
            )
        }
        return memoryFactDao.upsert(entity)
    }

    suspend fun forget(key: String): Int = memoryFactDao.deleteByKey(key.trim())

    suspend fun deleteById(id: Long) = memoryFactDao.deleteById(id)

    suspend fun resolveAlias(query: String): MemoryFactEntity? {
        val all = memoryFactDao.getAll()
        val exact = all.firstOrNull { it.key.equals(query.trim(), ignoreCase = true) }
        if (exact != null) {
            memoryFactDao.incrementUsage(exact.id, clock.nowMillis())
            return exact
        }
        val ranked = nameMatcher.match(query, all, { it.key }, minScore = 0.72)
        val top = ranked.firstOrNull()?.item ?: return null
        memoryFactDao.incrementUsage(top.id, clock.nowMillis())
        return top
    }

    /** Returns up to [limit] relevant memory pairs for prompt context injection. */
    suspend fun findRelevantForPrompt(utterance: String, limit: Int = 5): List<Pair<String, String>> {
        val all = memoryFactDao.getAll()
        if (all.isEmpty()) return emptyList()
        val directMatches = all.filter { fact ->
            utterance.contains(fact.key, ignoreCase = true) || utterance.contains(fact.value, ignoreCase = true)
        }
        val fuzzyMatches = if (directMatches.size < limit) {
            nameMatcher.match(utterance, all, { it.key }, minScore = 0.5).map { it.item }
        } else {
            emptyList()
        }
        return (directMatches + fuzzyMatches)
            .distinctBy { it.id }
            .take(limit)
            .map { it.key to it.value }
    }

    suspend fun clearAll() = memoryFactDao.clearAll()
}
