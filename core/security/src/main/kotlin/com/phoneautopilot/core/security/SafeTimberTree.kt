package com.phoneautopilot.core.security

import android.util.Log
import timber.log.Timber

/**
 * Debug Timber tree that passes every log message and throwable message through [Redactor].
 */
class RedactingDebugTree : Timber.DebugTree() {
    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        val safeMsg = Redactor.redact(message)
        val safeThrowableMsg = t?.let { Redactor.redact("${it::class.simpleName}: ${it.message.orEmpty()}") }
        val finalMsg = if (safeThrowableMsg != null) "$safeMsg ($safeThrowableMsg)" else safeMsg
        Log.println(priority, tag ?: "AutoPilot", finalMsg)
    }
}

/**
 * Release Timber tree that drops verbose/debug logs and emits only redacted errors without payloads.
 */
class ReleaseNoContentTree : Timber.Tree() {
    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        if (priority < Log.ERROR) return
        val safeTag = tag ?: "AutoPilot"
        Log.println(Log.ERROR, safeTag, "Error logged (content suppressed in release)")
    }
}
