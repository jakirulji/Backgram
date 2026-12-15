package com.backgram.app.transfer

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class TransferSessionStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun session() = TransferSession(
        id = "upload-1",
        direction = TransferDirection.UPLOAD,
        logicalFileId = "logical-1",
        displayName = "archive.zip",
        localPath = "/private/staging/archive.zip",
        mimeType = "application/zip",
        sizeBytes = 10L,
        fileSha256 = "a".repeat(64),
        chunks = listOf(
            TransferChunkSession(0, 0L, 5L),
            TransferChunkSession(1, 5L, 5L)
        ),
        createdAtEpochMs = 1L
    )

    @Test fun persistsAndReloadsSessionAcrossStoreInstances() {
        val directory = temporaryFolder.newFolder()
        val first = TransferSessionStore(directory)
        first.save(session())

        val restored = TransferSessionStore(directory).get("upload-1")
        assertNotNull(restored)
        assertEquals("archive.zip", restored!!.displayName)
        assertEquals(2, restored.chunks.size)
        assertEquals(0, restored.completedChunkCount)
    }

    @Test fun updatesCompletedChunkAndRetainsTelegramIdentity() {
        val store = TransferSessionStore(temporaryFolder.newFolder())
        val initial = store.save(session())
        val updated = initial.copy(
            chunks = initial.chunks.toMutableList().also {
                it[0] = it[0].copy(
                    sha256 = "b".repeat(64),
                    status = TransferChunkStatus.COMPLETED,
                    telegramMessageId = 123L,
                    telegramFileId = "remote-file"
                )
            },
            status = TransferStatus.PAUSED
        )
        store.save(updated)

        val restored = store.get("upload-1")!!
        assertEquals(1, restored.completedChunkCount)
        assertEquals(123L, restored.chunks[0].telegramMessageId)
        assertEquals(TransferStatus.PAUSED, restored.status)
    }

    @Test fun listsSessionsNewestFirstAndDeletesById() {
        val store = TransferSessionStore(temporaryFolder.newFolder())
        store.save(session())
        store.save(session().copy(id = "download-2", createdAtEpochMs = 2L, updatedAtEpochMs = 2L))
        assertEquals(setOf("download-2", "upload-1"), store.all().map { it.id }.toSet())
        assertTrue(store.delete("upload-1"))
        assertNull(store.get("upload-1"))
    }

    @Test fun persistsLocalVersionReplacementIntentAcrossStoreInstances() {
        val directory = temporaryFolder.newFolder()
        val first = TransferSessionStore(directory)
        first.save(session().copy(
            id = "download-replace",
            direction = TransferDirection.DOWNLOAD,
            destinationUri = "file:///storage/emulated/0/Documents/archive.zip",
            replaceLocalVersion = true,
            expectedLocalSha256ForReplacement = "c".repeat(64)
        ))
        val restored = TransferSessionStore(directory).get("download-replace")
        assertNotNull(restored)
        assertTrue(restored!!.replaceLocalVersion)
        assertEquals("c".repeat(64), restored.expectedLocalSha256ForReplacement)
        assertEquals("file:///storage/emulated/0/Documents/archive.zip", restored.destinationUri)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonContiguousChunkOffsets() {
        session().copy(chunks = listOf(
            TransferChunkSession(0, 1L, 5L),
            TransferChunkSession(1, 6L, 5L)
        ))
    }
}
