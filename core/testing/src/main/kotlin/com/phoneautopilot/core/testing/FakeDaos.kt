package com.phoneautopilot.core.testing

import com.phoneautopilot.core.database.dao.AuditEntryDao
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.database.dao.KakaoSelectorStatDao
import com.phoneautopilot.core.database.dao.MemoryFactDao
import com.phoneautopilot.core.database.dao.ModelInfoDao
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.database.dao.RoomSummaryRow
import com.phoneautopilot.core.database.dao.TaskItemDao
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import com.phoneautopilot.core.database.entity.KakaoSelectorStatEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.database.entity.TaskItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class InMemoryTaskItemDao : TaskItemDao {
    private var nextId = 1L
    private val items = MutableStateFlow<List<TaskItemEntity>>(emptyList())

    override suspend fun insert(task: TaskItemEntity): Long {
        val assigned = if (task.id == 0L) nextId++ else task.id
        items.value = items.value.filterNot { it.id == assigned } + task.copy(id = assigned)
        return assigned
    }

    override suspend fun update(task: TaskItemEntity) {
        items.value = items.value.map { if (it.id == task.id) task else it }
    }

    override fun observeAll(): Flow<List<TaskItemEntity>> =
        items.map { list ->
            list.sortedWith(
                compareBy<TaskItemEntity> { it.completedAtEpochMs != null }
                    .thenBy { it.dueAtEpochMs == null }
                    .thenBy { it.dueAtEpochMs ?: Long.MAX_VALUE }
                    .thenByDescending { it.id },
            )
        }

    override suspend fun getById(id: Long): TaskItemEntity? = items.value.firstOrNull { it.id == id }

    override suspend fun getIncomplete(): List<TaskItemEntity> = items.value.filter { it.completedAtEpochMs == null }

    override suspend fun getAll(): List<TaskItemEntity> = items.value

    override suspend fun getUpcomingReminders(nowEpochMs: Long): List<TaskItemEntity> =
        items.value.filter {
            val r = it.remindAtEpochMs
            r != null && r > nowEpochMs && it.completedAtEpochMs == null
        }

    override suspend fun deleteById(id: Long) {
        items.value = items.value.filterNot { it.id == id }
    }

    override suspend fun clearAll() {
        items.value = emptyList()
    }
}

class InMemoryConversationTurnDao : ConversationTurnDao {
    private val turns = MutableStateFlow<List<ConversationTurnEntity>>(emptyList())

    override suspend fun upsert(turn: ConversationTurnEntity) {
        turns.value = turns.value.filterNot { it.id == turn.id } + turn
    }

    override fun observeRecent(limit: Int): Flow<List<ConversationTurnEntity>> =
        turns.map { list -> list.sortedByDescending { it.startedAtEpochMs }.take(limit) }

    override suspend fun getRecent(limit: Int): List<ConversationTurnEntity> =
        turns.value.sortedByDescending { it.startedAtEpochMs }.take(limit)

    override suspend fun deleteOlderThan(cutoffEpochMs: Long): Int {
        val before = turns.value.size
        turns.value = turns.value.filter { it.startedAtEpochMs >= cutoffEpochMs }
        return before - turns.value.size
    }

    override suspend fun clearAll() {
        turns.value = emptyList()
    }
}

class InMemoryAuditEntryDao : AuditEntryDao {
    private var nextId = 1L
    private val entries = MutableStateFlow<List<AuditEntryEntity>>(emptyList())

    override suspend fun insert(entry: AuditEntryEntity): Long {
        val assigned = if (entry.id == 0L) nextId++ else entry.id
        entries.value = entries.value + entry.copy(id = assigned)
        return assigned
    }

    override fun observeRecent(limit: Int): Flow<List<AuditEntryEntity>> =
        entries.map { list -> list.sortedByDescending { it.tsEpochMs }.take(limit) }

    override suspend fun countSuccessfulSince(risk: String, sinceEpochMs: Long): Int =
        entries.value.count { it.risk == risk && it.result == "SUCCESS" && it.tsEpochMs >= sinceEpochMs }

    override suspend fun deleteOlderThan(cutoffEpochMs: Long): Int {
        val before = entries.value.size
        entries.value = entries.value.filter { it.tsEpochMs >= cutoffEpochMs }
        return before - entries.value.size
    }

    override suspend fun clearAll() {
        entries.value = emptyList()
    }
}

class InMemoryPendingUndoDao : PendingUndoDao {
    private var nextId = 1L
    private val undos = mutableListOf<PendingUndoEntity>()

    override suspend fun insert(undo: PendingUndoEntity): Long {
        val assigned = if (undo.id == 0L) nextId++ else undo.id
        undos.add(undo.copy(id = assigned))
        return assigned
    }

    override suspend fun getById(id: Long): PendingUndoEntity? = undos.firstOrNull { it.id == id }

    override suspend fun deleteById(id: Long) {
        undos.removeAll { it.id == id }
    }

    override suspend fun deleteExpired(nowEpochMs: Long): Int {
        val before = undos.size
        undos.removeAll { it.expiresAtEpochMs < nowEpochMs }
        return before - undos.size
    }
}

class InMemoryKakaoMessageDao : KakaoMessageDao {
    private var nextId = 1L
    private val messages = MutableStateFlow<List<KakaoMessageEntity>>(emptyList())

    override suspend fun insertIfNew(msg: KakaoMessageEntity): Long {
        if (messages.value.any { it.dedupHash == msg.dedupHash }) return -1L
        val assigned = if (msg.id == 0L) nextId++ else msg.id
        messages.value = messages.value + msg.copy(id = assigned)
        return assigned
    }

    override suspend fun getUnread(): List<KakaoMessageEntity> =
        messages.value.filter { !it.readByAssistant }.sortedBy { it.postedAtEpochMs }

    override suspend fun getUnreadForRoom(roomKey: String): List<KakaoMessageEntity> =
        messages.value.filter { it.roomKey == roomKey && !it.readByAssistant }.sortedBy { it.postedAtEpochMs }

    override suspend fun getRecentRooms(): List<RoomSummaryRow> =
        messages.value
            .sortedByDescending { it.postedAtEpochMs }
            .distinctBy { it.roomName to it.roomKey }
            .take(50)
            .map { RoomSummaryRow(it.roomName, it.roomKey, it.isGroup) }

    override fun observeRecent(limit: Int): Flow<List<KakaoMessageEntity>> =
        messages.map { list -> list.sortedByDescending { it.postedAtEpochMs }.take(limit) }

    override suspend fun markRead(ids: List<Long>) {
        val idSet = ids.toSet()
        messages.value = messages.value.map { if (it.id in idSet) it.copy(readByAssistant = true) else it }
    }

    override suspend fun deleteByIds(ids: List<Long>) {
        val idSet = ids.toSet()
        messages.value = messages.value.filterNot { it.id in idSet }
    }

    override suspend fun deleteOlderThan(cutoffEpochMs: Long): Int {
        val before = messages.value.size
        messages.value = messages.value.filter { it.postedAtEpochMs >= cutoffEpochMs }
        return before - messages.value.size
    }

    override suspend fun clearAll() {
        messages.value = emptyList()
    }
}

class InMemoryKakaoSelectorStatDao : KakaoSelectorStatDao {
    private val stats = mutableListOf<KakaoSelectorStatEntity>()

    override suspend fun upsert(stat: KakaoSelectorStatEntity) {
        stats.removeAll {
            it.kakaoVersionCode == stat.kakaoVersionCode &&
                it.target == stat.target &&
                it.candidateIndex == stat.candidateIndex
        }
        stats.add(stat)
    }

    override suspend fun getStats(versionCode: Long, target: String): List<KakaoSelectorStatEntity> =
        stats
            .filter { it.kakaoVersionCode == versionCode && it.target == target }
            .sortedByDescending { it.successCount }
}

class InMemoryMemoryFactDao : MemoryFactDao {
    private var nextId = 1L
    private val facts = MutableStateFlow<List<MemoryFactEntity>>(emptyList())

    override suspend fun upsert(fact: MemoryFactEntity): Long {
        val existing = facts.value.firstOrNull { it.kind == fact.kind && it.key == fact.key }
        val assigned = if (fact.id != 0L) fact.id else existing?.id ?: nextId++
        facts.value = facts.value.filterNot { it.id == assigned } + fact.copy(id = assigned)
        return assigned
    }

    override fun observeAll(): Flow<List<MemoryFactEntity>> =
        facts.map { list ->
            list.sortedWith(
                compareByDescending<MemoryFactEntity> { it.useCount }.thenByDescending { it.lastUsedAtEpochMs },
            )
        }

    override suspend fun getAll(): List<MemoryFactEntity> =
        facts.value.sortedWith(compareByDescending<MemoryFactEntity> { it.useCount }.thenByDescending { it.lastUsedAtEpochMs })

    override suspend fun findByKey(kind: String, key: String): MemoryFactEntity? =
        facts.value.firstOrNull { it.kind == kind && it.key == key }

    override suspend fun incrementUsage(id: Long, nowEpochMs: Long) {
        facts.value = facts.value.map {
            if (it.id == id) it.copy(useCount = it.useCount + 1, lastUsedAtEpochMs = nowEpochMs) else it
        }
    }

    override suspend fun deleteByKey(key: String): Int {
        val before = facts.value.size
        facts.value = facts.value.filterNot { it.key == key }
        return before - facts.value.size
    }

    override suspend fun deleteById(id: Long) {
        facts.value = facts.value.filterNot { it.id == id }
    }

    override suspend fun clearAll() {
        facts.value = emptyList()
    }
}

class InMemoryModelInfoDao : ModelInfoDao {
    private val models = MutableStateFlow<List<ModelInfoEntity>>(emptyList())

    override suspend fun upsert(model: ModelInfoEntity) {
        models.value = models.value.filterNot { it.id == model.id } + model
    }

    override fun observeAll(): Flow<List<ModelInfoEntity>> =
        models.map { list -> list.sortedByDescending { it.importedAtEpochMs } }

    override suspend fun getById(id: String): ModelInfoEntity? = models.value.firstOrNull { it.id == id }

    override suspend fun getLatest(): ModelInfoEntity? = models.value.maxByOrNull { it.importedAtEpochMs }

    override suspend fun deleteById(id: String) {
        models.value = models.value.filterNot { it.id == id }
    }
}
