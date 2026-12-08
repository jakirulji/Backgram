package com.backgram.app.manifest

import java.io.File

data class LocalManifestRecoveryResult(
    val manifest: CloudManifest?,
    val snapshotRecovery: SnapshotRecoveryResult,
    val appliedJournalEntryIds: List<String>,
    val skippedJournalEntryIds: List<String>,
)

/**
 * Wires the durable app-private snapshot and journal adapters into one recovery path.
 * Construct with context.filesDir. This storage layer is process-local.
 */
class LocalManifestStorage(filesDirectory: File) {
    val journalStore: ManifestJournalStore =
        FileManifestJournalStore(File(filesDirectory, "manifest-journal"))
    val snapshotStore: SnapshotStore =
        FileSnapshotStore(File(filesDirectory, "manifest-snapshots"))
    val snapshotCoordinator = SnapshotRecoveryCoordinator(snapshotStore)
    private val compactor = ManifestJournalCompactor(journalStore, snapshotCoordinator)

    /** Publishes the first known-good snapshot. Refuses to overwrite an existing lineage. */
    fun initialize(manifest: CloudManifest): SnapshotCommitMarker {
        require(snapshotCoordinator.recover().snapshot == null) {
            "Manifest storage is already initialized"
        }
        require(journalStore.readAll().isEmpty()) {
            "Cannot initialize while journal entries exist without a committed snapshot"
        }
        require(manifest.parentRevision == null) { "Initial snapshot must not have a parent revision" }
        return snapshotCoordinator.publish(manifest)
    }

    /** Recovers the newest committed snapshot, then replays every retained journal event. */
    fun recover(): LocalManifestRecoveryResult {
        val snapshotResult = snapshotCoordinator.recover()
        val base = snapshotResult.snapshot?.manifest
        if (base == null) {
            return LocalManifestRecoveryResult(null, snapshotResult, emptyList(), emptyList())
        }
        val replay = ManifestJournalReplayer.replay(base, journalStore.readAll())
        return LocalManifestRecoveryResult(
            replay.manifest,
            snapshotResult,
            replay.appliedEntryIds,
            replay.skippedEntryIds,
        )
    }

    /** Appends one immutable catalogue operation to the durable journal. */
    fun append(entry: ManifestJournalEntry) {
        val current = recover().manifest
            ?: throw SnapshotRecoveryException("Cannot append before a committed initial snapshot exists")
        require(entry.baseRevision == current.revision && entry.revision == current.revision + 1L) {
            "Journal entry must continue the currently recovered revision"
        }
        journalStore.append(entry)
    }

    /** Publishes and verifies a compacted snapshot before archiving covered journal records. */
    fun compact(): JournalCompactionResult {
        val currentSnapshot = snapshotCoordinator.recover().snapshot?.manifest
            ?: throw SnapshotRecoveryException("Cannot compact without a committed base snapshot")
        val result = compactor.compact(currentSnapshot)
        val recovered = recover().manifest
            ?: throw SnapshotRecoveryException("Compacted manifest could not be recovered")
        if (recovered != result.snapshot) {
            throw SnapshotRecoveryException("Post-compaction recovery differs from compacted manifest")
        }
        return result
    }
}
