package com.phoneautopilot.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.phoneautopilot.core.database.dao.AuditEntryDao
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.database.dao.KakaoSelectorStatDao
import com.phoneautopilot.core.database.dao.MemoryFactDao
import com.phoneautopilot.core.database.dao.ModelInfoDao
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.database.dao.TaskItemDao
import com.phoneautopilot.core.database.entity.AuditEntryEntity
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import com.phoneautopilot.core.database.entity.KakaoSelectorStatEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.database.entity.ModelInfoEntity
import com.phoneautopilot.core.database.entity.PendingUndoEntity
import com.phoneautopilot.core.database.entity.TaskItemEntity

/**
 * Encrypted local SQLCipher Room database housing all user turns, audit entries, memories,
 * KakaoTalk notification cache, tasks, selector stats, and imported model metadata.
 */
@Database(
    entities = [
        ConversationTurnEntity::class,
        AuditEntryEntity::class,
        PendingUndoEntity::class,
        MemoryFactEntity::class,
        KakaoMessageEntity::class,
        TaskItemEntity::class,
        KakaoSelectorStatEntity::class,
        ModelInfoEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AutoPilotDatabase : RoomDatabase() {
    abstract fun conversationTurnDao(): ConversationTurnDao
    abstract fun auditEntryDao(): AuditEntryDao
    abstract fun pendingUndoDao(): PendingUndoDao
    abstract fun memoryFactDao(): MemoryFactDao
    abstract fun kakaoMessageDao(): KakaoMessageDao
    abstract fun taskItemDao(): TaskItemDao
    abstract fun kakaoSelectorStatDao(): KakaoSelectorStatDao
    abstract fun modelInfoDao(): ModelInfoDao

    companion object {
        const val DATABASE_NAME = "autopilot_encrypted.db"
    }
}
