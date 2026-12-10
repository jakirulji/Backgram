package com.backgram.app.manifest

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class LocalManifestStorageTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private fun initial() = CloudManifest(
        schemaVersion = CloudManifest.CURRENT_SCHEMA_VERSION,
        revision = 1L,
        parentRevision = null,
        createdAtEpochMillis = 100L,
        folders = listOf(CloudFolder("root", null, "Root", 1L, 2L)),
        files = emptyList(),
    )

    @Test fun initializesReplaysAndCompactsDurably() {
        val root = Files.createTempDirectory("backgram-local-manifest").toFile()
        try {
            LocalManifestStorage(root).apply {
                initialize(initial())
                append(ManifestJournalEntry("event-2", 1L, 2L, 200L, JournalOperationType.UPSERT_FILE,
                    "file-1", file = CloudFile("file-1", "root", "empty.txt", "text/plain", 0L, emptySha, 200L, emptyList())))
                val recovered = recover().manifest!!
                assertEquals(2L, recovered.revision)
                assertEquals("file-1", recovered.files.single().id)
            }

            val recreated = LocalManifestStorage(root)
            assertEquals(2L, recreated.recover().manifest?.revision)
            val compacted = recreated.compact()
            assertEquals(2L, compacted.compactedThroughRevision)
            assertTrue(recreated.journalStore.readAll().isEmpty())
            assertEquals(2L, recreated.recover().manifest?.revision)
            assertEquals("file-1", recreated.recover().manifest?.files?.single()?.id)
        } finally { root.deleteRecursively() }
    }

    @Test fun refusesJournalAppendBeforeInitialization() {
        val root = Files.createTempDirectory("backgram-local-manifest").toFile()
        try {
            val storage = LocalManifestStorage(root)
            assertThrows(SnapshotRecoveryException::class.java) {
                storage.append(ManifestJournalEntry("event", 1L, 2L, 200L, JournalOperationType.DELETE_FILE, "missing"))
            }
        } finally { root.deleteRecursively() }
    }
}