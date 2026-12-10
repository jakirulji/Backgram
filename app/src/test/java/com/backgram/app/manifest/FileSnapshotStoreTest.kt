package com.backgram.app.manifest

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class FileSnapshotStoreTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private fun manifest(revision: Long, parent: Long?) = CloudManifest(
        schemaVersion = CloudManifest.CURRENT_SCHEMA_VERSION,
        revision = revision,
        parentRevision = parent,
        createdAtEpochMillis = revision * 100L,
        folders = listOf(CloudFolder("root-" + revision, null, "Root", 1L, 2L)),
        files = listOf(CloudFile("empty-" + revision, "root-" + revision, "empty.txt", "text/plain", 0L, emptySha, 3L, emptyList()))
    )
    private fun hash(value: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    @Test fun persistsAcrossStoreRecreationAndRecovers() {
        val root = Files.createTempDirectory("backgram-snapshots").toFile()
        try {
            val manifest = manifest(1L, null)
            val json = CloudManifestJsonCodec.encode(manifest)
            val marker = SnapshotCommitMarker(1L, null, hash(json), json.toByteArray().size.toLong(), 100L)
            FileSnapshotStore(root).apply {
                writeCandidate(SnapshotCandidate(1L, json))
                writeCommitMarker(marker)
            }
            val store = FileSnapshotStore(root)
            assertEquals(SnapshotCandidate(1L, json), store.readCandidate(1L))
            assertEquals(listOf(marker), store.readCommitMarkers())
            assertEquals(manifest, SnapshotRecoveryCoordinator(store).recover().snapshot?.manifest)
        } finally { root.deleteRecursively() }
    }

    @Test fun identicalWritesAreIdempotentAndConflictsFail() {
        val root = Files.createTempDirectory("backgram-snapshots").toFile()
        try {
            val store = FileSnapshotStore(root)
            val candidate = SnapshotCandidate(1L, CloudManifestJsonCodec.encode(manifest(1L, null)))
            store.writeCandidate(candidate); store.writeCandidate(candidate)
            assertThrows(SnapshotStoreException::class.java) { store.writeCandidate(candidate.copy(payloadJson = "{}")) }
            val marker = SnapshotCommitMarker(1L, null, hash(candidate.payloadJson), candidate.payloadJson.toByteArray().size.toLong(), 100L)
            store.writeCommitMarker(marker); store.writeCommitMarker(marker)
            assertThrows(SnapshotStoreException::class.java) { store.writeCommitMarker(marker.copy(committedAtEpochMillis = 101L)) }
        } finally { root.deleteRecursively() }
    }

    @Test fun corruptCandidateFailsClosed() {
        val root = Files.createTempDirectory("backgram-snapshots").toFile()
        try {
            val store = FileSnapshotStore(root)
            store.writeCandidate(SnapshotCandidate(1L, CloudManifestJsonCodec.encode(manifest(1L, null))))
            java.io.File(root, "candidates/00000000000000000001.json").writeText("broken")
            assertThrows(SnapshotStoreException::class.java) { store.readCandidate(1L) }
        } finally { root.deleteRecursively() }
    }
}