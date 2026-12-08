package com.backgram.app.transfer

import java.io.ByteArrayInputStream
import java.io.EOFException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChunkHasherTest {
    @Test
    fun hashesChunksAndWholeFile() {
        val bytes = "hello world".toByteArray()
        val chunks = listOf(ChunkDescriptor(0L, 0L, 5L), ChunkDescriptor(1L, 5L, 6L))

        val result = ChunkHasher.hash(ByteArrayInputStream(bytes), chunks, bufferSizeBytes = 3)

        assertEquals(
            listOf(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                "045f13dd864bafaad0dd977ac971de549b090cb2836f061d0779b26dd9bb8f4b",
            ),
            result.chunkSha256,
        )
        assertEquals(
            "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
            result.fileSha256,
        )
        assertEquals(11L, result.totalBytesRead)
    }

    @Test
    fun emptyFileReturnsStandardEmptySha256() {
        val result = ChunkHasher.hash(ByteArrayInputStream(byteArrayOf()), emptyList())

        assertEquals(emptyList<String>(), result.chunkSha256)
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            result.fileSha256,
        )
        assertEquals(0L, result.totalBytesRead)
    }

    @Test
    fun truncatedInputFailsInsteadOfReturningPartialHash() {
        val chunks = listOf(ChunkDescriptor(0L, 0L, 5L))
        assertThrows(EOFException::class.java) {
            ChunkHasher.hash(ByteArrayInputStream(byteArrayOf(1, 2)), chunks)
        }
    }
}
