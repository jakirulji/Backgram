package com.backgram.app.manifest

/** Versioned, self-contained catalogue snapshot stored in the Backgram cloud container. */
data class CloudManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revision: Long,
    val parentRevision: Long?,
    val createdAtEpochMillis: Long,
    val folders: List<CloudFolder>,
    val files: List<CloudFile>,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class CloudFolder(
    val id: String,
    val parentFolderId: String?,
    val name: String,
    val createdAtEpochMillis: Long,
    val modifiedAtEpochMillis: Long,
)

data class CloudFile(
    val id: String,
    val parentFolderId: String?,
    val name: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val sha256: String,
    val modifiedAtEpochMillis: Long,
    val chunks: List<CloudChunk>,
)

/** One uploaded Telegram message containing a byte range of a logical file. */
data class CloudChunk(
    val index: Int,
    val offsetBytes: Long,
    val sizeBytes: Long,
    val sha256: String,
    val telegramMessageId: Long,
    val telegramFileId: String,
)
