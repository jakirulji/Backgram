package com.backgram.app.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChunkPlannerTest {
    private val policy = ChunkPolicy(maxUploadBytes = 1_000L, safetyMarginBytes = 100L)

    @Test
    fun emptyFileHasNoTransportChunks() {
        assertEquals(emptyList<ChunkDescriptor>(), ChunkPlanner.plan(0L, policy))
    }

    @Test
    fun fileSmallerThanUsableLimitHasOneChunk() {
        assertEquals(
            listOf(ChunkDescriptor(index = 0L, offsetBytes = 0L, sizeBytes = 500L)),
            ChunkPlanner.plan(500L, policy),
        )
    }

    @Test
    fun exactMultipleCreatesFullSizedChunks() {
        assertEquals(
            listOf(ChunkDescriptor(0L, 0L, 900L), ChunkDescriptor(1L, 900L, 900L)),
            ChunkPlanner.plan(1_800L, policy),
        )
    }

    @Test
    fun remainderBecomesFinalSmallerChunk() {
        assertEquals(
            listOf(ChunkDescriptor(0L, 0L, 900L), ChunkDescriptor(1L, 900L, 250L)),
            ChunkPlanner.plan(1_150L, policy),
        )
    }

    @Test
    fun negativeFileSizeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ChunkPlanner.plan(-1L, policy)
        }
    }

    @Test
    fun invalidPolicyIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ChunkPolicy(maxUploadBytes = 100L, safetyMarginBytes = 100L)
        }
    }
}
