package com.phoneautopilot.core.audit

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.AuditDecision
import com.phoneautopilot.core.model.AuditResultStatus
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.InMemoryAuditEntryDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class AuditRepositoryTest {

    @Test
    fun `records counts clears purges and redacts audit entries cleanly`() = runBlocking<Unit> {
        val dao = InMemoryAuditEntryDao()
        val clock = FakeClock(currentMillis = 1_700_000_000_000L)
        val repo = AuditRepository(dao, clock)

        repo.record(
            turnId = "t1",
            tool = "kakao.send_message",
            risk = RiskLevel.R3_EXTERNAL_SEND,
            summary = "엄마 010-1234-5678 전송",
            argsJson = """{"message":"비밀내용"}""",
            decision = AuditDecision.CONFIRMED,
            result = AuditResultStatus.SUCCESS,
        )
        clock.advanceBy(30_000L)
        repo.record(
            turnId = "t2",
            tool = "kakao.reply",
            risk = RiskLevel.R3_EXTERNAL_SEND,
            summary = "팀방 답장",
            argsJson = "{}",
            decision = AuditDecision.CONFIRMED,
            result = AuditResultStatus.FAIL,
            errorCode = ErrorCode.TIMEOUT,
        )

        assertThat(repo.countSuccessfulR3LastMinute()).isEqualTo(1)
        val recent = repo.observeRecent().first()
        assertThat(recent).hasSize(2)
        val line = repo.formatSafeDiagnosticLine(recent.last())
        assertThat(line).contains("kakao.send_message")
        assertThat(line).doesNotContain("비밀내용")

        val deleted = repo.deleteOlderThan(clock.nowMillis() - 10_000L)
        assertThat(deleted).isEqualTo(1)
        assertThat(repo.observeRecent().first()).hasSize(1)

        repo.clearAll()
        assertThat(repo.observeRecent().first()).isEmpty()
    }
}
