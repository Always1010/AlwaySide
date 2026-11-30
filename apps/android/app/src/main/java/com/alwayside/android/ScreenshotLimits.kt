package com.alwayside.android

internal object ScreenshotLimits {
    const val SINGLE_IMAGE_EDGE = 2400
    const val MAX_LONG_HEIGHT = 8192
    const val MAX_LONG_PIXELS = 10_000_000

    fun longHeightFor(width: Int): Int = minOf(MAX_LONG_HEIGHT, MAX_LONG_PIXELS / width)
}
