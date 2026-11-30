package com.alwayside.android

import kotlin.math.abs

/** Grayscale crop sampled at fewer columns, with vertical coordinates in source pixels. */
internal class ScrollSample(val columns: Int, val height: Int, val values: ByteArray) {
    init { require(columns >= 2 && height >= 2 && values.size == columns * height) }

    val detail = BooleanArray(values.size) { index ->
        val value = pixel(index)
        val neighbor = if (index % columns == columns - 1) index - 1 else index + 1
        val adjacentRow = if (index >= columns) index - columns else index + columns
        abs(value - pixel(neighbor)) >= 14 || abs(value - pixel(adjacentRow)) >= 14
    }

    fun pixel(index: Int): Int = values[index].toInt() and 255
}

internal object ScrollAlignment {
    /** Zero means the content is stationary. A null result is an unreliable overlap. */
    fun displacement(previous: ScrollSample, next: ScrollSample, topInset: Int = 0, bottomInset: Int = 0): Int? {
        require(previous.columns == next.columns && previous.height == next.height)
        val height = previous.height
        if (previous.values.contentEquals(next.values)) return 0
        val top = maxOf(height / 60, topInset, fixedEdge(previous, next, fromBottom = false))
        val bottom = maxOf(height / 60, bottomInset, fixedFooter(previous, next))
        if (score(previous, next, 0, top, bottom, STATIONARY_ERROR) <= STATIONARY_ERROR) return 0

        val maxShift = height - top - bottom - maxOf(12, (height - top - bottom) / 16)
        if (maxShift < 1) return null
        val scores = DoubleArray(maxShift + 1) { shift ->
            if (shift == 0) Double.POSITIVE_INFINITY else score(previous, next, shift, top, bottom)
        }
        var best = 1
        for (shift in 2..maxShift) if (scores[shift] < scores[best]) best = shift
        if (scores[best] > MAX_ERROR) return null
        val tolerance = maxOf(3, height / 150)
        val ambiguous = (1..maxShift).any { shift ->
            abs(shift - best) > tolerance && scores[shift] <= scores[best] + MIN_ADVANTAGE
        }
        return if (ambiguous) null else best
    }

    /** A repeated bottom bar is kept once at the end of the stitched image. */
    fun fixedFooter(previous: ScrollSample, next: ScrollSample): Int = fixedEdge(previous, next, fromBottom = true)

    private fun fixedEdge(previous: ScrollSample, next: ScrollSample, fromBottom: Boolean): Int {
        var rows = 0
        var detailedRows = 0
        for (offset in 0 until next.height / 5) {
            val row = if (fromBottom) next.height - 1 - offset else offset
            val start = row * next.columns
            var error = 0
            var details = 0
            for (index in start until start + next.columns) {
                error += abs(previous.pixel(index) - next.pixel(index))
                if (previous.detail[index] && next.detail[index]) details++
            }
            if (error > next.columns * 2) break
            if (details >= 2) detailedRows++
            rows++
        }
        return if (detailedRows >= 4) rows else 0
    }

    private fun score(previous: ScrollSample, next: ScrollSample, shift: Int, top: Int, bottom: Int,
        cutoff: Double = MAX_ERROR + MIN_ADVANTAGE): Double {
        val end = next.height - shift - bottom
        val stride = maxOf(1, (end - top) / 48)
        var error = 0L
        var detail = 0
        var remaining = ((end - top + stride - 1) / stride) * next.columns
        for (row in top until end step stride) {
            var index = row * next.columns
            var shifted = index + shift * next.columns
            repeat(next.columns) {
                if (previous.detail[shifted] || next.detail[index]) {
                    error += abs(previous.pixel(shifted) - next.pixel(index))
                    detail++
                }
                index++
                shifted++
            }
            remaining -= next.columns
            // Even a perfect match at every remaining pixel could not make this candidate usable.
            if (error > cutoff * (detail + remaining)) return Double.POSITIVE_INFINITY
        }
        return if (detail >= 24) error.toDouble() / detail else Double.POSITIVE_INFINITY
    }

    private const val STATIONARY_ERROR = 2.0
    private const val MAX_ERROR = 21.0
    private const val MIN_ADVANTAGE = 4.0
}
