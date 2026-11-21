package com.phoneautopilot.core.a11y

import com.phoneautopilot.core.model.SelectorCandidate
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.core.model.UiTree
import kotlinx.coroutines.flow.StateFlow

/**
 * Unified UI automation driver implemented by [LiveA11yDriver] on Android and fake drivers in tests.
 */
interface UiAutomationDriver {
    val isServiceConnected: Boolean
    val isAborted: Boolean
    val activePackage: StateFlow<String?>

    fun beginSession(statusLabel: String)
    fun updateOverlayStatus(statusLabel: String)
    fun endSession(restorePreviousApp: Boolean)
    fun requestAbort()

    suspend fun launchPackage(packageName: String): Boolean
    suspend fun waitForWindow(packageName: String, timeoutMs: Long): Boolean
    suspend fun find(
        candidates: List<SelectorCandidate>,
        timeoutMs: Long,
        preferredOrder: List<Int> = emptyList(),
    ): Pair<UiNodeSnapshot, Int>?

    suspend fun findAll(candidates: List<SelectorCandidate>): List<UiNodeSnapshot>
    suspend fun click(node: UiNodeSnapshot): Boolean
    suspend fun setText(node: UiNodeSnapshot, text: String): Boolean
    suspend fun clearText(node: UiNodeSnapshot): Boolean
    suspend fun scroll(node: UiNodeSnapshot, forward: Boolean): Boolean
    suspend fun performBack(): Boolean
    fun snapshot(): UiTree?
}
