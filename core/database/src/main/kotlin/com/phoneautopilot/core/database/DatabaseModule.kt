package com.phoneautopilot.core.database

import android.content.Context
import androidx.room.Room
import com.phoneautopilot.core.database.dao.AuditEntryDao
import com.phoneautopilot.core.database.dao.ConversationTurnDao
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.database.dao.KakaoSelectorStatDao
import com.phoneautopilot.core.database.dao.MemoryFactDao
import com.phoneautopilot.core.database.dao.ModelInfoDao
import com.phoneautopilot.core.database.dao.PendingUndoDao
import com.phoneautopilot.core.database.dao.TaskItemDao
import com.phoneautopilot.core.security.DatabasePassphraseProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import javax.inject.Singleton

/**
 * Hilt module providing the SQLCipher-encrypted [AutoPilotDatabase] and all DAOs.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
        passphraseProvider: DatabasePassphraseProvider,
    ): AutoPilotDatabase {
        System.loadLibrary("sqlcipher")
        val passphrase = passphraseProvider.getOrCreatePassphrase()
        val factory = SupportOpenHelperFactory(passphrase)
        return Room.databaseBuilder(
            context.applicationContext,
            AutoPilotDatabase::class.java,
            AutoPilotDatabase.DATABASE_NAME,
        )
            .openHelperFactory(factory)
            .build()
    }

    @Provides fun provideConversationTurnDao(db: AutoPilotDatabase): ConversationTurnDao = db.conversationTurnDao()

    @Provides fun provideAuditEntryDao(db: AutoPilotDatabase): AuditEntryDao = db.auditEntryDao()

    @Provides fun providePendingUndoDao(db: AutoPilotDatabase): PendingUndoDao = db.pendingUndoDao()

    @Provides fun provideMemoryFactDao(db: AutoPilotDatabase): MemoryFactDao = db.memoryFactDao()

    @Provides fun provideKakaoMessageDao(db: AutoPilotDatabase): KakaoMessageDao = db.kakaoMessageDao()

    @Provides fun provideTaskItemDao(db: AutoPilotDatabase): TaskItemDao = db.taskItemDao()

    @Provides fun provideKakaoSelectorStatDao(db: AutoPilotDatabase): KakaoSelectorStatDao = db.kakaoSelectorStatDao()

    @Provides fun provideModelInfoDao(db: AutoPilotDatabase): ModelInfoDao = db.modelInfoDao()
}
