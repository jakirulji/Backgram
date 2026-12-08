package com.backgram.app.manifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileManifestJournalStoreTest {
    private fun tempRoot(): File = Files.createTempDirectory("backgram-journal-test").toFile()

    private fun entry(
        id: String = "event-1",
        base: Long = 1L,
        revision: Long = base + 1L,
    ) = ManifestJournalEntry(
        entryId = id,
        baseRevision = base,
        revision = revision,
        createdAtEpochMillis = 100L + revision,
        operation = JournalOperationType.UPSERT_FOLDER,
        targetId = "folder-$revision",
        folder = CloudFolder(
            id = "folder-$revision",
            parentFolderId = null,
            name = "Folder $revision",
            createdAtEpochMillis = 1L,
            modifiedAtEpochMillis = 2L,
        ),
    )

    private fun marker(revision: Long) = SnapshotCommitMarker(
        revision = revision,
        parentRevision = revision - 1L,
        payloadSha256 = "a".repeat(64),
        payloadByteLength = 10L,
        committedAtEpochMillis = 100L,
    )

    @Test fun appendIsVisibleAfterStoreRecreation() {
        val root = tempRoot()
        FileManifestJournalStore(root).append(entry())
        assertEquals(listOf(entry()), FileManifestJournalStore(root).readAll())
    }

    @Test fun identicalAppendIsIdempotent() {
        val store = FileManifestJournalStore(tempRoot())
        store.append(entry())
        store.append(entry())
        assertEquals(1, store.readAll().size)
    }

    @Test fun conflictingEntryIdIsRejected() {
        val store = FileManifestJournalStore(tempRoot())
        store.append(entry())
        assertThrows(ManifestJournalStoreException::class.java) {
            store.append(entry(id = "event-1", revision = 3L, base = 2L))
        }
    }

    @Test fun occupiedRevisionIsRejected() {
        val store = FileManifestJournalStore(tempRoot())
        store.append(entry())
        assertThrows(ManifestJournalStoreException::class.java) {
            store.append(entry(id = "different-event"))
        }
    }

    @Test fun compactionArchivesCoveredEntriesAndKeepsNewerOnes() {
        val root = tempRoot()
        val store = FileManifestJournalStore(root)
        store.append(entry(id = "two", base = 1L, revision = 2L))
        store.append(entry(id = "three", base = 2L, revision = 3L))

        store.compactThrough(2L, marker(2L))

        assertEquals(listOf(entry(id = "three", base = 2L, revision = 3L)), store.readAll())
        assertTrue(File(root, "archive").listFiles()!!.any { it.name.endsWith(".json") })
        // An archived event remains idempotent and cannot be reused for a conflicting payload.
        store.append(entry(id = "two", base = 1L, revision = 2L))
        assertThrows(ManifestJournalStoreException::class.java) {
            store.append(entry(id = "replacement", base = 1L, revision = 2L))
        }
    }

    @Test fun invalidCompactionMarkerIsRejected() {
        val store = FileManifestJournalStore(tempRoot())
        assertThrows(IllegalArgumentException::class.java) {
            store.compactThrough(2L, marker(3L))
        }
    }

    @Test fun corruptRecordFailsClosedInsteadOfSilentlyDroppingData() {
        val root = tempRoot()
        val store = FileManifestJournalStore(root)
        store.append(entry())
        File(root, "active").listFiles()!!.single().writeText("{broken")
        assertThrows(ManifestJournalStoreException::class.java) { store.readAll() }
    }
}
