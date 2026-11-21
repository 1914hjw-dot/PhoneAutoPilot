package com.phoneautopilot.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import com.phoneautopilot.core.database.entity.KakaoSelectorStatEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.database.entity.TaskItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationTurnDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(turn: ConversationTurnEntity)

    @Query("SELECT * FROM conversation_turns ORDER BY startedAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<ConversationTurnEntity>>

    @Query("SELECT * FROM conversation_turns ORDER BY startedAtEpochMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 10): List<ConversationTurnEntity>

    @Query("DELETE FROM conversation_turns WHERE startedAtEpochMs < :cutoffEpochMs")
    suspend fun deleteOlderThan(cutoffEpochMs: Long): Int

    @Query("DELETE FROM conversation_turns")
    suspend fun clearAll()
}

@Dao
interface AuditEntryDao {
    @Insert
    suspend fun insert(entry: AuditEntryEntity): Long

    @Query("SELECT * FROM audit_entries ORDER BY tsEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<AuditEntryEntity>>

    @Query("SELECT COUNT(*) FROM audit_entries WHERE risk = :risk AND result = 'SUCCESS' AND tsEpochMs >= :sinceEpochMs")
    suspend fun countSuccessfulSince(risk: String, sinceEpochMs: Long): Int

    @Query("DELETE FROM audit_entries WHERE tsEpochMs < :cutoffEpochMs")
    suspend fun deleteOlderThan(cutoffEpochMs: Long): Int

    @Query("DELETE FROM audit_entries")
    suspend fun clearAll()
}

@Dao
interface PendingUndoDao {
    @Insert
    suspend fun insert(undo: PendingUndoEntity): Long

    @Query("SELECT * FROM pending_undos WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PendingUndoEntity?

    @Query("DELETE FROM pending_undos WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM pending_undos WHERE expiresAtEpochMs < :nowEpochMs")
    suspend fun deleteExpired(nowEpochMs: Long): Int
}

@Dao
interface MemoryFactDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(fact: MemoryFactEntity): Long

    @Query("SELECT * FROM memory_facts ORDER BY useCount DESC, lastUsedAtEpochMs DESC")
    fun observeAll(): Flow<List<MemoryFactEntity>>

    @Query("SELECT * FROM memory_facts ORDER BY useCount DESC, lastUsedAtEpochMs DESC")
    suspend fun getAll(): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE kind = :kind AND key = :key LIMIT 1")
    suspend fun findByKey(kind: String, key: String): MemoryFactEntity?

    @Query("UPDATE memory_facts SET useCount = useCount + 1, lastUsedAtEpochMs = :nowEpochMs WHERE id = :id")
    suspend fun incrementUsage(id: Long, nowEpochMs: Long)

    @Query("DELETE FROM memory_facts WHERE key = :key")
    suspend fun deleteByKey(key: String): Int

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memory_facts")
    suspend fun clearAll()
}

@Dao
interface KakaoMessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(msg: KakaoMessageEntity): Long

    @Query("SELECT * FROM kakao_messages WHERE readByAssistant = 0 ORDER BY postedAtEpochMs ASC")
    suspend fun getUnread(): List<KakaoMessageEntity>

    @Query("SELECT * FROM kakao_messages WHERE roomKey = :roomKey AND readByAssistant = 0 ORDER BY postedAtEpochMs ASC")
    suspend fun getUnreadForRoom(roomKey: String): List<KakaoMessageEntity>

    @Query("SELECT DISTINCT roomName, roomKey, isGroup FROM kakao_messages ORDER BY postedAtEpochMs DESC LIMIT 50")
    suspend fun getRecentRooms(): List<RoomSummaryRow>

    @Query("SELECT * FROM kakao_messages ORDER BY postedAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<KakaoMessageEntity>>

    @Query("UPDATE kakao_messages SET readByAssistant = 1 WHERE id IN (:ids)")
    suspend fun markRead(ids: List<Long>)

    @Query("DELETE FROM kakao_messages WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM kakao_messages WHERE postedAtEpochMs < :cutoffEpochMs")
    suspend fun deleteOlderThan(cutoffEpochMs: Long): Int

    @Query("DELETE FROM kakao_messages")
    suspend fun clearAll()
}

data class RoomSummaryRow(
    val roomName: String,
    val roomKey: String,
    val isGroup: Boolean,
)

@Dao
interface TaskItemDao {
    @Insert
    suspend fun insert(task: TaskItemEntity): Long

    @Update
    suspend fun update(task: TaskItemEntity)

    @Query("SELECT * FROM task_items ORDER BY completedAtEpochMs IS NOT NULL ASC, dueAtEpochMs IS NULL ASC, dueAtEpochMs ASC, id DESC")
    fun observeAll(): Flow<List<TaskItemEntity>>

    @Query("SELECT * FROM task_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TaskItemEntity?

    @Query("SELECT * FROM task_items WHERE completedAtEpochMs IS NULL")
    suspend fun getIncomplete(): List<TaskItemEntity>

    @Query("SELECT * FROM task_items")
    suspend fun getAll(): List<TaskItemEntity>

    @Query("SELECT * FROM task_items WHERE remindAtEpochMs IS NOT NULL AND remindAtEpochMs > :nowEpochMs AND completedAtEpochMs IS NULL")
    suspend fun getUpcomingReminders(nowEpochMs: Long): List<TaskItemEntity>

    @Query("DELETE FROM task_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM task_items")
    suspend fun clearAll()
}

@Dao
interface KakaoSelectorStatDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(stat: KakaoSelectorStatEntity)

    @Query("SELECT * FROM kakao_selector_stats WHERE kakaoVersionCode = :versionCode AND target = :target ORDER BY successCount DESC")
    suspend fun getStats(versionCode: Long, target: String): List<KakaoSelectorStatEntity>
}

@Dao
interface ModelInfoDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: ModelInfoEntity)

    @Query("SELECT * FROM model_infos ORDER BY importedAtEpochMs DESC")
    fun observeAll(): Flow<List<ModelInfoEntity>>

    @Query("SELECT * FROM model_infos WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ModelInfoEntity?

    @Query("SELECT * FROM model_infos ORDER BY importedAtEpochMs DESC LIMIT 1")
    suspend fun getLatest(): ModelInfoEntity?

    @Query("DELETE FROM model_infos WHERE id = :id")
    suspend fun deleteById(id: String)
}
