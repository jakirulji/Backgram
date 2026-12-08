package com.backgram.app.transfer

/**
 * Account- and runtime-specific upload constraints.
 *
 * Backgram deliberately does not hardcode Telegram's upload limit here. The
 * caller must supply a currently verified limit and a safety margin.
 */
data class ChunkPolicy(
    val maxUploadBytes: Long,
    val safetyMarginBytes: Long,
) {
    init {
        require(maxUploadBytes > 0L) { "maxUploadBytes must be positive" }
        require(safetyMarginBytes >= 0L) { "safetyMarginBytes cannot be negative" }
        require(safetyMarginBytes < maxUploadBytes) {
            "safetyMarginBytes must be smaller than maxUploadBytes"
        }
    }

    val usableChunkBytes: Long
        get() = maxUploadBytes - safetyMarginBytes
}

/** A byte range in the original file. sizeBytes is always greater than zero. */
data class ChunkDescriptor(
    val index: Long,
    val offsetBytes: Long,
    val sizeBytes: Long,
) {
    init {
        require(index >= 0L) { "index cannot be negative" }
        require(offsetBytes >= 0L) { "offsetBytes cannot be negative" }
        require(sizeBytes > 0L) { "sizeBytes must be positive" }
    }
}

/**
 * Produces deterministic, contiguous chunk ranges without reading file data.
 *
 * Empty files intentionally produce no chunks; their logical file record is
 * represented by the manifest layer. Hashing and transport are separate.
 */
object ChunkPlanner {
    fun plan(fileSizeBytes: Long, policy: ChunkPolicy): List<ChunkDescriptor> {
        require(fileSizeBytes >= 0L) { "fileSizeBytes cannot be negative" }
        if (fileSizeBytes == 0L) return emptyList()

        val chunkBytes = policy.usableChunkBytes
        val chunkCount = ((fileSizeBytes - 1L) / chunkBytes) + 1L
        require(chunkCount <= Int.MAX_VALUE.toLong()) {
            "File requires too many chunks for an in-memory plan"
        }

        return buildList(chunkCount.toInt()) {
            var offset = 0L
            var index = 0L
            while (offset < fileSizeBytes) {
                val remaining = fileSizeBytes - offset
                val size = minOf(chunkBytes, remaining)
                add(ChunkDescriptor(index = index, offsetBytes = offset, sizeBytes = size))
                offset += size
                index += 1L
            }
        }
    }
}
