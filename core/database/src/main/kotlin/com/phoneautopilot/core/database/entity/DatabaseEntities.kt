package com.phoneautopilot.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversation_turns")
data class ConversationTurnEntity(
    @PrimaryKey val id: String,
    val startedAtEpochMs: Long,
    val inputText: String,
    val inputMode: String,
    val decisionJson: String?,
    val status: String,
    val responseText: String,
    val tainted: Boolean,
)

@Entity(
    tableName = "audit_entries",
    indices = [Index(value = ["tsEpochMs"]), Index(value = ["tool"])],
)
data class AuditEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val turnId: String,
    val tsEpochMs: Long,
    val tool: String,
    val risk: String,
    val summary: String,
    val argsJson: String,
    val decision: String,
    val result: String,
    val errorCode: String?,
)

@Entity(tableName = "pending_undos")
data class PendingUndoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val auditId: Long,
    val undoSpecJson: String,
    val expiresAtEpochMs: Long,
)

@Entity(
    tableName = "memory_facts",
    indices = [Index(value = ["kind", "key"], unique = true)],
)
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val kind: String,
    val key: String,
    val value: String,
    val source: String,
    val createdAtEpochMs: Long,
    val lastUsedAtEpochMs: Long,
    val useCount: Int,
)

@Entity(
    tableName = "kakao_messages",
    indices = [
        Index(value = ["dedupHash"], unique = true),
        Index(value = ["roomKey", "postedAtEpochMs"]),
    ],
)
data class KakaoMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val roomKey: String,
    val roomName: String,
    val isGroup: Boolean,
    val sender: String,
    val text: String,
    val postedAtEpochMs: Long,
    val contentHidden: Boolean,
    val readByAssistant: Boolean,
    val dedupHash: String,
)

@Entity(
    tableName = "task_items",
    indices = [Index(value = ["dueAtEpochMs"]), Index(value = ["completedAtEpochMs"])],
)
data class TaskItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val notes: String = "",
    val dueAtEpochMs: Long? = null,
    val dueAllDay: Boolean = false,
    val remindAtEpochMs: Long? = null,
    val priority: String = "normal",
    val listName: String = "기본",
    val completedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val calendarMirrorEventId: Long? = null,
)

@Entity(
    tableName = "kakao_selector_stats",
    primaryKeys = ["kakaoVersionCode", "target", "candidateIndex"],
)
data class KakaoSelectorStatEntity(
    val kakaoVersionCode: Long,
    val target: String,
    val candidateIndex: Int,
    val successCount: Int,
    val failCount: Int,
)

@Entity(tableName = "model_infos")
data class ModelInfoEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
    val importedAtEpochMs: Long,
    val backend: String,
    val benchmarkJson: String?,
    val localPath: String,
)
