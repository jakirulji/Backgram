package com.backgram.app.transfer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

data class StagedLocalFile(
    val id: String,
    val originalUri: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val sha256: String,
    val localPath: String,
)

/**
 * Copies a SAF-selected document into app-private staging while hashing it in
 * one bounded-memory pass. The source URI is never modified or deleted.
 */
class LocalFileStager(
    private val resolver: ContentResolver,
    private val stagingDirectory: File,
) {
    fun stage(uri: Uri): StagedLocalFile {
        require(uri.scheme == "content" || uri.scheme == "file") {
            "Unsupported document URI"
        }
        val name = queryDisplayName(uri) ?: "Backgram-file"
        val mimeType = resolver.getType(uri)
        stagingDirectory.mkdirs()
        val id = UUID.randomUUID().toString()
        val pending = File(stagingDirectory, "$id.pending")
        val staged = File(stagingDirectory, "$id.bin")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        try {
            val input = resolver.openInputStream(uri)
                ?: throw IllegalStateException("Android could not open the selected document")
            input.use { source ->
                FileOutputStream(pending).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        totalBytes = Math.addExact(totalBytes, count.toLong())
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!pending.renameTo(staged)) {
                throw IllegalStateException("Could not finalize the staged file")
            }
            return StagedLocalFile(
                id = id,
                originalUri = uri.toString(),
                displayName = name,
                mimeType = mimeType,
                sizeBytes = totalBytes,
                sha256 = digest.digest().toHex(),
                localPath = staged.absolutePath,
            )
        } catch (t: Throwable) {
            pending.delete()
            staged.delete()
            throw t
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) null
            else cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                .takeIf { it >= 0 }
                ?.let(cursor::getString)
        }?.takeIf { it.isNotBlank() }
    }

    private fun ByteArray.toHex(): String =
        joinToString(separator = "") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        const val DEFAULT_BUFFER_SIZE_BYTES = 64 * 1024
    }
}
