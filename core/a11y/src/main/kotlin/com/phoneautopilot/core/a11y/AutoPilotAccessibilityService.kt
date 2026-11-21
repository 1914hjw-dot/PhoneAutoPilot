package com.phoneautopilot.core.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.common.DispatcherProvider
import com.phoneautopilot.core.model.NodeBounds
import com.phoneautopilot.core.model.SelectorCandidate
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.core.model.UiTree
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Accessibility service strictly constrained by XML config to `com.kakao.talk` and inactive
 * unless an automation session has been explicitly triggered by the user.
 */
class AutoPilotAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        connectedFlow.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!sessionActive.get() || event == null) return
        val pkg = event.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            activePackageFlow.value = pkg
            if (pkg == KAKAOTALK_PACKAGE) {
                windowSignal?.complete(Unit)
            }
        }
        contentSignal?.complete(Unit)
    }

    override fun onInterrupt() {
        abortFlag.set(true)
        hideOverlay()
    }

    override fun onDestroy() {
        hideOverlay()
        instanceRef = null
        connectedFlow.value = false
        super.onDestroy()
    }

    fun showOrUpdateOverlay(label: String, onTapAbort: () -> Unit) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val bannerText = getString(R.string.a11y_overlay_abort_banner, label)
        mainHandler.post {
            val existing = overlayTextView
            if (existing != null) {
                existing.text = bannerText
                return@post
            }
            val container = LinearLayout(this).apply {
                setBackgroundColor("#CC0F172A".toColorInt())
                setPadding(36, 20, 36, 20)
                setOnClickListener {
                    abortFlag.set(true)
                    onTapAbort()
                    hideOverlay()
                }
            }
            val tv = TextView(this).apply {
                text = bannerText
                setTextColor(Color.WHITE)
                textSize = 14f
            }
            container.addView(tv)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 140
            }
            runCatching {
                wm.addView(container, params)
                overlayContainer = container
                overlayTextView = tv
            }
        }
    }

    fun hideOverlay() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        mainHandler.post {
            overlayContainer?.let { view ->
                runCatching { wm.removeView(view) }
            }
            overlayContainer = null
            overlayTextView = null
        }
    }

    private val mainHandler by lazy { android.os.Handler(mainLooper) }
    private var overlayContainer: LinearLayout? = null
    private var overlayTextView: TextView? = null

    companion object {
        const val KAKAOTALK_PACKAGE = "com.kakao.talk"

        @Volatile
        private var instanceRef: WeakReference<AutoPilotAccessibilityService>? = null

        val instance: AutoPilotAccessibilityService?
            get() = instanceRef?.get()

        val connectedFlow = MutableStateFlow(false)
        val activePackageFlow = MutableStateFlow<String?>(null)
        val sessionActive = AtomicBoolean(false)
        val abortFlag = AtomicBoolean(false)

        @Volatile
        var windowSignal: CompletableDeferred<Unit>? = null

        @Volatile
        var contentSignal: CompletableDeferred<Unit>? = null
    }
}

/**
 * Production Android [UiAutomationDriver] delegating to [AutoPilotAccessibilityService].
 */
@Singleton
class LiveA11yDriver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: AppClock,
    @Suppress("unused") private val dispatchers: DispatcherProvider,
) : UiAutomationDriver {

    private var previousAppPackage: String? = null
    private val liveNodeRefs = mutableMapOf<String, AccessibilityNodeInfo>()

    override val isServiceConnected: Boolean
        get() = AutoPilotAccessibilityService.instance != null

    override val isAborted: Boolean
        get() = AutoPilotAccessibilityService.abortFlag.get()

    override val activePackage: StateFlow<String?> = AutoPilotAccessibilityService.activePackageFlow.asStateFlow()

    override fun beginSession(statusLabel: String) {
        previousAppPackage = AutoPilotAccessibilityService.activePackageFlow.value
        AutoPilotAccessibilityService.abortFlag.set(false)
        AutoPilotAccessibilityService.sessionActive.set(true)
        AutoPilotAccessibilityService.instance?.showOrUpdateOverlay(statusLabel) {
            Timber.i("Automation aborted by user tap on accessibility overlay")
        }
    }

    override fun updateOverlayStatus(statusLabel: String) {
        AutoPilotAccessibilityService.instance?.showOrUpdateOverlay(statusLabel) {
            Timber.i("Automation aborted by user tap on accessibility overlay")
        }
    }

    override fun endSession(restorePreviousApp: Boolean) {
        AutoPilotAccessibilityService.sessionActive.set(false)
        AutoPilotAccessibilityService.instance?.hideOverlay()
        clearLiveRefs()
        val prev = previousAppPackage
        previousAppPackage = null
        if (restorePreviousApp && !prev.isNullOrBlank() && prev != AutoPilotAccessibilityService.KAKAOTALK_PACKAGE) {
            context.packageManager.getLaunchIntentForPackage(prev)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }?.let { runCatching { context.startActivity(it) } }
        }
    }

    override fun requestAbort() {
        AutoPilotAccessibilityService.abortFlag.set(true)
        AutoPilotAccessibilityService.instance?.hideOverlay()
    }

    override suspend fun launchPackage(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: return false
        context.startActivity(intent)
        return true
    }

    override suspend fun waitForWindow(packageName: String, timeoutMs: Long): Boolean {
        val deadline = clock.nowMillis() + timeoutMs
        while (clock.nowMillis() < deadline && !isAborted) {
            val svc = AutoPilotAccessibilityService.instance ?: return false
            val rootPkg = svc.rootInActiveWindow?.packageName?.toString()
            if (rootPkg == packageName) return true
            val signal = CompletableDeferred<Unit>().also { AutoPilotAccessibilityService.windowSignal = it }
            withTimeoutOrNull(250L) { signal.await() }
        }
        return false
    }

    override suspend fun find(
        candidates: List<SelectorCandidate>,
        timeoutMs: Long,
        preferredOrder: List<Int>,
    ): Pair<UiNodeSnapshot, Int>? {
        val deadline = clock.nowMillis() + timeoutMs
        while (clock.nowMillis() < deadline && !isAborted) {
            val tree = snapshot()
            if (tree != null) {
                val match = SelectorMatcher.findFirst(tree, candidates, preferredOrder)
                if (match != null) return match.node to match.candidateIndex
            }
            val signal = CompletableDeferred<Unit>().also { AutoPilotAccessibilityService.contentSignal = it }
            withTimeoutOrNull(250L) { signal.await() }
        }
        return null
    }

    override suspend fun findAll(candidates: List<SelectorCandidate>): List<UiNodeSnapshot> {
        val tree = snapshot() ?: return emptyList()
        return SelectorMatcher.findAll(tree, candidates)
    }

    override suspend fun click(node: UiNodeSnapshot): Boolean {
        if (isAborted || node.password) return false
        val info = liveNodeRefs[node.id]
        if (info != null) {
            var current: AccessibilityNodeInfo? = info
            while (current != null) {
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    humanDelay()
                    return true
                }
                current = current.parent
            }
        }
        return dispatchCenterTap(node.bounds)
    }

    override suspend fun setText(node: UiNodeSnapshot, text: String): Boolean {
        if (isAborted || node.password) return false
        val info = liveNodeRefs[node.id] ?: return false
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        humanDelay()
        return ok
    }

    override suspend fun clearText(node: UiNodeSnapshot): Boolean {
        if (node.password) return false
        val info = liveNodeRefs[node.id] ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        return info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override suspend fun scroll(node: UiNodeSnapshot, forward: Boolean): Boolean {
        if (isAborted) return false
        val info = liveNodeRefs[node.id] ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val ok = info.performAction(action)
        humanDelay()
        return ok
    }

    override suspend fun performBack(): Boolean {
        val svc = AutoPilotAccessibilityService.instance ?: return false
        val ok = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        humanDelay()
        return ok
    }

    override fun snapshot(): UiTree? {
        val svc = AutoPilotAccessibilityService.instance ?: return null
        val root = svc.rootInActiveWindow ?: return null
        clearLiveRefs()
        var counter = 0
        fun mapNode(info: AccessibilityNodeInfo): UiNodeSnapshot {
            val id = "n${counter++}"
            liveNodeRefs[id] = info
            val rect = Rect()
            info.getBoundsInScreen(rect)
            val children = (0 until info.childCount).mapNotNull { i ->
                info.getChild(i)?.let { mapNode(it) }
            }
            return UiNodeSnapshot(
                id = id,
                viewId = info.viewIdResourceName,
                className = info.className?.toString(),
                text = if (info.isPassword) null else info.text?.toString(),
                contentDesc = if (info.isPassword) null else info.contentDescription?.toString(),
                hint = if (info.isPassword) null else info.hintText?.toString(),
                packageName = info.packageName?.toString(),
                clickable = info.isClickable,
                editable = info.isEditable,
                enabled = info.isEnabled,
                password = info.isPassword,
                scrollable = info.isScrollable,
                bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom),
                children = children,
            )
        }
        return UiTree(
            packageName = root.packageName?.toString().orEmpty(),
            timestampEpochMs = clock.nowMillis(),
            root = mapNode(root),
        )
    }

    private suspend fun dispatchCenterTap(bounds: NodeBounds): Boolean {
        val svc = AutoPilotAccessibilityService.instance ?: return false
        if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) return false
        val path = Path().apply { moveTo(bounds.centerX.toFloat(), bounds.centerY.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val deferred = CompletableDeferred<Boolean>()
        svc.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    deferred.complete(false)
                }
            },
            null,
        )
        val ok = withTimeoutOrNull(1_000L) { deferred.await() } ?: false
        humanDelay()
        return ok
    }

    private suspend fun humanDelay() {
        delay(180L)
    }

    private fun clearLiveRefs() {
        liveNodeRefs.clear()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class A11yModule {
    @Binds
    @Singleton
    abstract fun bindUiAutomationDriver(impl: LiveA11yDriver): UiAutomationDriver
}
