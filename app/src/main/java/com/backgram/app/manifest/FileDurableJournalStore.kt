package com.backgram.app.manifest

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Durable append-only journal contract. Entries are immutable once accepted. */
interface DurableJournalStore {
    fun append(entry: ManifestJournalEntry)
    fun readAll(): List<ManifestJournalEntry>
    /** Removes entries covered by a committed snapshot. Caller must verify the snapshot first. */
    fun compactThrough(snapshotRevision: Long): Int
}

/**
 * File-backed store using one immutable file per revision.
 * Construct with an app-private directory (normally context.filesDir/backgram/journal).
 * Writes are staged, fsynced, then renamed so a crash cannot expose a partial entry.
 * Corrupt files fail closed; they are never silently discarded.
 */
class FileDurableJournalStore(private val directory: File) : DurableJournalStore {
    private val processLock = LOCKS.computeIfAbsent(directory.canonicalPath) { ReentrantLock() }

    init {
        require(directory.exists() || directory.mkdirs()) { "Unable to create journal directory" }
        require(directory.isDirectory) { "Journal path is not a directory" }
    }

    override fun append(entry: ManifestJournalEntry) = withExclusiveLock {
        ManifestJournalReplayer.validateEntryShape(entry)
        val existing = readAllUnlocked()
        existing.firstOrNull { it.entryId == entry.entryId }?.let {
            if (it == entry) return@withExclusiveLock
            throw JournalStorageException("Entry ID already exists with different content: ${entry.entryId}")
        }
        existing.firstOrNull { it.revision == entry.revision }?.let {
            throw JournalStorageException("Revision ${entry.revision} is already occupied")
        }
        val target = entryFile(entry.revision)
        if (target.exists()) throw JournalStorageException("Journal revision file already exists: ${entry.revision}")
        val temp = File(directory, ".${target.name}.${System.nanoTime()}.tmp")
        val bytes = ManifestJournalJsonCodec.encode(entry).toByteArray(StandardCharsets.UTF_8)
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                if (!temp.renameTo(target)) throw JournalStorageException("Unable to publish journal revision ${entry.revision}")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    override fun readAll(): List<ManifestJournalEntry> = withExclusiveLock { readAllUnlocked() }

    override fun compactThrough(snapshotRevision: Long): Int = withExclusiveLock {
        require(snapshotRevision > 0L) { "Snapshot revision must be positive" }
        val covered = readAllUnlocked().filter { it.revision <= snapshotRevision }
        covered.forEach { entry ->
            val file = entryFile(entry.revision)
            if (file.exists() && !file.delete()) throw JournalStorageException("Unable to compact journal revision ${entry.revision}")
        }
        covered.size
    }

    private fun readAllUnlocked(): List<ManifestJournalEntry> {
        val files = directory.listFiles()?.filter { it.isFile && it.name.endsWith(EXTENSION) }
            ?: throw JournalStorageException("Unable to list journal directory")
        val entries = files.map { file ->
            val entry = try { ManifestJournalJsonCodec.decode(file.readText(Charsets.UTF_8)) }
            catch (error: Exception) { throw JournalStorageException("Invalid journal file ${file.name}: ${error.message}", error) }
            if (file.name != fileName(entry.revision)) throw JournalStorageException("Journal filename does not match revision in ${file.name}")
            entry
        }.sortedBy { it.revision }
        entries.groupBy { it.revision }.entries.firstOrNull { it.value.size > 1 }?.let {
            throw JournalStorageException("Duplicate journal revision ${it.key}")
        }
        entries.groupBy { it.entryId }.entries.firstOrNull { it.value.size > 1 }?.let {
            throw JournalStorageException("Duplicate journal entry ID ${it.key}")
        }
        return entries
    }

    private fun entryFile(revision: Long) = File(directory, fileName(revision))
    private fun fileName(revision: Long) = "${revision.toString().padStart(20, '0')}$EXTENSION"

    private fun <T> withExclusiveLock(block: () -> T): T = processLock.withLock {
        val lockFile = File(directory, LOCK_FILE)
        java.io.RandomAccessFile(lockFile, "rw").use { random -> random.channel.lock().use { block() } }
    }

    private companion object {
        const val EXTENSION = ".journal.json"
        const val LOCK_FILE = ".journal.lock"
        val LOCKS = ConcurrentHashMap<String, ReentrantLock>()
    }
}

class JournalStorageException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Compaction is allowed only after recovery verifies the exact committed snapshot revision. */
class VerifiedJournalCompactor(
    private val journalStore: DurableJournalStore,
    private val snapshotCoordinator: SnapshotRecoveryCoordinator,
) {
    fun compactThrough(snapshotRevision: Long): Int {
        val recovered = snapshotCoordinator.recover().snapshot
            ?: throw JournalStorageException("Cannot compact without a recoverable committed snapshot")
        if (recovered.manifest.revision != snapshotRevision) {
            throw JournalStorageException("Requested revision $snapshotRevision is not the verified snapshot ${recovered.manifest.revision}")
        }
        return journalStore.compactThrough(snapshotRevision)
    }
}