package com.phoneautopilot

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.phoneautopilot.core.security.RedactingDebugTree
import com.phoneautopilot.core.security.ReleaseNoContentTree
import com.phoneautopilot.feature.settings.TtlCleanupWorker
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import javax.inject.Inject

/**
 * Application entry point initializing Hilt, redacted Timber logging, and offline WorkManager.
 */
@HiltAndroidApp
class AutoPilotApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (Timber.forest().isEmpty()) {
            Timber.plant(if (isDebuggable) RedactingDebugTree() else ReleaseNoContentTree())
        }
        runCatching { TtlCleanupWorker.schedulePeriodic(this) }
    }
}
