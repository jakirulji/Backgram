package com.backgram.app.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SyncBaselineStoreTest {
    @Test fun persistsBaselineAcrossInstances() {
        val directory = Files.createTempDirectory("backgram-sync").toFile()
        try {
            val file = File(directory, "baseline.json")
            val expected = listOf(SyncBaseline("docs/a.txt", "cloud-a", "a".repeat(64)))
            SyncBaselineStore(file).save(expected)
            assertEquals(expected, SyncBaselineStore(file).load())
        } finally { directory.deleteRecursively() }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidHash() {
        val directory = Files.createTempDirectory("backgram-sync-invalid").toFile()
        try { SyncBaselineStore(File(directory, "baseline.json")).save(listOf(SyncBaseline("a.txt", "id", "bad"))) }
        finally { directory.deleteRecursively() }
    }
}
