package com.alwayside.android

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private const val MIN_CROP_SIDE = 8f

internal data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}
internal data class PixelCrop(val x: Int, val y: Int, val width: Int, val height: Int)
internal data class CropSelection(val pixels: PixelCrop, val endsAtRight: Boolean, val endsAtBottom: Boolean)
internal data class CropButtonPosition(val left: Int, val top: Int)

internal class CropDrag(private val x: Float, private val y: Float, private val touchSlop: Int) {
    var preview: Bounds? = null
        private set

    fun moveTo(endX: Float, endY: Float) {
        preview = if (preview == null) selectionAt(endX, endY) else Bounds(x, y, endX, endY)
    }

    fun selectionAt(endX: Float, endY: Float): Bounds? {
        val width = abs(endX - x)
        val height = abs(endY - y)
        if (width < MIN_CROP_SIDE || height < MIN_CROP_SIDE || maxOf(width, height) <= touchSlop) return null
        return Bounds(x, y, endX, endY)
    }
}

internal object Geometry {
    fun fit(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): Bounds {
        require(imageWidth > 0 && imageHeight > 0 && viewWidth > 0 && viewHeight > 0)
        val scale = min(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
        val w = imageWidth * scale
        val h = imageHeight * scale
        return Bounds((viewWidth-w)/2, (viewHeight-h)/2, (viewWidth+w)/2, (viewHeight+h)/2)
    }
    fun crop(selection: Bounds, display: Bounds, width: Int, height: Int): PixelCrop? {
        if (display.width <= 0 || display.height <= 0 || width <= 0 || height <= 0) return null
        val l = max(min(selection.left, selection.right), display.left)
        val t = max(min(selection.top, selection.bottom), display.top)
        val r = min(max(selection.left, selection.right), display.right)
        val b = min(max(selection.top, selection.bottom), display.bottom)
        if (r-l < MIN_CROP_SIDE || b-t < MIN_CROP_SIDE) return null
        val x = floor((l-display.left) / display.width * width).toInt().coerceIn(0,width-1)
        val y = floor((t-display.top) / display.height * height).toInt().coerceIn(0,height-1)
        val endX = ceil((r-display.left) / display.width * width).toInt().coerceIn(x+1,width)
        val endY = ceil((b-display.top) / display.height * height).toInt().coerceIn(y+1,height)
        return PixelCrop(x,y,endX-x,endY-y)
    }

    fun displayBounds(crop: PixelCrop, display: Bounds, imageWidth: Int, imageHeight: Int): Bounds {
        val scaleX = display.width / imageWidth
        val scaleY = display.height / imageHeight
        return Bounds(
            display.left + crop.x * scaleX, display.top + crop.y * scaleY,
            display.left + (crop.x + crop.width) * scaleX, display.top + (crop.y + crop.height) * scaleY,
        )
    }

    /** Place the full touch target relative to the corner where the drag ended. */
    fun cropButtonPosition(
        selection: Bounds, endsAtRight: Boolean, endsAtBottom: Boolean,
        width: Int, height: Int, buttonSize: Int, gap: Int,
    ): CropButtonPosition? {
        val maxLeft = width - buttonSize
        val maxTop = height - buttonSize
        if (maxLeft < 0 || maxTop < 0) return null
        fun fits(position: CropButtonPosition) = position.left in 0..maxLeft && position.top in 0..maxTop

        val endX = if (endsAtRight) selection.right else selection.left
        val endY = if (endsAtBottom) selection.bottom else selection.top
        val innerLeft = ceil(selection.left + gap).toInt()
        val innerTop = ceil(selection.top + gap).toInt()
        val innerRight = floor(selection.right - gap).toInt() - buttonSize
        val innerBottom = floor(selection.bottom - gap).toInt() - buttonSize
        if (innerRight >= innerLeft && innerBottom >= innerTop &&
            buttonSize.toFloat() * buttonSize <= selection.width * selection.height * 0.15f) {
            val inside = CropButtonPosition(if (endsAtRight) innerRight else innerLeft,
                if (endsAtBottom) innerBottom else innerTop)
            if (fits(inside)) return inside
        }

        val half = buttonSize / 2f
        val alignedLeft = (endX - half).toInt().coerceIn(0, maxLeft)
        val alignedTop = (endY - half).toInt().coerceIn(0, maxTop)
        val above = CropButtonPosition(alignedLeft, floor(selection.top - gap - buttonSize).toInt())
        val below = CropButtonPosition(alignedLeft, ceil(selection.bottom + gap).toInt())
        val leftOf = CropButtonPosition(floor(selection.left - gap - buttonSize).toInt(), alignedTop)
        val rightOf = CropButtonPosition(ceil(selection.right + gap).toInt(), alignedTop)
        return listOf(
            if (endsAtBottom) below else above,
            if (endsAtBottom) above else below,
            if (endsAtRight) rightOf else leftOf,
            if (endsAtRight) leftOf else rightOf,
        ).firstOrNull(::fits) ?: CropButtonPosition(maxLeft, 0)
    }
}
