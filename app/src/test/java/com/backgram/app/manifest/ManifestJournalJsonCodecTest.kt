package com.backgram.app.manifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ManifestJournalJsonCodecTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private fun sample() = ManifestJournalEntry(
        entryId = "entry-2",
        baseRevision = 1L,
        revision = 2L,
        createdAtEpochMillis = 1_800_000_000_000L,
        operation = JournalOperationType.UPSERT_FILE,
        targetId = "file-1",
        file = CloudFile(
            id = "file-1", parentFolderId = null, name = "বাংলা 📄.txt",
            mimeType = "text/plain", sizeBytes = 0L, sha256 = emptySha,
            modifiedAtEpochMillis = 1_700_000_000_000L, chunks = emptyList(),
        ),
    )

    @Test fun roundTripPreservesUnicodeAndLongValues() {
        val entry = sample()
        val encoded = ManifestJournalJsonCodec.encode(entry)
        assertEquals(entry, ManifestJournalJsonCodec.decode(encoded))
        assertEquals(encoded, ManifestJournalJsonCodec.encode(ManifestJournalJsonCodec.decode(encoded)))
    }

    @Test fun roundTripPreservesFolderAndChunkPayloads() {
        val chunkHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val fileHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val entry = ManifestJournalEntry(
            "e2", 1L, 2L, 3L, JournalOperationType.UPSERT_FILE, "f",
            file = CloudFile("f", null, "x.bin", null, 3L, fileHash, 3L,
                listOf(CloudChunk(0, 0L, 3L, chunkHash, 4L, "tg-file"))),
        )
        assertEquals(entry, ManifestJournalJsonCodec.decode(ManifestJournalJsonCodec.encode(entry)))
        val folderEntry = ManifestJournalEntry(
            "e3", 2L, 3L, 4L, JournalOperationType.UPSERT_FOLDER, "folder",
            folder = CloudFolder("folder", null, "Folder", 1L, 2L),
        )
        assertEquals(folderEntry, ManifestJournalJsonCodec.decode(ManifestJournalJsonCodec.encode(folderEntry)))
    }

    @Test fun roundTripPreservesDeleteEntryNullPayloads() {
        val entry = ManifestJournalEntry("e2", 1L, 2L, 3L, JournalOperationType.DELETE_FILE, "file")
        assertEquals(entry, ManifestJournalJsonCodec.decode(ManifestJournalJsonCodec.encode(entry)))
    }

    @Test fun rejectsMalformedJsonAndUnknownFields() {
        assertThrows(RuntimeException::class.java) { ManifestJournalJsonCodec.decode("{") }
        val json = ManifestJournalJsonCodec.encode(sample()).dropLast(1) + ""","surprise":true}"""
        assertThrows(IllegalArgumentException::class.java) { ManifestJournalJsonCodec.decode(json) }
    }

    @Test fun rejectsFractionalOverflowAndUnknownOperation() {
        val encoded = ManifestJournalJsonCodec.encode(sample())
        assertThrows(IllegalArgumentException::class.java) {
            ManifestJournalJsonCodec.decode(encoded.replaceFirst("\"revision\":2", "\"revision\":2.5"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestJournalJsonCodec.decode(encoded.replaceFirst("\"revision\":2", "\"revision\":9223372036854775808"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestJournalJsonCodec.decode(encoded.replaceFirst("UPSERT_FILE", "UNKNOWN"))
        }
    }

    @Test fun rejectsPayloadThatDoesNotMatchOperation() {
        val bad = sample().copy(operation = JournalOperationType.DELETE_FILE)
        assertThrows(JournalReplayException::class.java) { ManifestJournalJsonCodec.encode(bad) }
    }
}
