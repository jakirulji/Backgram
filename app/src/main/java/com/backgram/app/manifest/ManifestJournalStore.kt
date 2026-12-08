package com.backgram.app.manifest

/**
 * Storage boundary for immutable journal events.
 *
 * Implementations must make append atomic: an identical entryId/payload is an idempotent
 * retry; the same entryId with different content or a second entry for an occupied revision
 * must fail. A successful append must be durable and visible to the next readAll call.
 *
 * Entries must not be physically removed until a separately verified snapshot compaction
 * protocol proves that the snapshot covers them on every supported recovery path.
 */
interface ManifestJournalStore {
    /** Atomically persists one entry, or safely accepts an identical retry. */
    fun append(entry: ManifestJournalEntry)

    /** Returns every retained event; callers validate and order by revision before replay. */
    fun readAll(): List<ManifestJournalEntry>
}

class ManifestJournalStoreException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
