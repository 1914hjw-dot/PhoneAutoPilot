package com.phoneautopilot.core.memory

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.MemoryKind
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.InMemoryMemoryFactDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class MemoryRepositoryTest {

    @Test
    fun `stores resolves fuzzy aliases retrieves prompt pairs and forgets cleanly`() = runBlocking<Unit> {
        val dao = InMemoryMemoryFactDao()
        val clock = FakeClock()
        val repo = MemoryRepository(dao, KoreanNameMatcher(), clock)

        val id1 = repo.remember(key = "엄마", value = "우리엄마❤️", kind = MemoryKind.ALIAS)
        repo.remember(key = "개발팀", value = "개발팀 단톡방", kind = MemoryKind.ALIAS)
        assertThat(repo.observeAll().first()).hasSize(2)

        val exact = repo.resolveAlias("엄마")
        assertThat(exact?.value).isEqualTo("우리엄마❤️")

        val fuzzy = repo.resolveAlias("어머니")
        assertThat(fuzzy?.value).isEqualTo("우리엄마❤️")

        val relevant = repo.findRelevantForPrompt("엄마한테 오늘 늦는다고 카톡 보내줘")
        assertThat(relevant).contains("엄마" to "우리엄마❤️")

        assertThat(repo.forget("개발팀")).isEqualTo(1)
        repo.deleteById(id1)
        assertThat(repo.observeAll().first()).isEmpty()

        repo.remember("선호캘린더", "개인", kind = MemoryKind.PREFERENCE)
        repo.clearAll()
        assertThat(repo.observeAll().first()).isEmpty()
    }
}
