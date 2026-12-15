package com.backgram.app.transfer

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import com.google.gson.Gson
import com.google.gson.JsonParseException

enum class TransferDirection { UPLOAD, DOWNLOAD }
enum class TransferStatus { PENDING, RUNNING, PAUSED, FAILED, COMPLETED, CANCELLED }
enum class TransferChunkStatus { PENDING, COMPLETED }

data class TransferChunkSession(
    val index: Int,
    val offsetBytes: Long,
    val sizeBytes: Long,
    val sha256: String? = null,
    val status: TransferChunkStatus = TransferChunkStatus.PENDING,
    val telegramMessageId: Long? = null,
    val telegramFileId: String? = null,
) {
    init {
        require(index >= 0)
        require(offsetBytes >= 0L)
        require(sizeBytes >= 0L)
        if (status == TransferChunkStatus.COMPLETED) {
            require(!sha256.isNullOrBlank())
            if (telegramMessageId != null) require(telegramMessageId > 0L)
        }
    }
}

data class TransferSession(
    val id: String,
    val direction: TransferDirection,
    val logicalFileId: String,
    val displayName: String,
    val localPath: String,
    val originalUri: String? = null,
    val destinationUri: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long,
    val fileSha256: String,
    val chunks: List<TransferChunkSession>,
    val status: TransferStatus = TransferStatus.PENDING,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long = createdAtEpochMs,
    val lastError: String? = null,
    val syncRelativePath: String? = null,
    val syncQueueItemId: String? = null,
    val replaceCloudFileId: String? = null,
    val replacementTargetRelativePath: String? = null,
    val replaceLocalVersion: Boolean = false,
    val expectedLocalSha256ForReplacement: String? = null,
) {
    init {
        require(id.isNotBlank() && id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        require(logicalFileId.isNotBlank())
        require(displayName.isNotBlank())
        require(localPath.isNotBlank())
        require(sizeBytes >= 0L)
        require(fileSha256.matches(Regex("[a-fA-F0-9]{64}")))
        if (replaceLocalVersion) {
            require(expectedLocalSha256ForReplacement?.matches(Regex("(?i)[a-f0-9]{64}")) == true) {
                "A local version replacement must retain the analysed original SHA-256."
            }
        }
        require(createdAtEpochMs > 0L && updatedAtEpochMs >= createdAtEpochMs)
        var offset = 0L
        chunks.forEachIndexed { index, chunk ->
            require(chunk.index == index) { "Transfer chunk indices must be contiguous from zero." }
            require(chunk.offsetBytes == offset) { "Transfer chunk offsets must be contiguous." }
            offset = Math.addExact(offset, chunk.sizeBytes)
        }
        require(offset == sizeBytes) { "Transfer chunks must cover the complete file." }
    }

    val completedChunkCount: Int
        get() = chunks.count { it.status == TransferChunkStatus.COMPLETED }

    val isFinished: Boolean
        get() = status == TransferStatus.COMPLETED || status == TransferStatus.CANCELLED
}

/**
 * Crash-safe, app-private transfer journal. Each update is written and fsynced
 * to a sibling temporary file before atomically replacing the prior session.
 */
class TransferSessionStore(private val directory: File) {
    private val gson = Gson()
    private val lock = Any()

    init {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Could not create transfer session directory.")
        }
    }

    fun save(session: TransferSession): TransferSession = synchronized(lock) {
        val now = System.currentTimeMillis().coerceAtLeast(session.updatedAtEpochMs)
        val updated = session.copy(updatedAtEpochMs = now)
        val target = sessionFile(updated.id)
        val pending = File(directory, ".${updated.id}.${UUID.randomUUID()}.pending")
        try {
            FileOutputStream(pending).use { output ->
                output.write(gson.toJson(updated).toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            Files.move(
                pending.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
            updated
        } finally {
            pending.delete()
        }
    }

    fun get(id: String): TransferSession? = synchronized(lock) {
        val file = sessionFile(id)
        if (!file.isFile) return@synchronized null
        try {
            gson.fromJson(file.readText(Charsets.UTF_8), TransferSession::class.java)
        } catch (error: JsonParseException) {
            throw IllegalStateException("Transfer session $id is corrupted.", error)
        }
    }

    fun all(): List<TransferSession> = synchronized(lock) {
        directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { file ->
                try {
                    gson.fromJson(file.readText(Charsets.UTF_8), TransferSession::class.java)
                } catch (error: JsonParseException) {
                    throw IllegalStateException("Transfer session ${file.name} is corrupted.", error)
                }
            }
            .sortedByDescending { it.updatedAtEpochMs }
    }

    fun delete(id: String): Boolean = synchronized(lock) { sessionFile(id).delete() }

    private fun sessionFile(id: String): File {
        require(id.isNotBlank() && id.matches(Regex("[A-Za-z0-9_-]{1,100}"))) {
            "Invalid transfer session id."
        }
        return File(directory, "$id.json")
    }
}
