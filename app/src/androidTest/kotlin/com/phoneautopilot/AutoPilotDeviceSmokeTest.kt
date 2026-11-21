package com.phoneautopilot

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.database.DatabaseModule
import com.phoneautopilot.core.database.DatabaseWiper
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.security.DatabasePassphraseProvider
import com.phoneautopilot.core.security.KeystoreManager
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutoPilotDeviceSmokeTest {

    @Test
    fun devicePackageAndZeroNetworkPermissions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThat(context.packageName).startsWith("com.phoneautopilot")

        val info =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
        val permissions = info.requestedPermissions?.toList().orEmpty()
        assertThat(permissions).doesNotContain(Manifest.permission.INTERNET)
        assertThat(permissions).doesNotContain(Manifest.permission.ACCESS_NETWORK_STATE)
    }

    @Test
    fun encryptedSqlCipherDatabaseInsertQueryAndWipe() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val keystore = KeystoreManager(context)
        val passphraseProvider = DatabasePassphraseProvider(context, keystore)
        val db = DatabaseModule.provideDatabase(context, passphraseProvider)
        val wiper = DatabaseWiper(context, db, passphraseProvider)

        try {
            val turn = ConversationTurnEntity(
                id = "smoke-turn-1",
                startedAtEpochMs = 1_795_000_000_000L,
                inputText = "내일 오후 3시 치과 일정 잡아줘",
                inputMode = "TEXT",
                decisionJson = null,
                status = "DONE",
                responseText = "일정을 등록했어요.",
                tainted = false,
            )
            db.conversationTurnDao().upsert(turn)
            val stored = db.conversationTurnDao().getRecent(10)
            assertThat(stored.map { it.id }).contains("smoke-turn-1")

            wiper.wipeAllData()
            assertThat(db.conversationTurnDao().getRecent(10)).isEmpty()
        } finally {
            db.close()
        }
    }
}
