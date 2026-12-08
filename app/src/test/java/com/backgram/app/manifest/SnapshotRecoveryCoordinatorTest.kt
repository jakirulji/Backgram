package com.backgram.app.manifest

import org.junit.Assert.*
import org.junit.Test

class SnapshotRecoveryCoordinatorTest {
    private class FakeStore : SnapshotStore {
        val candidates = mutableMapOf<Long, SnapshotCandidate>()
        val markers = mutableListOf<SnapshotCommitMarker>()
        var failCandidateReadBack = false
        var failMarkerWrite = false
        override fun writeCandidate(candidate: SnapshotCandidate) { candidates[candidate.revision] = candidate }
        override fun readCandidate(revision: Long): SnapshotCandidate? = if (failCandidateReadBack) null else candidates[revision]
        override fun writeCommitMarker(marker: SnapshotCommitMarker) {
            if (failMarkerWrite) throw IllegalStateException("simulated marker failure")
            markers += marker
        }
        override fun readCommitMarkers(): List<SnapshotCommitMarker> = markers.toList()
    }
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private fun manifest(revision: Long, parent: Long?) = CloudManifest(
        revision = revision, parentRevision = parent, createdAtEpochMillis = revision * 100L,
        folders = listOf(CloudFolder("root-$revision", null, "Root", 1L, 2L)),
        files = listOf(CloudFile("empty-$revision", "root-$revision", "empty.txt", "text/plain", 0L, emptySha, 3L, emptyList())),
    )

    @Test fun publishesCandidateBeforeMarkerAndRecovers() {
        val store = FakeStore(); val coordinator = SnapshotRecoveryCoordinator(store); val expected = manifest(1L, null)
        val marker = coordinator.publish(expected)
        assertEquals(1L, marker.revision); assertEquals(1, store.markers.size)
        assertEquals(expected, coordinator.recover().snapshot?.manifest)
    }

    @Test fun ignoresCandidateWithoutMarker() {
        val store = FakeStore(); store.writeCandidate(SnapshotCandidate(1L, CloudManifestJsonCodec.encode(manifest(1L, null))))
        assertNull(SnapshotRecoveryCoordinator(store).recover().snapshot)
    }

    @Test fun readBackFailureNeverPublishesMarker() {
        val store = FakeStore().apply { failCandidateReadBack = true }
        assertThrows(SnapshotRecoveryException::class.java) { SnapshotRecoveryCoordinator(store).publish(manifest(1L, null)) }
        assertTrue(store.markers.isEmpty())
    }

    @Test fun markerWriteFailureLeavesCandidateUncommitted() {
        val store = FakeStore().apply { failMarkerWrite = true }
        assertThrows(IllegalStateException::class.java) { SnapshotRecoveryCoordinator(store).publish(manifest(1L, null)) }
        assertTrue(store.markers.isEmpty()); assertNull(SnapshotRecoveryCoordinator(store).recover().snapshot)
    }

    @Test fun corruptNewestCandidateFallsBackToPreviousCommittedSnapshot() {
        val store = FakeStore(); val coordinator = SnapshotRecoveryCoordinator(store); val first = manifest(1L, null)
        coordinator.publish(first); coordinator.publish(manifest(2L, 1L))
        store.candidates[2L] = SnapshotCandidate(2L, """{"corrupt":true}""")
        val result = coordinator.recover()
        assertEquals(1L, result.snapshot?.manifest?.revision); assertTrue(result.rejectedRevisions.containsKey(2L))
    }

    @Test fun refusesStaleParent() {
        val store = FakeStore(); val coordinator = SnapshotRecoveryCoordinator(store); coordinator.publish(manifest(1L, null))
        assertThrows(IllegalArgumentException::class.java) { coordinator.publish(manifest(3L, null)) }
        assertEquals(1, store.markers.size)
    }

    @Test fun malformedMarkerIsSkipped() {
        val store = FakeStore(); val coordinator = SnapshotRecoveryCoordinator(store)
        coordinator.publish(manifest(1L, null)); coordinator.publish(manifest(2L, 1L))
        store.markers += SnapshotCommitMarker(3L, 2L, "bad-hash", 4L, 300L)
        val result = coordinator.recover()
        assertEquals(2L, result.snapshot?.manifest?.revision); assertTrue(result.rejectedRevisions.isNotEmpty())
    }
}