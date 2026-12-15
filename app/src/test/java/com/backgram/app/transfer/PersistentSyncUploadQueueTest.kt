package com.backgram.app.transfer

import com.backgram.app.sync.LocalSyncFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PersistentSyncUploadQueueTest {
    private fun candidate(path: String, hash: String = "a".repeat(64)) =
        LocalSyncFile(path, "/storage/emulated/0/$path", 10L, 1L, hash)

    @Test fun persistsMultiplePendingUploadsAcrossInstances() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val first = PersistentSyncUploadQueue(file)
        first.enqueue(candidate("docs/a.txt"))
        first.enqueue(candidate("docs/b.txt"))
        val restored = PersistentSyncUploadQueue(file)
        assertEquals(listOf("docs/a.txt", "docs/b.txt"), restored.all().map { it.localFile.relativePath })
    }

    @Test fun recoversRunningEntryAsPendingAfterRestart() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val first = PersistentSyncUploadQueue(file)
        val item = first.enqueue(candidate("docs/a.txt"))
        first.markRunning(item.id)
        val restored = PersistentSyncUploadQueue(file)
        assertEquals(SyncUploadQueueStatus.PENDING, restored.nextPending()?.status)
    }

    @Test fun stagedFileMetadataSurvivesRestart() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val queue = PersistentSyncUploadQueue(file)
        val item = queue.enqueue(candidate("docs/a.txt"))
        val staged = StagedLocalFile("stage-id", "file:///a", "a.txt", "text/plain", 10L, "a".repeat(64), "/private/a")
        queue.saveStaged(item.id, staged)
        val restored = PersistentSyncUploadQueue(file).nextPending()
        assertNotNull(restored?.stagedFile)
        assertEquals("/private/a", restored?.stagedFile?.localPath)
    }

    @Test fun deduplicatesSamePathAndHash() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val queue = PersistentSyncUploadQueue(file)
        val first = queue.enqueue(candidate("docs/a.txt"))
        val second = queue.enqueue(candidate("docs/a.txt"))
        assertEquals(first.id, second.id)
        assertEquals(1, queue.all().size)
    }

    @Test fun failedItemsStayVisibleUntilExplicitRetryOrRemoval() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val queue = PersistentSyncUploadQueue(file)
        val item = queue.enqueue(candidate("docs/a.txt"))
        queue.markFailed(item.id, "network error")
        assertNull(queue.nextPending())
        assertTrue(queue.retry(item.id) != null)
        assertEquals(item.id, queue.nextPending()?.id)
        assertTrue(queue.remove(item.id))
        assertEquals(0, queue.all().size)
    }
    @Test fun persistsVersionReplacementTargetAndCanonicalPath() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val queue = PersistentSyncUploadQueue(file)
        val item = queue.enqueue(candidate(".backgram-pending-123/a.txt"), "cloud-old-id", "docs/a.txt")
        val restored = PersistentSyncUploadQueue(file).nextPending()
        assertEquals("cloud-old-id", restored?.replaceCloudFileId)
        assertEquals("docs/a.txt", restored?.replacementTargetRelativePath)
        assertEquals(item.id, restored?.id)
    }

    @Test fun doesNotDeduplicateDifferentReplacementTargets() {
        val file = Files.createTempDirectory("sync-queue").resolve("queue.json").toFile()
        val queue = PersistentSyncUploadQueue(file)
        val local = candidate(".backgram-pending-123/a.txt")
        val first = queue.enqueue(local, "cloud-old-id", "docs/a.txt")
        val second = queue.enqueue(local, "cloud-other-id", "docs/a.txt")
        assertTrue(first.id != second.id)
        assertEquals(2, queue.all().size)
    }

}
