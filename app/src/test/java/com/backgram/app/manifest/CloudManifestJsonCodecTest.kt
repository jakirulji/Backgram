package com.backgram.app.manifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudManifestJsonCodecTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private fun sample() = CloudManifest(
        revision = 2L,
        parentRevision = 1L,
        createdAtEpochMillis = 1_800_000_000_000L,
        folders = listOf(
            CloudFolder("folder-1", null, "বাংলা 📁", 10L, 20L),
            CloudFolder("folder-2", "folder-1", "Documents", 30L, 40L),
        ),
        files = listOf(
            CloudFile("empty-file", "folder-1", "খালি.txt", "text/plain", 0L, emptySha, 50L, emptyList()),
        ),
    )

    @Test fun roundTripPreservesUnicodeNullsAndLongValues() {
        val original = sample()
        val encoded = CloudManifestJsonCodec.encode(original)
        assertEquals(original, CloudManifestJsonCodec.decode(encoded))
        assertEquals(encoded, CloudManifestJsonCodec.encode(CloudManifestJsonCodec.decode(encoded)))
    }

    @Test fun roundTripPreservesChunkMetadata() {
        val chunkSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val fileSha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val manifest = CloudManifest(
            revision = 1L,
            parentRevision = null,
            createdAtEpochMillis = 1L,
            folders = emptyList(),
            files = listOf(
                CloudFile(
                    "file-1", null, "data.bin", null, 3L, fileSha, 2L,
                    listOf(CloudChunk(0, 0L, 3L, chunkSha, 99L, "telegram-file")),
                ),
            ),
        )
        assertEquals(manifest, CloudManifestJsonCodec.decode(CloudManifestJsonCodec.encode(manifest)))
    }

    @Test fun rejectsMalformedJson() {
        assertThrows(IllegalStateException::class.java) {
            CloudManifestJsonCodec.decode("{")
        }
    }

    @Test fun rejectsMissingRequiredField() {
        val json = """{"schemaVersion":1,"revision":1,"parentRevision":null,"createdAtEpochMillis":1,"folders":[]}"""
        assertThrows(IllegalArgumentException::class.java) { CloudManifestJsonCodec.decode(json) }
    }

    @Test fun rejectsUnknownFields() {
        val json = CloudManifestJsonCodec.encode(sample()).dropLast(1) + ""","unexpected":true}"""
        assertThrows(IllegalArgumentException::class.java) { CloudManifestJsonCodec.decode(json) }
    }

    @Test fun rejectsUnsupportedFutureSchema() {
        val json = CloudManifestJsonCodec.encode(sample()).replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":99")
        assertThrows(UnsupportedManifestSchemaException::class.java) { CloudManifestJsonCodec.decode(json) }
    }

    @Test fun rejectsFractionalAndOverflowingIntegers() {
        val fractional = CloudManifestJsonCodec.encode(sample()).replaceFirst("\"revision\":2", "\"revision\":2.5")
        assertThrows(IllegalArgumentException::class.java) { CloudManifestJsonCodec.decode(fractional) }
        val overflow = CloudManifestJsonCodec.encode(sample()).replaceFirst("\"revision\":2", "\"revision\":9223372036854775808")
        assertThrows(IllegalArgumentException::class.java) { CloudManifestJsonCodec.decode(overflow) }
    }
}
