package com.backgram.app.manifest

import org.junit.Assert.*
import org.junit.Test

class ManifestJournalReplayerTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private fun base() = CloudManifest(
        revision = 1L, parentRevision = null, createdAtEpochMillis = 1L,
        folders = listOf(CloudFolder("root", null, "Root", 1L, 1L)), files = emptyList(),
    )
    private fun folder(id: String, parent: String?, name: String) = CloudFolder(id, parent, name, 2L, 2L)
    private fun entry(id: String, base: Long, op: JournalOperationType, target: String, folder: CloudFolder? = null, file: CloudFile? = null) =
        ManifestJournalEntry(id, base, base + 1L, (base + 1L) * 10L, op, target, folder, file)

    @Test fun createsAndRenamesFolderThroughUpsert() {
        val created = entry("e2", 1L, JournalOperationType.UPSERT_FOLDER, "child", folder("child", "root", "Child"))
        val renamed = entry("e3", 2L, JournalOperationType.UPSERT_FOLDER, "child", folder("child", "root", "Renamed"))
        val result = ManifestJournalReplayer.replay(base(), listOf(renamed, created))
        assertEquals("Renamed", result.manifest.folders.first { it.id == "child" }.name)
        assertEquals(3L, result.manifest.revision)
        assertEquals(listOf("e2", "e3"), result.appliedEntryIds)
    }

    @Test fun movesFileByUpsertingParentReference() {
        val initial = base().copy(folders = listOf(folder("root", null, "Root"), folder("other", null, "Other")))
        val hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val f = CloudFile("f1", "other", "x.bin", null, 0L, emptySha, 2L, emptyList())
        val result = ManifestJournalReplayer.replay(initial, listOf(entry("e2", 1L, JournalOperationType.UPSERT_FILE, "f1", file = f)))
        assertEquals("other", result.manifest.files.single().parentFolderId)
    }

    @Test fun deletesFile() {
        val file = CloudFile("f1", "root", "x", null, 0L, emptySha, 2L, emptyList())
        val initial = base().copy(files = listOf(file))
        val result = ManifestJournalReplayer.replay(initial, listOf(entry("e2", 1L, JournalOperationType.DELETE_FILE, "f1")))
        assertTrue(result.manifest.files.isEmpty())
    }

    @Test fun refusesDeletingNonEmptyFolder() {
        val initial = base().copy(folders = listOf(folder("root", null, "Root"), folder("child", "root", "Child")))
        val result = assertThrows(JournalReplayException::class.java) {
            ManifestJournalReplayer.replay(initial, listOf(entry("e2", 1L, JournalOperationType.DELETE_FOLDER, "root")))
        }
        assertTrue(result.message!!.contains("non-empty"))
    }

    @Test fun skipsAlreadyAppliedRevisionAndDuplicateEntry() {
        val change = entry("e2", 1L, JournalOperationType.UPSERT_FOLDER, "child", folder("child", "root", "Child"))
        val after = ManifestJournalReplayer.replay(base(), listOf(change)).manifest
        val replayed = ManifestJournalReplayer.replay(after, listOf(change, change))
        assertEquals(after, replayed.manifest)
        assertEquals(listOf("e2"), replayed.skippedEntryIds)
    }

    @Test fun rejectsConflictingDuplicateEntryIds() {
        val a = entry("same", 1L, JournalOperationType.UPSERT_FOLDER, "a", folder("a", "root", "A"))
        val b = entry("same", 1L, JournalOperationType.UPSERT_FOLDER, "b", folder("b", "root", "B"))
        assertThrows(JournalReplayException::class.java) { ManifestJournalReplayer.replay(base(), listOf(a, b)) }
    }

    @Test fun rejectsTwoDifferentEntriesClaimingSameRevision() {
        val a = entry("a", 1L, JournalOperationType.UPSERT_FOLDER, "a", folder("a", "root", "A"))
        val b = entry("b", 1L, JournalOperationType.UPSERT_FOLDER, "b", folder("b", "root", "B"))
        assertThrows(JournalReplayException::class.java) { ManifestJournalReplayer.replay(base(), listOf(a, b)) }
    }

    @Test fun rejectsRevisionGap() {
        val gap = ManifestJournalEntry("gap", 3L, 4L, 40L, JournalOperationType.DELETE_FILE, "missing")
        assertThrows(JournalReplayException::class.java) { ManifestJournalReplayer.replay(base(), listOf(gap)) }
    }

    @Test fun rejectsInvalidParentAndDoesNotMutateInput() {
        val bad = entry("e2", 1L, JournalOperationType.UPSERT_FOLDER, "bad", folder("bad", "missing", "Bad"))
        assertThrows(JournalReplayException::class.java) { ManifestJournalReplayer.replay(base(), listOf(bad)) }
        assertEquals(1L, base().revision)
        assertEquals(1, base().folders.size)
    }
}