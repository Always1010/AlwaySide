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

internal fun Bitmap.crop(bounds: PixelCrop): Bitmap =
    Bitmap.createBitmap(this, bounds.x, bounds.y, bounds.width, bounds.height)

internal class CropView(
    context: Context,
    private val bitmap: Bitmap,
    private val onDrag: (Boolean) -> Unit,
    private val onSelected: (PixelCrop) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val imageRect = RectF()
    private var area: Bounds? = null
    private var drag: CropDrag? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    var selection: CropSelection? = null
        private set

    init { accessible("拖动框选区域") }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        area = if (w > 0 && h > 0) Geometry.fit(bitmap.width, bitmap.height, w, h) else null
        area?.let { imageRect.set(it.left, it.top, it.right, it.bottom) }
        endDrag()
    }

    fun selectionOnView(): Bounds? {
        val fit = area ?: return null
        val selected = selection ?: return null
        return Geometry.displayBounds(selected.pixels, fit, bitmap.width, bitmap.height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val fit = area ?: return
        paint.style = Paint.Style.FILL
        paint.color = INK
        canvas.drawBitmap(bitmap, null, imageRect, paint)
        paint.color = 0x3318202C
        val bounds = drag?.preview ?: selectionOnView()
        if (bounds == null || bounds.width == 0f || bounds.height == 0f) {
            canvas.drawRect(imageRect, paint)
            return
        }
        val left = minOf(bounds.left, bounds.right)
        val top = minOf(bounds.top, bounds.bottom)
        val right = maxOf(bounds.left, bounds.right)
        val bottom = maxOf(bounds.top, bounds.bottom)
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
                drag = CropDrag(x, y, touchSlop)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> drag?.let {
                val hadPreview = it.preview != null
                it.moveTo(x, y)
                if (!hadPreview && it.preview != null) onDrag(true)
            }
            MotionEvent.ACTION_UP -> {
                val released = drag?.selectionAt(x, y)
                val bounds = released?.let { Geometry.crop(it, fit, bitmap.width, bitmap.height) }
                if (released != null && bounds != null) {
                    selection = CropSelection(bounds, released.right >= released.left, released.bottom >= released.top)
                }
                endDrag(selectionChanged = bounds != null)
                if (bounds != null) {
                    performClick()
                    onSelected(bounds)
                }
            }
            MotionEvent.ACTION_CANCEL -> endDrag()
        }
        invalidate()
        return true
    }

    private fun endDrag(selectionChanged: Boolean = false) {
        val hadPreview = drag?.preview != null
        drag = null
        if (hadPreview || selectionChanged) {
            onDrag(false)
            invalidate()
        }
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}

internal class CropSelector(
    context: Context,
    private val bitmap: Bitmap,
    private val confirmation: CropConfirmation,
    private val onBack: () -> Unit,
    private var onFirstDraw: (() -> Unit)? = null,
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
        visibility = if (confirmation == CropConfirmation.TOP_RIGHT) VISIBLE else GONE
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
        isEnabled = false
        visibility = INVISIBLE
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
        addView(crop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            if (confirmation == CropConfirmation.TOP_RIGHT) topMargin = actionRowHeight
        })
        if (confirmation == CropConfirmation.TOP_RIGHT)
            addView(actionRow, LayoutParams(LayoutParams.MATCH_PARENT, actionRowHeight, Gravity.TOP))
        if (confirmation != CropConfirmation.ON_RELEASE) {
            addView(confirm, LayoutParams(buttonSize, buttonSize, Gravity.TOP or Gravity.LEFT))
            crop.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateConfirmation() }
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
        val selection = crop.selection
        val position = when (confirmation) {
            CropConfirmation.ON_RELEASE -> return
            CropConfirmation.TOP_RIGHT -> CropButtonPosition(
                (crop.width - buttonSize).coerceAtLeast(0), (actionRowHeight - buttonSize) / 2)
            CropConfirmation.NEAR_RELEASE -> if (selection != null) crop.selectionOnView()?.let { box ->
                Geometry.cropButtonPosition(box, selection.endsAtRight, selection.endsAtBottom,
                    crop.width, crop.height, buttonSize, edgeGap)
            } else null
        }
        confirm.isEnabled = selection != null
        confirm.visibility = if (position != null) VISIBLE else INVISIBLE
        if (position != null) {
            confirm.translationX = position.left.toFloat()
            confirm.translationY = position.top.toFloat()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val callback = onFirstDraw ?: return
        onFirstDraw = null
        callback()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
        return true
    }

    private fun buttonColors(enabled: Int, disabled: Int) =
        ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(disabled, enabled))
}
