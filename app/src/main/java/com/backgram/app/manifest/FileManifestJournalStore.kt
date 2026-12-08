package com.backgram.app.manifest

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Durable, append-only journal backed by the app's private internal files directory.
 *
 * Construct with File(context.filesDir, "manifest-journal"). Files are immutable after
 * publication. A temp file is fully written and synced before same-directory rename.
 * This store is process-local; do not share the directory between multiple Android processes.
 */
class FileManifestJournalStore(rootDirectory: File) : ManifestJournalStore {
    private val lock = PROCESS_LOCK
    private val activeDirectory = File(rootDirectory, "active")
    private val archiveDirectory = File(rootDirectory, "archive")
    private val temporaryDirectory = File(rootDirectory, "tmp")

    init {
        ensureDirectory(activeDirectory)
        ensureDirectory(archiveDirectory)
        ensureDirectory(temporaryDirectory)
    }

    override fun append(entry: ManifestJournalEntry) = synchronized(lock) {
        ManifestJournalReplayer.validateEntryShape(entry)
        val encoded = ManifestJournalJsonCodec.encode(entry)
        val existing = allStoredEntries()
        existing.firstOrNull { it.entryId == entry.entryId }?.let { previous ->
            if (previous == entry) return@synchronized
            throw ManifestJournalStoreException("Entry ID ${entry.entryId} already exists with different content")
        }
        existing.firstOrNull { it.revision == entry.revision }?.let { previous ->
            throw ManifestJournalStoreException(
                "Revision ${entry.revision} is already occupied by entry ${previous.entryId}"
            )
        }

        val destination = File(activeDirectory, fileName(entry))
        if (destination.exists()) {
            val previous = readEntry(destination)
            if (previous == entry) return@synchronized
            throw ManifestJournalStoreException("Journal destination collision for revision ${entry.revision}")
        }
        atomicWrite(destination, encoded)
        val persisted = readEntry(destination)
        if (persisted != entry) {
            destination.delete()
            throw ManifestJournalStoreException("Journal entry failed read-back verification")
        }
    }

    override fun readAll(): List<ManifestJournalEntry> = synchronized(lock) {
        listEntries(activeDirectory).sortedWith(compareBy<ManifestJournalEntry> { it.revision }.thenBy { it.entryId })
    }

    /**
     * Archives (rather than destroys) covered entries. A crash during the move is safe:
     * the committed snapshot already covers every revision <= [revision].
     */
    override fun compactThrough(revision: Long, committedSnapshot: SnapshotCommitMarker) = synchronized(lock) {
        require(revision > 0L) { "Compaction revision must be positive" }
        require(committedSnapshot.revision == revision) {
            "Commit marker revision must exactly match compaction revision"
        }
        require(committedSnapshot.parentRevision == null || committedSnapshot.parentRevision!! < revision) {
            "Commit marker parent revision is invalid"
        }
        require(SHA256.matches(committedSnapshot.payloadSha256)) { "Commit marker SHA-256 is invalid" }
        require(committedSnapshot.payloadByteLength >= 0L && committedSnapshot.committedAtEpochMillis >= 0L) {
            "Commit marker metadata is invalid"
        }

        val active = listEntries(activeDirectory)
        val covered = active.filter { it.revision <= revision }
        covered.forEach { entry ->
            val source = File(activeDirectory, fileName(entry))
            val destination = File(archiveDirectory, fileName(entry))
            if (destination.exists()) {
                val archived = readEntry(destination)
                if (archived != entry) throw ManifestJournalStoreException("Archive collision for ${entry.entryId}")
                if (!source.delete() && source.exists()) {
                    throw ManifestJournalStoreException("Unable to remove already archived entry ${entry.entryId}")
                }
            } else if (!source.renameTo(destination)) {
                throw ManifestJournalStoreException("Unable to archive journal entry ${entry.entryId}")
            }
        }
    }

    /** Returns both active and archived records for collision/idempotency checks. */
    private fun allStoredEntries(): List<ManifestJournalEntry> =
        listEntries(activeDirectory) + listEntries(archiveDirectory)

    private fun listEntries(directory: File): List<ManifestJournalEntry> {
        val files = directory.listFiles() ?: throw ManifestJournalStoreException("Unable to list journal directory: $directory")
        return files.filter { it.isFile && it.name.endsWith(EXTENSION) }.map(::readEntry)
    }

    private fun readEntry(file: File): ManifestJournalEntry = try {
        ManifestJournalJsonCodec.decode(file.readText(Charsets.UTF_8))
    } catch (error: Exception) {
        throw ManifestJournalStoreException("Corrupt journal record: ${file.name}", error)
    }

    private fun atomicWrite(destination: File, content: String) {
        val temporary = File(temporaryDirectory, "${destination.name}.${System.nanoTime()}.$TEMP_SUFFIX")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            if (!temporary.renameTo(destination)) {
                throw ManifestJournalStoreException("Atomic journal file publication failed")
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw ManifestJournalStoreException("Unable to create journal directory: $directory")
        }
        if (!directory.isDirectory) throw ManifestJournalStoreException("Journal path is not a directory: $directory")
    }

    private fun fileName(entry: ManifestJournalEntry): String =
        "${entry.revision.toString().padStart(20, '0')}-${sha256(entry.entryId)}$EXTENSION"

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val EXTENSION = ".json"
        const val TEMP_SUFFIX = "pending"
        val SHA256 = Regex("^[a-fA-F0-9]{64}$")
        private val PROCESS_LOCK = Any()
    }
}
