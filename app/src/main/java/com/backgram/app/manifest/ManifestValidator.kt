package com.backgram.app.manifest

data class ManifestValidationResult(val errors: List<String>) {
    val isValid: Boolean get() = errors.isEmpty()

    fun requireValid() {
        require(isValid) { errors.joinToString(separator = "; ") }
    }
}

/** Structural and integrity-metadata validation; does not contact Telegram or download file bytes. */
object ManifestValidator {
    private val sha256Pattern = Regex("^[a-fA-F0-9]{64}$")
    private const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    fun validate(manifest: CloudManifest): ManifestValidationResult {
        val errors = mutableListOf<String>()
        if (manifest.schemaVersion != CloudManifest.CURRENT_SCHEMA_VERSION) {
            errors += "Unsupported schema version: ${manifest.schemaVersion}"
        }
        if (manifest.revision <= 0L) errors += "Revision must be positive"
        if (manifest.parentRevision != null &&
            (manifest.parentRevision <= 0L || manifest.parentRevision >= manifest.revision)
        ) {
            errors += "Parent revision must be positive and older than the current revision"
        }
        if (manifest.createdAtEpochMillis < 0L) errors += "Manifest timestamp cannot be negative"

        val allIds = mutableSetOf<String>()
        manifest.folders.forEach { folder ->
            validateId(folder.id, "folder", errors)
            if (!allIds.add(folder.id)) errors += "Duplicate record ID: ${folder.id}"
            validateName(folder.name, "folder ${folder.id}", errors)
            if (folder.createdAtEpochMillis < 0L || folder.modifiedAtEpochMillis < folder.createdAtEpochMillis) {
                errors += "Invalid timestamps for folder ${folder.id}"
            }
        }
        manifest.files.forEach { file ->
            validateId(file.id, "file", errors)
            if (!allIds.add(file.id)) errors += "Duplicate record ID: ${file.id}"
            validateName(file.name, "file ${file.id}", errors)
            if (file.sizeBytes < 0L) errors += "Negative file size: ${file.id}"
            if (file.modifiedAtEpochMillis < 0L) errors += "Negative modification time: ${file.id}"
            if (!sha256Pattern.matches(file.sha256)) errors += "Invalid whole-file SHA-256: ${file.id}"
            validateChunks(file, errors)
        }

        val folderIds = manifest.folders.mapTo(mutableSetOf()) { it.id }
        manifest.folders.forEach { folder ->
            folder.parentFolderId?.let { parent ->
                if (parent !in folderIds) errors += "Missing parent folder $parent for folder ${folder.id}"
            }
        }
        manifest.files.forEach { file ->
            file.parentFolderId?.let { parent ->
                if (parent !in folderIds) errors += "Missing parent folder $parent for file ${file.id}"
            }
        }
        validateFolderCycles(manifest.folders, errors)

        return ManifestValidationResult(errors.distinct())
    }

    private fun validateId(id: String, kind: String, errors: MutableList<String>) {
        if (id.isBlank()) errors += "$kind ID cannot be blank"
    }

    private fun validateName(name: String, record: String, errors: MutableList<String>) {
        if (name.isBlank() || name == "." || name == ".." || name.contains("/") || name.contains("\\")) {
            errors += "Invalid name for $record"
        }
    }

    private fun validateChunks(file: CloudFile, errors: MutableList<String>) {
        if (file.sizeBytes == 0L) {
            if (file.chunks.isNotEmpty()) errors += "Empty file ${file.id} cannot contain chunks"
            if (file.sha256.equals(EMPTY_SHA256, ignoreCase = true).not() && sha256Pattern.matches(file.sha256)) {
                errors += "Empty file ${file.id} has an incorrect SHA-256"
            }
            return
        }
        if (file.chunks.isEmpty()) {
            errors += "Non-empty file ${file.id} has no chunks"
            return
        }

        var expectedOffset = 0L
        val messageIds = mutableSetOf<Long>()
        file.chunks.forEachIndexed { expectedIndex, chunk ->
            if (chunk.index != expectedIndex) errors += "Non-contiguous chunk index in file ${file.id}"
            if (chunk.offsetBytes != expectedOffset) errors += "Non-contiguous chunk offset in file ${file.id}"
            if (chunk.sizeBytes <= 0L) errors += "Invalid chunk size in file ${file.id}"
            if (!sha256Pattern.matches(chunk.sha256)) errors += "Invalid chunk SHA-256 in file ${file.id}"
            if (chunk.telegramMessageId <= 0L) errors += "Invalid Telegram message ID in file ${file.id}"
            if (chunk.telegramFileId.isBlank()) errors += "Missing Telegram file ID in file ${file.id}"
            if (!messageIds.add(chunk.telegramMessageId)) errors += "Duplicate Telegram message ID in file ${file.id}"
            if (chunk.sizeBytes > 0L) {
                try {
                    expectedOffset = Math.addExact(expectedOffset, chunk.sizeBytes)
                } catch (_: ArithmeticException) {
                    errors += "Chunk size overflow in file ${file.id}"
                    return@forEachIndexed
                }
            }
        }
        if (expectedOffset != file.sizeBytes) errors += "Chunk sizes do not match file size for ${file.id}"
    }

    private fun validateFolderCycles(folders: List<CloudFolder>, errors: MutableList<String>) {
        val parents = folders.associate { it.id to it.parentFolderId }
        val completed = mutableSetOf<String>()
        for (folder in folders) {
            val path = mutableSetOf<String>()
            var current: String? = folder.id
            while (current != null && current !in completed && current in parents) {
                if (!path.add(current)) {
                    errors += "Folder hierarchy contains a cycle at $current"
                    break
                }
                current = parents[current]
            }
            completed += path
        }
    }
}
