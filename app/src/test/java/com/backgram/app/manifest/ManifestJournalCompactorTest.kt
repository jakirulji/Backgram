package com.backgram.app.manifest

import org.junit.Assert.*
import org.junit.Test

class ManifestJournalCompactorTest {
    private class FakeSnapshotStore : SnapshotStore {
        val candidates = mutableMapOf<Long, SnapshotCandidate>()
        val markers = mutableListOf<SnapshotCommitMarker>()
        override fun writeCandidate(candidate: SnapshotCandidate) { candidates[candidate.revision] = candidate }
        override fun readCandidate(revision: Long): SnapshotCandidate? = candidates[revision]
        override fun writeCommitMarker(marker: SnapshotCommitMarker) { markers += marker }
        override fun readCommitMarkers(): List<SnapshotCommitMarker> = markers.toList()
    }

    private class FakeJournalStore(initial: List<ManifestJournalEntry>) : ManifestJournalStore {
        val entries = initial.toMutableList()
        var compactedThrough = 0L
        var compactMarker: SnapshotCommitMarker? = null
        override fun append(entry: ManifestJournalEntry) { entries += entry }
        override fun readAll(): List<ManifestJournalEntry> = entries.toList()
        override fun compactThrough(revision: Long, committedSnapshot: SnapshotCommitMarker) {
            require(committedSnapshot.revision >= revision)
            compactedThrough = revision
            compactMarker = committedSnapshot
            entries.removeAll { it.revision <= revision }
        }
    }

    private fun base() = CloudManifest(
        revision = 1L, parentRevision = null, createdAtEpochMillis = 10L,
        folders = listOf(CloudFolder("root", null, "Root", 1L, 1L)), files = emptyList(),
    )

    @Test fun commitsAndVerifiesSnapshotBeforeCompactingCoveredEntries() {
        val entry = ManifestJournalEntry(
            "e2", 1L, 2L, 20L, JournalOperationType.UPSERT_FOLDER, "child",
            folder = CloudFolder("child", "root", "Child", 20L, 20L),
        )
        val journal = FakeJournalStore(listOf(entry))
        val snapshots = FakeSnapshotStore()
        val coordinator = SnapshotRecoveryCoordinator(snapshots)
        coordinator.publish(base())

        val result = ManifestJournalCompactor(journal, coordinator).compact(base())

        assertEquals(2L, result.compactedThroughRevision)
        assertEquals(2L, result.snapshot.revision)
        assertEquals(listOf("e2"), result.compactedEntryIds)
        assertTrue(journal.entries.isEmpty())
        assertEquals(result.marker, journal.compactMarker)
        assertEquals(2L, coordinator.recover().snapshot?.manifest?.revision)
    }

    @Test fun multiEventCheckpointKeepsPreviousSnapshotAsParent() {
        val first = ManifestJournalEntry(
            "e2", 1L, 2L, 20L, JournalOperationType.UPSERT_FOLDER, "child",
            folder = CloudFolder("child", "root", "Child", 20L, 20L),
        )
        val second = ManifestJournalEntry(
            "e3", 2L, 3L, 30L, JournalOperationType.UPSERT_FOLDER, "grandchild",
            folder = CloudFolder("grandchild", "child", "Grandchild", 30L, 30L),
        )
        val journal = FakeJournalStore(listOf(first, second))
        val snapshots = FakeSnapshotStore()
        val coordinator = SnapshotRecoveryCoordinator(snapshots)
        coordinator.publish(base())

        val result = ManifestJournalCompactor(journal, coordinator).compact(base())

        assertEquals(3L, result.snapshot.revision)
        assertEquals(1L, result.snapshot.parentRevision)
        assertEquals(3, result.snapshot.folders.size)
        assertEquals(result.snapshot, coordinator.recover().snapshot?.manifest)
        assertTrue(journal.entries.isEmpty())
    }

    @Test fun doesNotCompactWhenSnapshotCommitFails() {
        val entry = ManifestJournalEntry(
            "e2", 1L, 2L, 20L, JournalOperationType.UPSERT_FOLDER, "child",
            folder = CloudFolder("child", "root", "Child", 20L, 20L),
        )
        val journal = FakeJournalStore(listOf(entry))
        val snapshots = object : SnapshotStore {
            override fun writeCandidate(candidate: SnapshotCandidate) {}
            override fun readCandidate(revision: Long): SnapshotCandidate? = null
            override fun writeCommitMarker(marker: SnapshotCommitMarker) { throw SnapshotRecoveryException("simulated marker write failure") }
            override fun readCommitMarkers(): List<SnapshotCommitMarker> = emptyList()
        }
        val coordinator = SnapshotRecoveryCoordinator(snapshots)
        assertThrows(SnapshotRecoveryException::class.java) {
            ManifestJournalCompactor(journal, coordinator).compact(base())
        }
        assertEquals(listOf(entry), journal.entries)
        assertEquals(0L, journal.compactedThrough)
    }

    @Test fun refusesCompactionFromSnapshotThatIsNotCurrentCommittedState() {
        val journal = FakeJournalStore(emptyList())
        val coordinator = SnapshotRecoveryCoordinator(FakeSnapshotStore())
        assertThrows(SnapshotRecoveryException::class.java) {
            ManifestJournalCompactor(journal, coordinator).compact(base())
        }
        assertTrue(journal.entries.isEmpty())
        assertEquals(0L, journal.compactedThrough)
    }
}
