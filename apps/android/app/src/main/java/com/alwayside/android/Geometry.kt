package com.alwayside.android

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}
internal data class PixelCrop(val x: Int, val y: Int, val width: Int, val height: Int)
internal data class CropSelection(val pixels: PixelCrop, val endsAtRight: Boolean, val endsAtBottom: Boolean)
internal data class CropButtonPosition(val left: Int, val top: Int)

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
        if (r-l < 8 || b-t < 8) return null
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

    /** Position the full touch target outside the crop. A null result calls for an action row. */
    fun cropButtonPosition(
        selection: Bounds, endsAtRight: Boolean, endsAtBottom: Boolean,
        width: Int, height: Int, buttonSize: Int, gap: Int,
    ): CropButtonPosition? {
        val maxLeft = width - buttonSize - gap
        val maxTop = height - buttonSize - gap
        if (maxLeft < gap || maxTop < gap) return null
        val endX = if (endsAtRight) selection.right else selection.left
        val endY = if (endsAtBottom) selection.bottom else selection.top
        val half = buttonSize / 2f
        val alignedLeft = (endX - half).toInt().coerceIn(gap, maxLeft)
        val alignedTop = (endY - half).toInt().coerceIn(gap, maxTop)
        return listOf(
            CropButtonPosition(alignedLeft, ceil(selection.bottom + gap).toInt()),
            CropButtonPosition(ceil(selection.right + gap).toInt(), alignedTop),
            CropButtonPosition(alignedLeft, floor(selection.top - buttonSize - gap).toInt()),
            CropButtonPosition(floor(selection.left - buttonSize - gap).toInt(), alignedTop),
        ).filter { it.left in gap..maxLeft && it.top in gap..maxTop }.minByOrNull {
            val dx = it.left + half - endX
            val dy = it.top + half - endY
            dx * dx + dy * dy
        }
    }
}
