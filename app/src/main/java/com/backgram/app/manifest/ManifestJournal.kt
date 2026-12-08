package com.backgram.app.manifest

enum class JournalOperationType {
    UPSERT_FOLDER, DELETE_FOLDER, UPSERT_FILE, DELETE_FILE
}

/** One immutable catalogue change. revision must be baseRevision + 1. */
data class ManifestJournalEntry(
    val entryId: String,
    val baseRevision: Long,
    val revision: Long,
    val createdAtEpochMillis: Long,
    val operation: JournalOperationType,
    val targetId: String,
    val folder: CloudFolder? = null,
    val file: CloudFile? = null,
)

data class JournalReplayResult(
    val manifest: CloudManifest,
    val appliedEntryIds: List<String>,
    val skippedEntryIds: List<String>,
)

class JournalReplayException(message: String) : IllegalStateException(message)

/** Applies a contiguous revision chain to a snapshot without mutating the input. */
object ManifestJournalReplayer {
    fun replay(snapshot: CloudManifest, entries: List<ManifestJournalEntry>): JournalReplayResult {
        ManifestValidator.validate(snapshot).requireValid()
        val seenIds = mutableMapOf<String, ManifestJournalEntry>()
        entries.forEach { entry ->
            val previous = seenIds.putIfAbsent(entry.entryId, entry)
            if (previous != null && previous != entry) {
                throw JournalReplayException("Journal entry ID ${entry.entryId} has conflicting payloads")
            }
        }
        val unique = entries.distinctBy { it.entryId }
        val revisionGroups = unique.groupBy { it.revision }
        revisionGroups.forEach { (revision, group) ->
            if (group.map { it.entryId }.distinct().size > 1) {
                throw JournalReplayException("Multiple journal entries claim revision $revision")
            }
        }
        val ordered = unique.sortedWith(compareBy<ManifestJournalEntry> { it.revision }.thenBy { it.entryId })
        var current = snapshot
        val applied = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (entry in ordered) {
            validateEntryShape(entry)
            if (entry.revision <= current.revision) {
                skipped += entry.entryId
                continue
            }
            if (entry.baseRevision != current.revision || entry.revision != current.revision + 1L) {
                throw JournalReplayException(
                    "Revision gap/conflict at entry ${entry.entryId}: expected base ${current.revision} and next revision ${current.revision + 1L}"
                )
            }
            current = applyOne(current, entry)
            val validation = ManifestValidator.validate(current)
            if (!validation.isValid) {
                throw JournalReplayException("Entry ${entry.entryId} creates an invalid manifest: ${validation.errors.joinToString()}")
            }
            applied += entry.entryId
        }
        return JournalReplayResult(current, applied, skipped)
    }

    internal fun validateEntryShape(entry: ManifestJournalEntry) {
        if (entry.entryId.isBlank()) throw JournalReplayException("Journal entry ID cannot be blank")
        if (entry.targetId.isBlank()) throw JournalReplayException("Journal target ID cannot be blank")
        if (entry.baseRevision <= 0L || entry.baseRevision == Long.MAX_VALUE || entry.revision <= 0L || entry.revision != entry.baseRevision + 1L) {
            throw JournalReplayException("Invalid revision pair in journal entry ${entry.entryId}")
        }
        if (entry.createdAtEpochMillis < 0L) throw JournalReplayException("Negative journal timestamp")
        when (entry.operation) {
            JournalOperationType.UPSERT_FOLDER -> {
                if (entry.folder == null || entry.file != null || entry.folder.id != entry.targetId) throw JournalReplayException("UPSERT_FOLDER requires matching folder payload only")
            }
            JournalOperationType.UPSERT_FILE -> {
                if (entry.file == null || entry.folder != null || entry.file.id != entry.targetId) throw JournalReplayException("UPSERT_FILE requires matching file payload only")
            }
            JournalOperationType.DELETE_FOLDER, JournalOperationType.DELETE_FILE -> {
                if (entry.folder != null || entry.file != null) throw JournalReplayException("Delete operation cannot contain an upsert payload")
            }
        }
    }

    private fun applyOne(manifest: CloudManifest, entry: ManifestJournalEntry): CloudManifest {
        val folders = manifest.folders.toMutableList()
        val files = manifest.files.toMutableList()
        when (entry.operation) {
            JournalOperationType.UPSERT_FOLDER -> {
                val folder = entry.folder!!
                if (files.any { it.id == folder.id }) throw JournalReplayException("Folder ID collides with file ID ${folder.id}")
                val index = folders.indexOfFirst { it.id == folder.id }
                if (index >= 0) folders[index] = folder else folders += folder
            }
            JournalOperationType.DELETE_FOLDER -> {
                if (folders.none { it.id == entry.targetId }) throw JournalReplayException("Cannot delete missing folder ${entry.targetId}")
                if (folders.any { it.parentFolderId == entry.targetId } || files.any { it.parentFolderId == entry.targetId }) {
                    throw JournalReplayException("Cannot delete non-empty folder ${entry.targetId}; move or delete its children first")
                }
                folders.removeAll { it.id == entry.targetId }
            }
            JournalOperationType.UPSERT_FILE -> {
                val file = entry.file!!
                if (folders.any { it.id == file.id }) throw JournalReplayException("File ID collides with folder ID ${file.id}")
                val index = files.indexOfFirst { it.id == file.id }
                if (index >= 0) files[index] = file else files += file
            }
            JournalOperationType.DELETE_FILE -> {
                if (files.none { it.id == entry.targetId }) throw JournalReplayException("Cannot delete missing file ${entry.targetId}")
                files.removeAll { it.id == entry.targetId }
            }
        }
        return manifest.copy(
            revision = entry.revision,
            parentRevision = manifest.revision,
            createdAtEpochMillis = entry.createdAtEpochMillis,
            folders = folders,
            files = files,
        )
    }
}