package com.alwayside.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Optional media archive, isolated from credentials, JSON and Android backup. */
internal class ConversationMediaStore(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "conversation_images")
    private val audio = ConversationAudioArchive(File(context.noBackupFilesDir, "conversation_audio"))

    fun saveAudio(id: String, input: java.io.InputStream, length: Long) {
        audio.save(id, input, length)
        audio.load(id)?.let { StorageRuntime.get(context).published(it, "audio", id) }
    }
    fun loadAudio(id: String): File? = audio.load(id)
    fun deleteAudio(id: String) {
        SubtitleController.deleteConversation(context, id)
        ChatAudioPlayback.stopConversation(id)
        audio.delete(id)
    }
    fun deleteAudioFile(id: String) = audio.delete(id)
    fun delete(id: String) { deleteImage(id); deleteAudio(id) }

    fun archiveSubmittedImages(
        id: String, original: Bitmap, current: Bitmap, worker: Executor = imageWorker,
        scrolling: Boolean = false, onFailure: (Exception) -> Unit,
    ) {
        val preferences = InteractionPreferences(context)
        if (!preferences.load().saveHistoryImages) return
        val usage = Any()
        ConversationUsage.update(usage, id)
        try {
            worker.execute {
                try {
                    val history = HistoryStore(context)
                    // The first request queues the history record before the image can be saved.
                    history.awaitQueuedWrites()
                    if (preferences.load().saveHistoryImages && history.summary(id) != null) {
                        saveImages(id, original, current, scrolling)
                        if (!preferences.load().saveHistoryImages || history.summary(id) == null) deleteImage(id)
                    }
                } catch (error: Exception) {
                    onFailure(error)
                } finally {
                    ConversationUsage.update(usage, null)
                }
            }
        } catch (error: Exception) {
            ConversationUsage.update(usage, null)
            onFailure(error)
        }
    }

    fun saveImages(id: String, original: Bitmap, current: Bitmap, scrolling: Boolean = false) = synchronized(lock) {
        val first = imageFile(id, original = true)
        val originalExists = try { AtomicFile(first).openRead().use { true } }
            catch (_: java.io.FileNotFoundException) { false }
        if (!originalExists) writeImage(first, original, scrolling)
        val latest = imageFile(id)
        if (current !== original) writeImage(latest, current, scrolling)
        else AtomicFile(latest).delete()
        listOf(first, latest).filter(File::isFile).forEach { StorageRuntime.get(context).published(it, "images", id) }
    }

    private fun writeImage(file: File, bitmap: Bitmap, scrolling: Boolean) {
        require(!bitmap.isRecycled) { "图片已失效，请重新截图" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建图片目录" }
        val edge = ScreenshotLimits.SINGLE_IMAGE_EDGE
        val longImage = scrolling && bitmap.height > edge
        if (longImage) require(bitmap.width <= edge && bitmap.height <= ScreenshotLimits.longHeightFor(bitmap.width)) {
            "长图过大，无法长期保存"
        }
        val ratio = if (longImage) 1.0 else minOf(1.0, edge.toDouble() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (ratio < 1) Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true) else bitmap
        val bytes = try { ByteArrayOutputStream().use { output ->
            check(scaled.compress(Bitmap.CompressFormat.JPEG, 90, output)) { "无法保存图片" }
            output.toByteArray()
        } } finally { if (scaled !== bitmap) scaled.recycle() }
        check(bytes.size <= if (longImage) MAX_LONG_IMAGE_BYTES else MAX_IMAGE_BYTES) { "图片过大，无法长期保存" }
        val target = AtomicFile(file)
        val output = target.startWrite()
        try { output.write(bytes); target.finishWrite(output) }
        catch (error: Exception) { target.failWrite(output); throw error }
    }

    fun loadImages(id: String): Pair<Bitmap?, Bitmap?> = synchronized(lock) {
        val original = readImage(imageFile(id, original = true))
        val current = readImage(imageFile(id)) ?: original
        (original ?: current) to current
    }

    private fun readImage(target: File): Bitmap? {
        val atomic = AtomicFile(target)
        val input = try { atomic.openRead() } catch (_: java.io.FileNotFoundException) { return null }
        return input.use {
            // openRead restores an interrupted write before size checks or decoding (including API 29 .bak files).
            val length = it.channel.size()
            if (length !in 1..MAX_LONG_IMAGE_BYTES) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(it.fd, null, bounds)
            val edge = ScreenshotLimits.SINGLE_IMAGE_EDGE
            if (bounds.outWidth !in 1..edge || bounds.outHeight <= 0) return null
            if (bounds.outHeight > edge) {
                if (bounds.outHeight > ScreenshotLimits.longHeightFor(bounds.outWidth)) return null
            } else if (length > MAX_IMAGE_BYTES) return null
            it.channel.position(0)
            BitmapFactory.decodeFileDescriptor(it.fd)
        }
    }

    fun deleteImage(id: String) = synchronized(lock) {
        listOf(imageFile(id), imageFile(id, original = true)).forEach { file ->
            AtomicFile(file).delete()
            check(listOf(file, File(file.path + ".bak"), File(file.path + ".new")).none(File::exists)) { "图片删除失败" }
        }
    }

    fun clear() = synchronized(lock) {
        SubtitleController.clear(context)
        ChatAudioPlayback.stopConversation()
        directory.listFiles()?.forEach { check(it.delete()) { "图片删除失败" } }
        audio.clear()
    }

    private fun imageFile(id: String, original: Boolean = false): File {
        require(id.isNotBlank() && id.length <= 128) { "Invalid conversation ID" }
        val name = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(directory, if (original) "$name-original.jpg" else "$name.jpg")
    }

    private companion object {
        val lock = Any()
        val imageWorker = Executors.newSingleThreadExecutor()
        const val MAX_IMAGE_BYTES = 4L * 1024 * 1024
        const val MAX_LONG_IMAGE_BYTES = 8L * 1024 * 1024
    }
}
