package com.backgram.app.manifest

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileDurableJournalStoreTest {
    private fun tempStore(): Pair<File, FileDurableJournalStore> {
        val root = Files.createTempDirectory("backgram-journal-test").toFile()
        return root to FileDurableJournalStore(File(root, "journal"))
    }

    private fun entry(revision: Long, id: String = "entry-$revision") = ManifestJournalEntry(
        entryId = id, baseRevision = revision - 1, revision = revision, createdAtEpochMillis = revision,
        operation = JournalOperationType.UPSERT_FOLDER, targetId = "folder-$revision",
        folder = CloudFolder("folder-$revision", null, "Folder $revision", revision, revision),
    )

    @Test fun appendPersistsAcrossStoreInstancesAndKeepsRevisionOrder() {
        val (root, first) = tempStore()
        first.append(entry(3)); first.append(entry(2))
        val reopened = FileDurableJournalStore(File(root, "journal"))
        assertEquals(listOf(2L, 3L), reopened.readAll().map { it.revision })
    }

    @Test fun identicalAppendIsIdempotentButConflictsAreRejected() {
        val (_, store) = tempStore(); val original = entry(2)
        store.append(original); store.append(original)
        assertEquals(1, store.readAll().size)
        try { store.append(original.copy(targetId = "different", folder = original.folder!!.copy(id = "different"))); fail("Expected entry ID conflict") }
        catch (_: JournalStorageException) { }
        try { store.append(entry(2, "another-id")); fail("Expected revision conflict") }
        catch (_: JournalStorageException) { }
    }

    @Test fun corruptJournalFailsClosed() {
        val (root, store) = tempStore(); store.append(entry(1))
        File(File(root, "journal"), "00000000000000000003.journal.json").writeText("{broken")
        try { store.readAll(); fail("Expected corrupt file rejection") } catch (_: JournalStorageException) { }
    }

    @Test fun compactionRemovesOnlyCoveredEntries() {
        val (_, store) = tempStore(); store.append(entry(2)); store.append(entry(3)); store.append(entry(4))
        assertEquals(2, store.compactThrough(3))
        assertEquals(listOf(4L), store.readAll().map { it.revision })
    }
}