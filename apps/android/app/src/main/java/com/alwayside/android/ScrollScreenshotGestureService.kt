package com.alwayside.android

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import java.util.ArrayDeque

internal enum class ScrollStep { STARTED, END, UNAVAILABLE, CHANGED }

/** Only inspects scroll actions and geometry during a user-initiated capture. */
@Suppress("DEPRECATION") // Node and window pooling is still in use on older supported releases.
class ScrollScreenshotGestureService : AccessibilityService() {
    internal data class AppWindow(val target: ScrollTarget, val bounds: Rect)
    private var active: Page? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = this
    }

    internal fun foregroundWindow(): AppWindow? = applicationWindow { window, root ->
        val owner = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return@applicationWindow null
        AppWindow(ScrollTarget(owner, window.id), Rect().also(window::getBoundsInScreen))
    }

    private fun <T> applicationWindow(read: (AccessibilityWindowInfo, AccessibilityNodeInfo) -> T?): T? {
        val visible = try { windows } catch (_: SecurityException) { return null }
        try {
            val system = visible.firstOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            if (system != null) {
                val root = system.root ?: return null
                try { if (root.packageName?.toString() != packageName) return null }
                finally { root.recycle() }
            }
            val apps = visible.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val selected = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: apps.singleOrNull()
            selected?.root?.let { root ->
                try { if (root.windowId == selected.id && !root.packageName.isNullOrBlank()) return read(selected, root) }
                finally { root.recycle() }
            }
            // Some systems expose the active root before populating the list or its window's root.
            val root = rootInActiveWindow ?: return null
            try {
                val listed = selected ?: visible.firstOrNull { it.id == root.windowId }
                if (listed != null) return if (listed.id == root.windowId &&
                    listed.type == AccessibilityWindowInfo.TYPE_APPLICATION) read(listed, root) else null
                val window = root.window ?: return null
                try {
                    if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION || window.id != root.windowId ||
                        (Build.VERSION.SDK_INT >= 30 && window.displayId != Display.DEFAULT_DISPLAY)) return null
                    return read(window, root)
                } finally { window.recycle() }
            } finally { root.recycle() }
        } catch (_: IllegalStateException) { return null }
        catch (_: SecurityException) { return null }
        finally {
            visible.forEach { it.recycle() }
        }
    }

    internal fun openPage(window: AppWindow, area: Rect, onLost: () -> Unit): Page? {
        if (active != null || connected !== this) return null
        val bounds = Rect(window.bounds)
        if (!bounds.intersect(area)) return null
        return Page(window.target, bounds, onLost).also { active = it }
    }

    internal inner class Page(val target: ScrollTarget, val area: Rect, val onLost: () -> Unit) : AutoCloseable {
        private var node: AccessibilityNodeInfo? = null
        var lastScrollAt = 0L
            private set
        var reportedEnd = false
            private set
        val current: Boolean get() = active === this && connected === this@ScrollScreenshotGestureService
        fun isForeground(): Boolean = current && foregroundWindow()?.target == target

        fun contentBounds(): Rect? = scroller()?.let { Rect().apply(it::getBoundsInScreen) }

        fun turn(forward: Boolean = true): ScrollStep = try { turnPage(forward) }
            catch (_: IllegalStateException) { ScrollStep.UNAVAILABLE }
            catch (_: SecurityException) { ScrollStep.UNAVAILABLE }

        private fun turnPage(forward: Boolean): ScrollStep {
            if (!isForeground()) return ScrollStep.CHANGED
            val page = scroller() ?: return ScrollStep.UNAVAILABLE
            val actions = page.actionList
            val down = if (forward) AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityAction.ACTION_SCROLL_UP
            val fallback = if (forward) AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
            val args = if (Build.VERSION.SDK_INT >= 35) Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT, if (forward) 0.4f else 0.25f)
            } else null
            for (action in listOf(down, fallback)) {
                if (action in actions && page.performAction(action.id, args)) {
                    reportedEnd = false
                    return ScrollStep.STARTED
                }
            }
            if (forward && (reportedEnd || (down !in actions && fallback !in actions && canGoBack(actions))))
                return ScrollStep.END
            node?.recycle()
            node = null
            return ScrollStep.UNAVAILABLE
        }

        private fun scroller(): AccessibilityNodeInfo? {
            if (!current) return null
            node?.let { if (it.refresh() && it.isVisibleToUser) return it else it.recycle() }
            node = applicationWindow { window, root ->
                if (window.id == target.windowId && root.packageName?.toString() == target.owner) largestScroller(root, area)
                else null
            }
            return node
        }

        fun onScroll(event: AccessibilityEvent) {
            // A nested list can report reaching its end while the outer page can still move.
            val source = event.source ?: return
            try {
                if (source == node) {
                    lastScrollAt = SystemClock.uptimeMillis()
                    if (event.maxScrollY > 0) reportedEnd = event.scrollY >= event.maxScrollY
                }
            } finally { source.recycle() }
        }

        override fun close() {
            if (active === this) active = null
            node?.recycle()
            node = null
        }
    }

    private fun largestScroller(root: AccessibilityNodeInfo, area: Rect): AccessibilityNodeInfo? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(AccessibilityNodeInfo.obtain(root))
        val bounds = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        var examined = 0
        try {
            while (pending.isNotEmpty() && examined < 384) {
                val item = pending.removeFirst()
                examined++
                try {
                    item.getBoundsInScreen(bounds)
                    val visible = bounds.intersect(area) && item.isVisibleToUser
                    val actions = item.actionList
                    val vertical = AccessibilityAction.ACTION_SCROLL_DOWN in actions || AccessibilityAction.ACTION_SCROLL_UP in actions
                    val horizontal = AccessibilityAction.ACTION_SCROLL_LEFT in actions || AccessibilityAction.ACTION_SCROLL_RIGHT in actions
                    if (visible && (vertical || (!horizontal &&
                            (AccessibilityAction.ACTION_SCROLL_FORWARD in actions || canGoBack(actions))))) {
                        val size = bounds.width().toLong() * bounds.height()
                        if (size > bestArea) {
                            best?.recycle()
                            best = AccessibilityNodeInfo.obtain(item)
                            bestArea = size
                        }
                        if (vertical && size * 10 >= area.width().toLong() * area.height() * 9) break
                    }
                    val count = minOf(item.childCount, 384 - examined - pending.size)
                    for (index in 0 until count) item.getChild(index)?.let(pending::addLast)
                } finally { item.recycle() }
            }
        } finally { pending.forEach { it.recycle() } }
        return best
    }

    private fun canGoBack(actions: List<AccessibilityAction>) =
        AccessibilityAction.ACTION_SCROLL_UP in actions || AccessibilityAction.ACTION_SCROLL_BACKWARD in actions

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val page = active ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (event.windowId == page.target.windowId) page.onScroll(event)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                    event.windowChanges and (AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
                        AccessibilityEvent.WINDOWS_CHANGE_REMOVED or AccessibilityEvent.WINDOWS_CHANGE_ADDED) == 0) return
                if (foregroundWindow()?.target != page.target) invalidatePage()
            }
        }
    }

    private fun invalidatePage() {
        val page = active ?: return
        page.close()
        page.onLost()
    }

    override fun onInterrupt() = invalidatePage()
    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
    private fun disconnect() {
        if (connected === this) connected = null
        invalidatePage()
    }

    companion object {
        internal var connected: ScrollScreenshotGestureService? = null
            private set
    }
}
