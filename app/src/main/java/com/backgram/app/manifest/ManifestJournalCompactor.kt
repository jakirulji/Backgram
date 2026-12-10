package com.backgram.app.manifest

data class JournalCompactionResult(
    val snapshot: CloudManifest,
    val compactedThroughRevision: Long,
    val compactedEntryIds: List<String>,
    val marker: SnapshotCommitMarker,
)

/**
 * Replays retained journal events, commits the resulting snapshot, verifies recovery,
 * and only then asks the journal store to compact covered entries.
 */
class ManifestJournalCompactor(
    private val journalStore: ManifestJournalStore,
    private val snapshotCoordinator: SnapshotRecoveryCoordinator,
) {
    fun compact(baseSnapshot: CloudManifest): JournalCompactionResult {
        val retained = journalStore.readAll()
        val replay = ManifestJournalReplayer.replay(baseSnapshot, retained)
        // A checkpoint's parent is the previously committed snapshot, not the last
        // journal revision folded into this snapshot.
        val target = if (replay.manifest.revision == baseSnapshot.revision) replay.manifest
            else replay.manifest.copy(parentRevision = baseSnapshot.revision)

        val marker = if (target.revision == baseSnapshot.revision) {
            val recovered = snapshotCoordinator.recover().snapshot
                ?: throw SnapshotRecoveryException("Cannot compact: no committed snapshot is recoverable")
            if (recovered.manifest != baseSnapshot) {
                throw SnapshotRecoveryException("Cannot compact: supplied base snapshot is not the current committed snapshot")
            }
            recovered.marker
        } else {
            snapshotCoordinator.publish(target)
        }

        val verified = snapshotCoordinator.recover().snapshot
            ?: throw SnapshotRecoveryException("Cannot compact: committed snapshot could not be recovered")
        if (verified.manifest != target || verified.marker != marker) {
            throw SnapshotRecoveryException("Cannot compact: recovered snapshot does not match the replay result")
        }

        // The durable adapter must enforce marker/revision bounds atomically.
        journalStore.compactThrough(target.revision, marker)
        return JournalCompactionResult(
            snapshot = target,
            compactedThroughRevision = target.revision,
            compactedEntryIds = retained.filter { it.revision <= target.revision }.map { it.entryId }.distinct(),
            marker = marker,
        )
    }
}
