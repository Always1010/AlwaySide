package com.alwayside.android

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

internal data class CapturedFrame(val bitmap: Bitmap, val capturedAt: Long, val scrolling: Boolean = false)

/** One display per consent. An output is attached only during a snapshot or a scrolling capture. */
internal class FrameSource(
    private val projection: MediaProjection,
    width: Int,
    height: Int,
    private val density: Int,
    private val main: Handler,
) {
    private val thread = HandlerThread("screen-frames").apply { start() }
    private val worker = Handler(thread.looper)
    private var display: VirtualDisplay? = null
    private var captureWidth = width
    private var captureHeight = height
    private var scrollFrames: ScrollFrames? = null // Accessed on worker.
    private val closing = AtomicBoolean(false)
    private val session = FrameCaptureSession<CapturedFrame> { it.bitmap.recycle() }

    init {
        try {
            display = checkNotNull(projection.createVirtualDisplay("AlwaySide", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, worker)) { "无法建立屏幕共享" }
        } catch (e: Exception) {
            thread.quitSafely(); throw e
        }
    }

    fun snapshot(afterNanos: Long, callback: (Result<CapturedFrame>) -> Unit) {
        val deliver: (Result<CapturedFrame>) -> Unit = { result -> main.post { callback(result) } }
        if (closing.get()) {
            deliver(Result.failure(IllegalStateException("共享已停止")))
            return
        }
        if (!worker.post {
            if (closing.get()) deliver(Result.failure(IllegalStateException("共享已停止")))
            else session.start(deliver) { id -> openOutput(id, afterNanos) }
        }) deliver(Result.failure(IllegalStateException("共享已停止")))
    }

    private fun openOutput(id: Long, cutoff: Long): AutoCloseable {
        scrollFrames?.releaseOnWorker()
        val currentDisplay = checkNotNull(display) { "共享已停止" }
        currentDisplay.resize(captureWidth, captureHeight, density)
        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
        val timeout = Runnable {
            session.complete(id, Result.failure(IllegalStateException("没有取得新画面，请返回目标页面后重试")))
        }
        val output = AutoCloseable {
            worker.removeCallbacks(timeout)
            // Always close the queue, even if the system has already revoked projection.
            try { currentDisplay.surface = null }
            finally {
                try { reader.setOnImageAvailableListener(null, null) }
                finally { reader.close() }
            }
        }
        try {
            reader.setOnImageAvailableListener({ source -> consume(id, cutoff, source) }, worker)
            // A fresh surface requests composition even for a static screen and has no old pixels.
            currentDisplay.surface = reader.surface
            check(worker.postDelayed(timeout, 3000)) { "共享已停止" }
        } catch (e: Exception) {
            runCatching { output.close() }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
        return output
    }

    private fun consume(id: Long, cutoff: Long, source: ImageReader) {
        // Released readers and cancelled requests can still have callbacks in the queue.
        if (closing.get() || !session.isCurrent(id)) return
        try {
            val image = source.acquireLatestImage() ?: return
            val frame = image.use {
                if (image.timestamp <= cutoff) return
                toFrame(image)
            }
            // Image.use must finish before completion closes its owning ImageReader.
            session.complete(id, Result.success(frame))
        } catch (e: Exception) { session.complete(id, Result.failure(e)) }
    }

    private fun toFrame(image: Image): CapturedFrame {
        val plane = image.planes[0]
        val paddedWidth = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        return try {
            val required=plane.rowStride*image.height
            val buffer=plane.buffer
            if (buffer.remaining()>=required) padded.copyPixelsFromBuffer(buffer)
            else {
                // Some producers omit only the unused padding of the last scanline.
                check(buffer.remaining()>=(image.height-1)*plane.rowStride+image.width*plane.pixelStride)
                val complete=ByteBuffer.allocate(required).put(buffer)
                complete.rewind(); padded.copyPixelsFromBuffer(complete)
            }
            val bitmap = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            if (bitmap !== padded) padded.recycle()
            CapturedFrame(bitmap, System.currentTimeMillis())
        } catch (e: Exception) { padded.recycle(); throw e }
    }

    /** Keep just the latest image while scrolling. Static screens need not produce another frame. */
    internal inner class ScrollFrames {
        private val closed = AtomicBoolean(false)
        @Volatile private var captureUntil = Long.MAX_VALUE
        private var reader: ImageReader? = null
        private var latest: Image? = null
        private var error: Exception? = null

        internal fun connect() {
            if (closed.get() || closing.get()) return
            try {
                session.cancel()
                scrollFrames?.releaseOnWorker()
                scrollFrames = this
                val current = checkNotNull(display) { "共享已停止" }
                current.resize(captureWidth, captureHeight, density)
                val input = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
                reader = input
                input.setOnImageAvailableListener({
                    if (closed.get() || reader !== input) return@setOnImageAvailableListener
                    try {
                        val image = input.acquireLatestImage() ?: return@setOnImageAvailableListener
                        if (image.timestamp > captureUntil) {
                            image.close()
                            return@setOnImageAvailableListener
                        }
                        latest?.close()
                        latest = image
                    } catch (failure: IllegalStateException) { error = failure }
                }, worker)
                current.surface = input.surface
            } catch (failure: Exception) {
                error = failure
                releaseOnWorker()
            }
        }

        fun read(deliver: (Result<CapturedFrame?>) -> Unit) {
            if (!worker.post {
                val result = runCatching {
                    error?.let { throw it }
                    check(!closed.get() && scrollFrames === this) { "滚动取图已停止" }
                    val image = latest
                    latest = null
                    image?.use(::toFrame)
                }
                main.post { deliver(result) }
            }) main.post { deliver(Result.failure(IllegalStateException("共享已停止"))) }
        }

        fun freeze() { captureUntil = System.nanoTime() }

        fun close() {
            if (closed.compareAndSet(false, true)) worker.post(::releaseOnWorker)
        }

        internal fun releaseOnWorker() {
            closed.set(true)
            if (scrollFrames === this) {
                scrollFrames = null
                runCatching { display?.surface = null }
            }
            latest?.close()
            latest = null
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
            reader = null
        }
    }

    fun openScrollFrames(): ScrollFrames = ScrollFrames().also { worker.post(it::connect) }

    fun resize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        worker.post {
            if (closing.get() || (width == captureWidth && height == captureHeight)) return@post
            captureWidth = width; captureHeight = height
            scrollFrames?.releaseOnWorker()
            session.cancel("画面尺寸已变化，请重新取图")
            // Apply the new geometry on the next snapshot, without opening an idle image queue.
        }
    }

    fun cancelSnapshot() {
        if (!closing.get()) worker.post { scrollFrames?.releaseOnWorker(); session.cancel() }
    }

    fun close() {
        if (!closing.compareAndSet(false, true)) return
        worker.post {
            try { scrollFrames?.releaseOnWorker(); session.close() }
            finally {
                try { display?.release() }
                catch (e: RuntimeException) { android.util.Log.w("FrameSource", "Virtual display release failed", e) }
                finally { display = null; thread.quitSafely() }
            }
        }
    }
}
