package com.backgram.app.transfer

import com.backgram.app.sync.LocalSyncFile
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class SyncUploadQueueStatus { PENDING, RUNNING, FAILED }

data class SyncUploadQueueItem(
    val id: String,
    val localFile: LocalSyncFile,
    val replaceCloudFileId: String? = null,
    val replacementTargetRelativePath: String? = null,
    val stagedFile: StagedLocalFile? = null,
    val status: SyncUploadQueueStatus = SyncUploadQueueStatus.PENDING,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = createdAtEpochMs,
)

/** Atomic app-private queue for local files waiting to enter the resumable Telegram upload pipeline. */
class PersistentSyncUploadQueue(private val file: File) {
    private val lock = Any()
    private val gson = Gson()
    private val listType = object : TypeToken<List<SyncUploadQueueItem>>() {}.type

    init {
        file.parentFile?.let { if (!it.exists() && !it.mkdirs()) error("Could not create sync upload queue directory.") }
        recoverInterrupted()
    }

    fun all(): List<SyncUploadQueueItem> = synchronized(lock) { readLocked() }

    fun enqueue(localFile: LocalSyncFile, replaceCloudFileId: String? = null, replacementTargetRelativePath: String? = null): SyncUploadQueueItem = synchronized(lock) {
        val entries = readLocked()
        val existing = entries.firstOrNull {
            it.localFile.relativePath == localFile.relativePath &&
                it.localFile.sha256.equals(localFile.sha256, true) &&
                it.replaceCloudFileId == replaceCloudFileId &&
                it.replacementTargetRelativePath == replacementTargetRelativePath &&
                it.status != SyncUploadQueueStatus.FAILED
        }
        if (existing != null) return@synchronized existing
        val item = SyncUploadQueueItem(UUID.randomUUID().toString(), localFile, replaceCloudFileId, replacementTargetRelativePath)
        writeLocked(entries + item)
        item
    }

    fun nextPending(): SyncUploadQueueItem? = synchronized(lock) {
        readLocked().firstOrNull { it.status == SyncUploadQueueStatus.PENDING }
    }

    fun markRunning(id: String): SyncUploadQueueItem? = update(id) {
        it.copy(status = SyncUploadQueueStatus.RUNNING, lastError = null)
    }

    fun saveStaged(id: String, stagedFile: StagedLocalFile): SyncUploadQueueItem? = update(id) {
        it.copy(stagedFile = stagedFile, status = SyncUploadQueueStatus.RUNNING, lastError = null)
    }

    fun markFailed(id: String, message: String): SyncUploadQueueItem? = update(id) {
        it.copy(status = SyncUploadQueueStatus.FAILED, lastError = message)
    }

    fun retry(id: String): SyncUploadQueueItem? = update(id) {
        it.copy(status = SyncUploadQueueStatus.PENDING, lastError = null)
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        val entries = readLocked()
        val remaining = entries.filterNot { it.id == id }
        if (remaining.size == entries.size) false else {
            writeLocked(remaining)
            true
        }
    }

    private fun update(id: String, transform: (SyncUploadQueueItem) -> SyncUploadQueueItem): SyncUploadQueueItem? =
        synchronized(lock) {
            val entries = readLocked()
            val index = entries.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized null
            val updated = transform(entries[index]).copy(updatedAtEpochMs = System.currentTimeMillis())
            writeLocked(entries.toMutableList().also { it[index] = updated })
            updated
        }

    private fun recoverInterrupted() = synchronized(lock) {
        val recovered = readLocked().map { item ->
            if (item.status == SyncUploadQueueStatus.RUNNING) item.copy(
                status = SyncUploadQueueStatus.PENDING,
                lastError = "Recovered after app restart; queued upload will resume."
            ) else item
        }
        if (recovered != readLocked()) writeLocked(recovered)
    }

    private fun readLocked(): List<SyncUploadQueueItem> {
        if (!file.isFile) return emptyList()
        return try {
            gson.fromJson<List<SyncUploadQueueItem>>(file.readText(Charsets.UTF_8), listType).orEmpty()
        } catch (error: JsonParseException) {
            throw IllegalStateException("Sync upload queue is corrupted.", error)
        }
    }

    private fun writeLocked(entries: List<SyncUploadQueueItem>) {
        val pending = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.pending")
        try {
            FileOutputStream(pending).use { output ->
                output.write(gson.toJson(entries).toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            Files.move(
                pending.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            pending.delete()
        }
    }
}
