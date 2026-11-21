package com.phoneautopilot.core.common

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Abstracts device security and installed-package checks for PolicyEngine and tools.
 */
interface DeviceStateProvider {
    fun isScreenLocked(): Boolean

    fun isPackageInstalled(packageName: String): Boolean

    fun getPackageVersionCode(packageName: String): Long?
}

/**
 * Android system implementation backed by KeyguardManager and PackageManager.
 */
class AndroidDeviceStateProvider
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : DeviceStateProvider {
    override fun isScreenLocked(): Boolean {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return keyguard?.isKeyguardLocked ?: false
    }

    override fun isPackageInstalled(packageName: String): Boolean {
        return getPackageVersionCode(packageName) != null
    }

    override fun getPackageVersionCode(packageName: String): Long? {
        return try {
            val info =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(0L),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(packageName, 0)
                }
            info.longVersionCode
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
