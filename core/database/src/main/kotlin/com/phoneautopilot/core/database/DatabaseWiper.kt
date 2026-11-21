package com.phoneautopilot.core.database

import android.content.Context
import com.phoneautopilot.core.security.DatabasePassphraseProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Securely wipes all database files, SQLite journals, and Keystore keys on user data reset.
 */
@Singleton
class DatabaseWiper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AutoPilotDatabase,
    private val passphraseProvider: DatabasePassphraseProvider,
) {
    /** Clears all tables and purges DB files and encryption keys. */
    suspend fun wipeAllData() {
        database.clearAllTables()
        val dbFile = context.getDatabasePath(AutoPilotDatabase.DATABASE_NAME)
        listOf(
            dbFile,
            dbFile.resolveSibling("${AutoPilotDatabase.DATABASE_NAME}-wal"),
            dbFile.resolveSibling("${AutoPilotDatabase.DATABASE_NAME}-shm"),
            dbFile.resolveSibling("${AutoPilotDatabase.DATABASE_NAME}-journal"),
        ).forEach { file ->
            if (file.exists()) {
                file.delete()
            }
        }
        passphraseProvider.wipeAllKeys()
    }
}
