package com.alwayside.android

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Local archive outside Android backup; favorites never participate in automatic retention. */
internal class HistoryStore(private val context: Context) {
    private val runtime = StorageRuntime.get(context)
    private val repository = context.noBackupFilesDir.canonicalFile.let { root ->
        // Looking up an existing repository must not wait behind an unrelated long body write.
        repositories.computeIfAbsent(root.path) {
            val disk = AndroidHistoryFiles(root)
            runtime.schedule()
            Repository(HistoryFiles(CatalogHistoryFiles(disk, runtime.catalog),
                { WireJson.encode(it).toByteArray(Charsets.UTF_8) },
                { WireJson.decode(it.toString(Charsets.UTF_8)) }), HistoryPendingWrites(lock, writer, ConversationUsage::pending))
        }
    }

    private val files get() = repository.files
    fun index(): HistoryState = files.cachedIndex() ?: synchronized(lock) { files.loadIndex() }
    /** Display summaries; use find for the complete body of a single conversation. */
    fun list(): List<StoredConversation> = index().conversations
    fun summary(id: String): StoredConversation? = index().conversations.find { it.id == id }
    fun find(id: String): StoredConversation? = synchronized(lock) { files.find(id) }
    fun latestCompleted(excludedIds: Set<String>): StoredConversation? = synchronized(lock) { files.latestCompleted(excludedIds) }
    fun historyLimit(): Int = index().historyLimit
    fun tags(): List<String> = index().tags

    fun save(value: StoredConversation) = change(value.id) {
        check(!runtime.catalog.isDeleted(value.id)) { "这段会话已删除，请新建会话" }
        HistoryCollection.save(it, value, System.currentTimeMillis(), ConversationUsage.ids())
    }
    fun saveAsync(value: StoredConversation, failed: (Exception) -> Unit) {
        repository.pending.submit(value.id, { save(value) }, failed, value.updatedAt)
    }
    fun awaitQueuedWrites() {
        writer.submit {}.get()
    }
    fun setHistoryLimit(limit: Int) = change {
        require(limit > 0) { "历史数量须大于 0" }
        HistoryCollection.retain(it.copy(historyLimit = limit), protectedIds = ConversationUsage.ids())
    }
    fun setFavorite(id: String, favorite: Boolean) = change {
        HistoryCollection.favorite(it, id, favorite, System.currentTimeMillis(), ConversationUsage.ids())
    }
    fun setTags(id: String, tags: List<String>) = change { HistoryCollection.setTags(it, id, tags) }
    fun rename(id: String, title: String) = change { HistoryCollection.rename(it, id, title.trim()) }
    fun editTags(ids: List<String>, edits: Map<String, Boolean>, collectMissing: Boolean) = change {
        HistoryCollection.editTags(it, ids, edits, collectMissing, System.currentTimeMillis())
    }
    fun createTag(name: String) = change { HistoryCollection.createTag(it, name.trim()) }
    fun renameTag(old: String, new: String) = change { HistoryCollection.renameTag(it, old, new.trim()) }
    fun deleteTag(name: String) = change { HistoryCollection.deleteTag(it, name) }
    fun delete(id: String) = synchronized(lock) {
        check(!ConversationUsage.active(id)) { "会话正在使用，请先结束播放或处理后重试" }
        change { it.copy(conversations = it.conversations.filterNot { value -> value.id == id }) }
        repository.pending.invalidate(id)
    }
    fun clear() = synchronized(lock) {
        check(ConversationUsage.ids().isEmpty()) { "有会话正在使用，请先结束播放或处理" }
        files.clear { repository.pending.invalidateAll(); runtime.schedule() }
    }
    fun trim() = change { HistoryCollection.retain(it, protectedIds = ConversationUsage.ids()) }

    private fun change(bodyId: String? = null, transform: (HistoryState) -> HistoryState) = synchronized(lock) {
        var attempts = 0
        var committed: Pair<HistoryState, HistoryState>? = null
        while (committed == null) {
            try { committed = files.change(bodyId, transform) }
            catch (error: ConversationUsage.Changed) { if (++attempts >= 3) throw error }
        }
        val (old, next) = committed
        val remaining = next.conversations.map { it.id }.toSet()
        old.conversations.filterNot { it.id in remaining }.forEach {
            repository.pending.invalidate(it.id)
        }
        runtime.schedule()
    }

    private companion object {
        val lock = Any()
        val writer = Executors.newSingleThreadExecutor()
        data class Repository(val files: HistoryFiles, val pending: HistoryPendingWrites)
        val repositories = ConcurrentHashMap<String, Repository>()
    }
}

private class CatalogHistoryFiles(private val disk: HistoryFileAccess, private val catalog: StorageCatalog) : HistoryFileAccess {
    override fun read(name: String, maxBytes: Int?): ByteArray? {
        if (name != HistoryFiles.MANIFEST) return disk.read(name, maxBytes)
        if (!catalog.initialized()) {
            // Keep construction read-only and allow explicit recovery of an unreadable legacy index.
            HistoryFiles(disk, { WireJson.encode(it).toByteArray(Charsets.UTF_8) },
                { WireJson.decode(it.toString(Charsets.UTF_8)) }).loadIndex()
            catalog.commit(checkNotNull(disk.read(HistoryFiles.MANIFEST)))
        }
        return catalog.manifest()
    }
    override fun write(name: String, bytes: ByteArray) {
        if (name == HistoryFiles.MANIFEST) catalog.commit(bytes) else disk.write(name, bytes)
    }
    override fun delete(name: String) = disk.delete(name)
    override fun records() = disk.records()
}

private class AndroidHistoryFiles(private val root: File) : HistoryFileAccess {
    private val directory = File(root, "conversations_v2")
    private fun target(name: String): AtomicFile {
        require(name == HistoryFiles.LEGACY || name == HistoryFiles.MANIFEST || HistoryFiles.RECORD_NAME.matches(name))
        return AtomicFile(if (name == HistoryFiles.LEGACY) File(root, "conversations.json") else File(directory, name))
    }

    override fun read(name: String, maxBytes: Int?): ByteArray? {
        val file = target(name)
        val input = try { file.openRead() } catch (error: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw error
            return null
        }
        return input.use {
            check(maxBytes == null || it.channel.size() <= maxBytes) { "历史文件超过大小上限" }
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                check(maxBytes == null || result.size().toLong() + count <= maxBytes) { "历史文件超过大小上限" }
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        }
    }

    override fun write(name: String, bytes: ByteArray) {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建历史目录" }
        val file = target(name)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
    }

    override fun delete(name: String) {
        val file = target(name)
        file.delete()
        check(!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()
            && !File(file.baseFile.path + ".new").exists()) { "历史文件删除失败" }
    }

    override fun records(): List<String> {
        if (!directory.exists()) return emptyList()
        return (directory.list() ?: error("无法读取历史目录"))
            .map { it.removeSuffix(".bak").removeSuffix(".new") }.distinct()
    }
}
