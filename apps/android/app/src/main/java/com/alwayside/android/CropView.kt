package com.alwayside.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.FrameLayout
import kotlin.math.abs

internal fun Bitmap.crop(bounds: PixelCrop): Bitmap =
    Bitmap.createBitmap(this, bounds.x, bounds.y, bounds.width, bounds.height)

internal class CropView(
    context: Context,
    private val bitmap: Bitmap,
    private val onDrag: (Boolean) -> Unit,
    private val onSelected: (PixelCrop) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var area: Bounds? = null
    private var drag: Bounds? = null
    private var startX = 0f
    private var startY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    var selection: CropSelection? = null
        private set

    init { accessible("拖动框选区域") }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        area = if (w > 0 && h > 0) Geometry.fit(bitmap.width, bitmap.height, w, h) else null
        endDrag()
    }

    private fun selectionOnView(): Bounds? {
        val fit = area ?: return null
        val selected = selection ?: return null
        return Geometry.displayBounds(selected.pixels, fit, bitmap.width, bitmap.height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val fit = area ?: return
        paint.style = Paint.Style.FILL
        paint.color = INK
        canvas.drawBitmap(bitmap, null, RectF(fit.left, fit.top, fit.right, fit.bottom), paint)
        val bounds = drag ?: selectionOnView() ?: return
        val left = minOf(bounds.left, bounds.right)
        val top = minOf(bounds.top, bounds.bottom)
        val right = maxOf(bounds.left, bounds.right)
        val bottom = maxOf(bounds.top, bounds.bottom)
        if (left == right || top == bottom) return
        paint.color = 0x3D18202C
        canvas.drawRect(fit.left, fit.top, fit.right, top, paint)
        canvas.drawRect(fit.left, bottom, fit.right, fit.bottom, paint)
        canvas.drawRect(fit.left, top, left, bottom, paint)
        canvas.drawRect(right, top, fit.right, bottom, paint)
        paint.color = ACCENT
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(2).coerceAtLeast(1).toFloat()
        canvas.drawRect(left, top, right, bottom, paint)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val fit = area ?: return false
        if (event.pointerCount > 1) {
            endDrag()
            return true
        }
        val x = event.x.coerceIn(fit.left,fit.right)
        val y = event.y.coerceIn(fit.top,fit.bottom)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (x != event.x || y != event.y) return false
                startX = x
                startY = y
                drag = Bounds(x, y, x, y)
                parent?.requestDisallowInterceptTouchEvent(true)
                onDrag(true)
            }
            MotionEvent.ACTION_MOVE -> if (drag != null) drag = Bounds(startX, startY, x, y)
            MotionEvent.ACTION_UP -> {
                val bounds = if (drag != null && maxOf(abs(x - startX), abs(y - startY)) > touchSlop)
                    Geometry.crop(Bounds(startX, startY, x, y), fit, bitmap.width, bitmap.height) else null
                if (bounds != null) selection = CropSelection(bounds, x >= startX, y >= startY)
                endDrag()
                if (bounds != null) {
                    performClick()
                    onSelected(bounds)
                }
            }
            MotionEvent.ACTION_CANCEL -> endDrag()
        }
        invalidate(); return true
    }

    private fun endDrag() {
        if (drag == null) return
        drag = null
        onDrag(false)
        invalidate()
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}

internal class CropSelector(
    context: Context,
    private val bitmap: Bitmap,
    private val confirmation: CropConfirmation,
    private val onBack: () -> Unit,
    useSelection: (PixelCrop) -> Unit,
) : FrameLayout(context) {
    private val edgeGap = context.dp(8)
    private val buttonSize = context.dp(48)
    private val actionRowHeight = context.dp(52)
    private val actionRow = FrameLayout(context).apply {
        setBackgroundColor(0xFF24272B.toInt())
        if (confirmation == CropConfirmation.TOP_RIGHT) {
            addView(context.label("框选", 16f).apply {
                setTextColor(0xFFF5F6F7.toInt())
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(16), 0, 0, 0)
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        visibility = GONE
    }
    private lateinit var crop: CropView
    private val confirm = context.iconButton(R.drawable.ic_line_check, "使用选区") {
        crop.selection?.pixels?.let(useSelection)
    }.apply {
        backgroundTintList = buttonColors(0xFF1D4ED8.toInt(), 0xFF414047.toInt())
        iconTint = buttonColors(0xFFFAFAFF.toInt(), 0xFFA1A0A7.toInt())
        strokeColor = buttonColors(0xFF82A3FF.toInt(), 0xFF686571.toInt())
        rippleColor = ColorStateList.valueOf(0x33FAFAFF)
        strokeWidth = context.dp(1).coerceAtLeast(1)
        cornerRadius = context.dp(16)
        insetLeft = context.dp(4)
        insetRight = context.dp(4)
        insetTop = context.dp(9)
        insetBottom = context.dp(9)
        visibility = GONE
    }

    init {
        setBackgroundColor(BACKGROUND)
        setPadding(edgeGap, edgeGap, edgeGap, edgeGap)
        setOnApplyWindowInsetsListener { _, insets ->
            val safe = safeInsets(insets)
            setPadding(safe.left + edgeGap, safe.top + edgeGap, safe.right + edgeGap, safe.bottom + edgeGap)
            insets
        }
        crop = CropView(context, bitmap, onDrag = { dragging ->
            if (!dragging) updateConfirmation()
            else if (confirmation == CropConfirmation.NEAR_RELEASE) confirm.visibility = INVISIBLE
            else confirm.isEnabled = false
        }, onSelected = { bounds ->
            if (confirmation == CropConfirmation.ON_RELEASE) useSelection(bounds)
        })
        addView(crop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (confirmation != CropConfirmation.ON_RELEASE) {
            addView(actionRow, LayoutParams(LayoutParams.MATCH_PARENT, actionRowHeight, Gravity.TOP))
            addView(confirm, LayoutParams(buttonSize, buttonSize))
            updateConfirmation()
            crop.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
                    post { if (isAttachedToWindow) updateConfirmation() }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun safeInsets(insets: WindowInsets): Insets = if (Build.VERSION.SDK_INT >= 30) {
        insets.getInsets(WindowInsets.Type.systemGestures() or WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    } else {
        val cutout = insets.displayCutout
        val cutoutInsets = Insets.of(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0,
            cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
        Insets.max(Insets.max(insets.systemGestureInsets, insets.systemWindowInsets), cutoutInsets)
    }

    private fun updateConfirmation() {
        if (confirmation == CropConfirmation.ON_RELEASE) return
        val selection = crop.selection
        val safeWidth = width - paddingLeft - paddingRight
        val safeHeight = height - paddingTop - paddingBottom
        val nearby = if (confirmation == CropConfirmation.NEAR_RELEASE && selection != null && safeWidth > 0 && safeHeight > 0) {
            // Test against the full canvas even when a fallback row is already showing.
            val display = Geometry.fit(bitmap.width, bitmap.height, safeWidth, safeHeight)
            val box = Geometry.displayBounds(selection.pixels, display, bitmap.width, bitmap.height)
            Geometry.cropButtonPosition(box, selection.endsAtRight, selection.endsAtBottom,
                safeWidth, safeHeight, buttonSize, edgeGap)
        } else null
        val docked = confirmation == CropConfirmation.TOP_RIGHT || (selection != null && nearby == null)
        val top = if (docked) actionRowHeight else 0
        val cropLayout = crop.layoutParams as LayoutParams
        if (cropLayout.topMargin != top) {
            cropLayout.topMargin = top
            crop.layoutParams = cropLayout
        }
        actionRow.visibility = if (docked) VISIBLE else GONE
        confirm.isEnabled = selection != null
        confirm.visibility = if (docked || nearby != null) VISIBLE else GONE
        confirm.layoutParams = LayoutParams(buttonSize, buttonSize,
            Gravity.TOP or (if (nearby == null) Gravity.END else Gravity.LEFT)).apply {
            if (nearby == null) {
                topMargin = (actionRowHeight - buttonSize) / 2
                marginEnd = context.dp(8)
            } else {
                topMargin = nearby.top
                leftMargin = nearby.left
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
        return true
    }

    private fun buttonColors(enabled: Int, disabled: Int) =
        ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(disabled, enabled))
}
