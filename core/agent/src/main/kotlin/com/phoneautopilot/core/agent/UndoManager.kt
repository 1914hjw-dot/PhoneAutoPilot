package com.phoneautopilot.core.agent

import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.model.UndoSpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores and executes time-bounded reversible R1 actions (5-second Undo window).
 */
@Singleton
class UndoManager @Inject constructor(
    private val pendingUndoDao: PendingUndoDao,
    private val toolRegistry: ToolRegistry,
    private val clock: AppClock,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun register(auditId: Long, spec: UndoSpec, windowMs: Long = 5_000L): Long {
        val entity = PendingUndoEntity(
            auditId = auditId,
            undoSpecJson = json.encodeToString(spec),
            expiresAtEpochMs = clock.nowMillis() + windowMs,
        )
        return pendingUndoDao.insert(entity)
    }

    suspend fun executeUndo(undoId: Long): Boolean {
        val entity = pendingUndoDao.getById(undoId) ?: return false
        pendingUndoDao.deleteById(undoId)
        if (clock.nowMillis() > entity.expiresAtEpochMs) return false
        val spec = runCatching { json.decodeFromString(UndoSpec.serializer(), entity.undoSpecJson) }.getOrNull()
            ?: return false
        val tool = toolRegistry.get(spec.tool) ?: return false
        return tool.undo(spec.undoParams)
    }

    suspend fun purgeExpired(): Int = pendingUndoDao.deleteExpired(clock.nowMillis())
}
