package com.backgram.app.transfer

import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest

data class ChunkHashResult(
    val chunkSha256: List<String>,
    val fileSha256: String,
    val totalBytesRead: Long,
)

/**
 * Calculates per-chunk and whole-file SHA-256 values in one bounded-memory pass.
 * The input must start at byte zero and contain at least the planned file bytes.
 */
object ChunkHasher {
    fun hash(
        input: InputStream,
        chunks: List<ChunkDescriptor>,
        bufferSizeBytes: Int = DEFAULT_BUFFER_SIZE_BYTES,
    ): ChunkHashResult {
        require(bufferSizeBytes > 0) { "bufferSizeBytes must be positive" }
        validateChunkSequence(chunks)

        val fileDigest = MessageDigest.getInstance("SHA-256")
        val chunkHashes = ArrayList<String>(chunks.size)
        val buffer = ByteArray(bufferSizeBytes)
        var totalRead = 0L

        for (chunk in chunks) {
            val chunkDigest = MessageDigest.getInstance("SHA-256")
            var remaining = chunk.sizeBytes
            while (remaining > 0L) {
                val requested = minOf(buffer.size.toLong(), remaining).toInt()
                val count = input.read(buffer, 0, requested)
                if (count < 0) {
                    throw EOFException("Input ended before chunk ${chunk.index} was complete")
                }
                if (count == 0) {
                    val single = input.read()
                    if (single < 0) {
                        throw EOFException("Input ended before chunk ${chunk.index} was complete")
                    }
                    buffer[0] = single.toByte()
                    chunkDigest.update(buffer, 0, 1)
                    fileDigest.update(buffer, 0, 1)
                    remaining -= 1L
                    totalRead += 1L
                } else {
                    chunkDigest.update(buffer, 0, count)
                    fileDigest.update(buffer, 0, count)
                    remaining -= count.toLong()
                    totalRead += count.toLong()
                }
            }
            chunkHashes += chunkDigest.digest().toHex()
        }

        return ChunkHashResult(
            chunkSha256 = chunkHashes,
            fileSha256 = fileDigest.digest().toHex(),
            totalBytesRead = totalRead,
        )
    }

    private fun validateChunkSequence(chunks: List<ChunkDescriptor>) {
        var expectedOffset = 0L
        chunks.forEachIndexed { expectedIndex, chunk ->
            require(chunk.index == expectedIndex.toLong()) { "Chunk indices must start at zero and be contiguous" }
            require(chunk.offsetBytes == expectedOffset) { "Chunk offsets must be contiguous and start at zero" }
            expectedOffset = Math.addExact(expectedOffset, chunk.sizeBytes)
        }
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

    private const val DEFAULT_BUFFER_SIZE_BYTES = 64 * 1024
}
