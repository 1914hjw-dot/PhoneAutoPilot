package com.phoneautopilot

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.common.DefaultDispatcherProvider
import com.phoneautopilot.core.database.AutoPilotDatabase
import com.phoneautopilot.core.database.DatabaseModule
import com.phoneautopilot.core.database.DatabaseWiper
import com.phoneautopilot.core.database.entity.ConversationTurnEntity
import com.phoneautopilot.core.database.entity.MemoryFactEntity
import com.phoneautopilot.core.datastore.DataStoreSettingsRepository
import com.phoneautopilot.core.llm.runtime.IsolatedProcessLlmEngine
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RetentionTtl
import com.phoneautopilot.core.security.DatabasePassphraseProvider
import com.phoneautopilot.core.security.KeystoreManager
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutoPilotDeviceSmokeTest {

    @Test
    fun devicePackageAppNameWakeWordAndZeroNetworkPermissions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThat(context.packageName).startsWith("com.phoneautopilot")
        assertThat(context.getString(R.string.app_name)).isEqualTo("오토파일럿")
        assertThat(context.getString(R.string.wake_word)).isEqualTo("쿼츠")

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
    fun encryptedSqlCipherDatabaseHeaderIsNotPlaintextAndSupportsCrudAndWipe() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val passphraseProvider = DatabasePassphraseProvider(context, KeystoreManager(context))
        val db1 = DatabaseModule.provideDatabase(context, passphraseProvider)
        db1.conversationTurnDao().upsert(sampleTurn())
        db1.memoryFactDao().upsert(sampleMemory())
        assertThat(db1.conversationTurnDao().getRecent(10).map { it.id }).contains("smoke-turn-1")
        db1.close()

        val dbFile = context.getDatabasePath(AutoPilotDatabase.DATABASE_NAME)
        assertThat(dbFile.exists()).isTrue()
        assertThat(dbFile.length()).isAtLeast(16L)
        val header = dbFile.inputStream().use { it.readNBytes(16).toString(Charsets.US_ASCII) }
        assertThat(header).doesNotContain("SQLite format 3")

        val db2 = DatabaseModule.provideDatabase(context, passphraseProvider)
        try {
            assertThat(db2.memoryFactDao().findByKey("ALIAS", "엄마")?.value).isEqualTo("우리엄마❤️")
            DatabaseWiper(context, db2, passphraseProvider).wipeAllData()
            assertThat(db2.conversationTurnDao().getRecent(10)).isEmpty()
            assertThat(db2.memoryFactDao().getAll()).isEmpty()
            assertThat(dbFile.exists()).isFalse()
        } finally {
            db2.close()
        }
    }

    @Test
    fun isolatedLlmProcessBindsOverAidlAndGeneratesResponse() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = IsolatedProcessLlmEngine(context, DefaultDispatcherProvider())
        try {
            val response = engine.generate(
                LlmRequest(
                    requestId = "device-smoke-1",
                    systemPrompt = "sys",
                    userPrompt = "내일 오후 3시 치과 등록해줘",
                    allowTools = true,
                ),
            )
            assertThat(response.text).contains("calendar.create_event")
        } finally {
            engine.unload()
        }
    }

    @Test
    fun dataStoreSettingsEnforcesDualR1ModesAnd24hRetentionOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = DataStoreSettingsRepository(context)
        repo.resetAll()
        try {
            val defaults = repo.current()
            assertThat(defaults.r1PolicyMode).isEqualTo(R1PolicyMode.ALLOW_WITH_5S_UNDO)
            assertThat(defaults.retentionTtl).isEqualTo(RetentionTtl.HOURS_24)
            assertThat(defaults.kakaoRiskConsentAccepted).isFalse()

            repo.update {
                it.copy(
                    r1PolicyMode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION,
                    kakaoRiskConsentAccepted = true,
                    kakaoRiskConsentTimestampMs = 1_795_000_000_000L,
                )
            }
            val updated = repo.current()
            assertThat(updated.r1PolicyMode).isEqualTo(R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION)
            assertThat(updated.kakaoRiskConsentAccepted).isTrue()
        } finally {
            repo.resetAll()
        }
    }

    private fun sampleTurn(): ConversationTurnEntity =
        ConversationTurnEntity(
            id = "smoke-turn-1",
            startedAtEpochMs = 1_795_000_000_000L,
            inputText = "내일 오후 3시 치과 일정 잡아줘",
            inputMode = "TEXT",
            decisionJson = null,
            status = "DONE",
            responseText = "일정을 등록했어요.",
            tainted = false,
        )

    private fun sampleMemory(): MemoryFactEntity =
        MemoryFactEntity(
            kind = "ALIAS",
            key = "엄마",
            value = "우리엄마❤️",
            source = "user_confirmed",
            createdAtEpochMs = 1_795_000_000_000L,
            lastUsedAtEpochMs = 1_795_000_000_000L,
            useCount = 1,
        )
}
