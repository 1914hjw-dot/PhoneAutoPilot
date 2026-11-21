package com.phoneautopilot.core.audit

import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.AuditEntryDao
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.model.AuditDecision
import com.phoneautopilot.core.model.AuditResultStatus
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.security.Redactor
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes and queries encrypted local audit log entries (shown transparently in Settings -> Audit Log).
 */
@Singleton
class AuditRepository @Inject constructor(
    private val auditEntryDao: AuditEntryDao,
    private val clock: AppClock,
) {
    fun observeRecent(limit: Int = 200): Flow<List<AuditEntryEntity>> = auditEntryDao.observeRecent(limit)

    suspend fun record(
        turnId: String,
        tool: String,
        risk: RiskLevel,
        summary: String,
        argsJson: String,
        decision: AuditDecision,
        result: AuditResultStatus,
        errorCode: ErrorCode? = null,
    ): Long {
        val entry = AuditEntryEntity(
            turnId = turnId,
            tsEpochMs = clock.nowMillis(),
            tool = tool,
            risk = risk.name,
            summary = summary,
            argsJson = argsJson,
            decision = decision.name,
            result = result.name,
            errorCode = errorCode?.name,
        )
        return auditEntryDao.insert(entry)
    }

    suspend fun countSuccessfulR3LastMinute(): Int {
        val since = clock.nowMillis() - 60_000L
        return auditEntryDao.countSuccessfulSince(RiskLevel.R3_EXTERNAL_SEND.name, since)
    }

    suspend fun deleteOlderThan(cutoffEpochMs: Long): Int = auditEntryDao.deleteOlderThan(cutoffEpochMs)

    suspend fun clearAll() = auditEntryDao.clearAll()

    /** Produces a redacted single-line description safe for diagnostics export. */
    fun formatSafeDiagnosticLine(entry: AuditEntryEntity): String {
        return Redactor.redact("${entry.tsEpochMs} [${entry.risk}] ${entry.tool} -> ${entry.decision}/${entry.result}")
    }
}
