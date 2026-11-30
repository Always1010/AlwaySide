package com.alwayside.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.Executor
import kotlin.math.sqrt

internal class ScrollScreenshotViewport(private val bounds: PixelCrop, content: PixelCrop = bounds) {
    // Keep space for newly revealed content within the same long-image limits on large displays.
    private val scale = minOf(
        1.0, ScreenshotLimits.SINGLE_IMAGE_EDGE.toDouble() / bounds.width,
        ScreenshotLimits.MAX_LONG_HEIGHT / (2.0 * bounds.height),
        sqrt(ScreenshotLimits.MAX_LONG_PIXELS / (2.0 * bounds.width * bounds.height)),
    )
    val width = (bounds.width * scale).toInt().coerceAtLeast(2)
    val height = (bounds.height * scale).toInt().coerceAtLeast(2)

    val contentLeft = ((content.x - bounds.x) * scale).toInt().coerceIn(0, width - 2)
    val contentRight = ((content.x + content.width - bounds.x) * scale).toInt().coerceIn(contentLeft + 2, width)
    val fixedTop = ((content.y - bounds.y) * scale).toInt().coerceIn(0, height - 1)
    val fixedBottom = height - ((content.y + content.height - bounds.y) * scale).toInt().coerceIn(fixedTop + 1, height)

    fun extract(source: Bitmap): Bitmap {
        val crop = source.crop(bounds)
        if (crop.width == width && crop.height == height) return crop
        return try { Bitmap.createScaledBitmap(crop, width, height, true) }
        finally { if (crop !== source) crop.recycle() }
    }
}

/** Single-owner capture. UI transitions run on main; bitmap matching and stitching run in order. */
internal class ScrollScreenshotCapture(
    private val main: Handler,
    private val worker: Executor,
    private val source: FrameSource,
    private val viewport: ScrollScreenshotViewport,
    private val capturedAt: Long,
    private val width: Int,
    private val height: Int,
    private val page: ScrollScreenshotGestureService.Page,
    private val targetIsVisible: () -> Boolean,
    private val onPaused: (String) -> Unit,
    private val onFinish: (CapturedFrame?, String?) -> Unit,
) {
    private enum class State { RUNNING, PAUSED, STOPPING, FINISHING, CLOSED }
    private val pacing = ScrollCapturePacing()
    private var state = State.RUNNING
    private var stream: FrameSource.ScrollFrames? = null
    private var stitcher: ScrollScreenshotStitcher? = null // Worker only after start.
    private var recoverOverlap = false
    private var canStepBack = false
    private var turns = 0
    private var sampling = false
    private var tailUnjoined = false

    fun start(first: Bitmap, stopped: Boolean) {
        stitcher = ScrollScreenshotStitcher(first, viewport)
        if (stopped) finish() else connect()
    }

    private fun connect() {
        state = State.RUNNING
        pacing.begin(SystemClock.uptimeMillis(), connecting = true)
        stream = source.openScrollFrames()
        sample()
    }

    fun retry() {
        if (state != State.PAUSED) return
        canStepBack = recoverOverlap
        connect()
    }

    fun stop() {
        if (state == State.PAUSED) { finish(); return }
        if (state != State.RUNNING) return
        main.removeCallbacksAndMessages(this)
        // Take the frame visible at the tap without starting another scroll action.
        state = State.STOPPING
        stream?.freeze()
        if (!sampling) sample()
    }

    fun cancel() {
        if (state == State.CLOSED) return
        state = State.CLOSED
        closeStream()
        worker.execute(::release)
    }

    fun targetLost() = finish("页面已切换，已停止滚动")

    private fun sample() {
        val finalRead = state == State.STOPPING
        if (!targetIsVisible()) { finish("页面已切换，已停止滚动"); return }
        val frames = stream ?: run { finish(); return }
        sampling = true
        fun accept(match: ScrollMatch?, error: String? = null) {
            sampling = false
            if (match != null) tailUnjoined = match == ScrollMatch.UNMATCHED
            if (state == State.STOPPING) {
                if (finalRead) finish(if (error != null || tailUnjoined) "末尾画面未接上，已保留截取的部分" else null)
                else sample()
            } else if (error != null) pause(error, overlap = tailUnjoined)
            else advance(match)
        }
        frames.read { result ->
            val bitmap = result.getOrNull()?.bitmap
            if (stream !== frames) {
                bitmap?.recycle()
                return@read
            }
            if (!targetIsVisible() || (bitmap != null && (bitmap.width != width || bitmap.height != height))) {
                bitmap?.recycle()
                finish("画面已变化，已停止滚动")
                return@read
            }
            if (bitmap == null) {
                accept(null, if (result.isFailure) "未取得新画面" else null)
                return@read
            }
            worker.execute {
                val resultMatch = runCatching {
                    val crop = viewport.extract(bitmap)
                    try { checkNotNull(stitcher).append(crop) }
                    finally { if (crop !== bitmap) crop.recycle() }
                }
                bitmap.recycle()
                main.post {
                    if (stream === frames) accept(resultMatch.getOrNull(), if (resultMatch.isFailure) "暂时无法拼接画面" else null)
                }
            }
        }
    }

    private fun advance(match: ScrollMatch?) {
        if (state != State.RUNNING) return
        val now = SystemClock.uptimeMillis()
        when (pacing.observe(match, now, page.lastScrollAt, page.reportedEnd)) {
            ScrollDecision.SAMPLE -> scheduleSample()
            ScrollDecision.ADVANCE -> {
                canStepBack = false
                if (!targetIsVisible()) { finish("页面已切换，已停止滚动"); return }
                when (page.turn()) {
                    ScrollStep.STARTED -> {
                        turns++
                        pacing.begin(now, connecting = false)
                        scheduleSample()
                    }
                    ScrollStep.END -> finish()
                    ScrollStep.CHANGED -> targetLost()
                    ScrollStep.UNAVAILABLE -> pause("当前页面暂时无法自动滚动")
                }
            }
            ScrollDecision.END -> finish()
            ScrollDecision.LIMIT -> finish("已达到长图长度上限")
            ScrollDecision.NO_FRAME -> pause("未取得新画面")
            ScrollDecision.NO_MOVEMENT -> pause("页面没有继续滚动")
            ScrollDecision.WAIT_FOR_OVERLAP -> {
                // After an explicit retry, recover overlap before allowing another forward step.
                val correction = if (canStepBack && turns > 0) page.turn(forward = false) else null
                canStepBack = false
                when (correction) {
                    ScrollStep.STARTED -> { pacing.begin(now, connecting = true); scheduleSample() }
                    ScrollStep.CHANGED -> targetLost()
                    else -> pause("下一段画面暂时接不上", overlap = true)
                }
            }
        }
    }

    private fun scheduleSample() {
        main.postAtTime(::sample, this, SystemClock.uptimeMillis() + 48)
    }

    private fun pause(reason: String, overlap: Boolean = false) {
        state = State.PAUSED
        recoverOverlap = overlap
        closeStream()
        onPaused(if (pacing.extended) "$reason，已保留截取的部分" else "$reason，仅截到当前一屏")
    }

    private fun closeStream() {
        main.removeCallbacksAndMessages(this)
        sampling = false
        stream?.close()
        stream = null
    }

    private fun finish(notice: String? = null) {
        if (state == State.FINISHING || state == State.CLOSED) return
        state = State.FINISHING
        closeStream()
        worker.execute {
            val result = runCatching {
                val image = checkNotNull(stitcher).stitch()
                CapturedFrame(image, capturedAt, scrolling = true)
            }.getOrNull()
            release()
            main.post {
                if (state == State.CLOSED) result?.bitmap?.recycle()
                else {
                    state = State.CLOSED
                    onFinish(result, if (result == null) "无法生成长图" else notice)
                }
            }
        }
    }

    private fun release() {
        stitcher?.close()
        stitcher = null
    }
}

private class ScrollScreenshotStitcher(first: Bitmap, private val viewport: ScrollScreenshotViewport) : AutoCloseable {
    private var first: Bitmap? = first
    private val strips = mutableListOf<Bitmap>()
    private var previous: ScrollSample? = null
    private val heightLimit = ScreenshotLimits.longHeightFor(first.width)
    private var height = first.height
    private var footer = 0

    fun append(bitmap: Bitmap): ScrollMatch {
        val prior = previous ?: sample(checkNotNull(first)).also { previous = it }
        val next = sample(bitmap)
        val shift = ScrollAlignment.displacement(prior, next, viewport.fixedTop, viewport.fixedBottom) ?: return ScrollMatch.UNMATCHED
        if (shift == 0) return ScrollMatch.STATIONARY
        val rows = minOf(shift, heightLimit - height)
        if (rows <= 0) return ScrollMatch.LIMIT
        val fixed = if (strips.isEmpty()) maxOf(viewport.fixedBottom, ScrollAlignment.fixedFooter(prior, next)) else footer
        if (shift + fixed > bitmap.height) return ScrollMatch.UNMATCHED
        val strip = Bitmap.createBitmap(bitmap, 0, bitmap.height - fixed - shift, bitmap.width, rows)
        strips.add(strip)
        footer = fixed
        height += rows
        previous = next
        return if (height == heightLimit) ScrollMatch.LIMIT else ScrollMatch.ADDED
    }

    fun stitch(): Bitmap {
        val base = checkNotNull(first)
        if (strips.isEmpty()) {
            first = null
            return base
        }
        val width = base.width
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val content = Rect(0, 0, width, base.height - footer)
        canvas.drawBitmap(base, content, content, null)
        var y = content.bottom
        for (strip in strips) {
            val destination = Rect(0, y, width, y + strip.height)
            canvas.drawBitmap(strip, null, destination, null)
            y += strip.height
        }
        if (footer > 0) canvas.drawBitmap(base, Rect(0, content.bottom, width, base.height),
            Rect(0, y, width, y + footer), null)
        return result
    }

    override fun close() {
        first?.recycle()
        first = null
        strips.forEach(Bitmap::recycle)
        strips.clear()
        previous = null
    }

    private fun sample(bitmap: Bitmap): ScrollSample {
        val columns = minOf(80, viewport.contentRight - viewport.contentLeft)
        val thumbnail = Bitmap.createBitmap(columns, bitmap.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(columns * bitmap.height)
        try {
            Canvas(thumbnail).drawBitmap(bitmap, Rect(viewport.contentLeft, 0, viewport.contentRight, bitmap.height),
                Rect(0, 0, columns, bitmap.height), Paint(Paint.FILTER_BITMAP_FLAG))
            thumbnail.getPixels(pixels, 0, columns, 0, 0, columns, bitmap.height)
        } finally { thumbnail.recycle() }
        val luma = ByteArray(pixels.size) { index ->
            val color = pixels[index]
            (((color shr 16 and 255) * 77 + (color shr 8 and 255) * 150 + (color and 255) * 29) shr 8).toByte()
        }
        return ScrollSample(columns, bitmap.height, luma)
    }
}
