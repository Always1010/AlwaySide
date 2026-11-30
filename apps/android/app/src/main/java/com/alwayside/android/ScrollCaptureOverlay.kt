package com.alwayside.android

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/** Touches stay in this window; the page behind it scrolls through its own accessibility actions. */
internal class ScrollCaptureOverlay(
    service: ScrollScreenshotGestureService,
    private val ui: Context,
    onStop: () -> Unit,
) : AutoCloseable {
    private val manager = service.getSystemService(WindowManager::class.java)
    var stopRequested = false
        private set
    private val surface = object : FrameLayout(service) {
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) performClick()
            return true
        }
    }.apply {
        setOnClickListener { stopRequested = true; onStop() }
        contentDescription = "停止滚动截屏"
    }
    private val panelParams get() = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        .apply { topMargin = ui.dp(12) }

    fun attach() {
        val layout = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        manager.addView(surface, layout)
        val hint = ui.label("轻点页面停止截屏", 14f).apply {
            background = ui.outlinedCard()
            setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6))
        }
        surface.addView(hint, panelParams)
    }

    fun clearNotice() = surface.removeAllViews()

    fun showRecovery(message: String, onRetry: () -> Unit, onPreview: () -> Unit) {
        clearNotice()
        val panel = LinearLayout(ui).apply {
            accessibilityPaneTitle = message
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = ui.outlinedCard()
            setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(4))
            addView(ui.label(message, 14f))
            addView(LinearLayout(ui).apply {
                fun button(text: String, primary: Boolean, action: () -> Unit) = MaterialButton(ui).apply {
                    this.text = text
                    applyActionStyle(primary)
                    setOnClickListener { action() }
                }
                addView(button("查看已截部分", false, onPreview))
                addView(button("重试", true, onRetry))
            })
        }
        surface.addView(panel, panelParams)
    }

    override fun close() {
        if (surface.isAttachedToWindow) runCatching { manager.removeViewImmediate(surface) }
    }
}
