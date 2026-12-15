package com.backgram.app.sync

import com.backgram.app.manifest.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VersionedReplacementEngineTest {
    private val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private val changedSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

    private fun manifest(): CloudManifest {
        val folder = CloudFolder("docs", null, "Docs", 1L, 1L)
        val old = CloudFile("old-id", "docs", "notes.txt", "text/plain", 0L, emptySha, 2L, emptyList())
        return CloudManifest(1, 1L, null, 1L, listOf(folder), listOf(old))
    }

    @Test fun cloudReplacementArchivesOldChunksAndPromotesNewIdentity() {
        val current = manifest()
        val replacement = CloudFile("new-id", "docs", "notes.txt", "text/plain", 0L, emptySha, 3L, emptyList())
        var entryNumber = 0
        val plan = VersionedReplacementEngine.planCloudReplacement(
            current, "old-id", replacement, 100L, entryId = { "e${entryNumber++}" }, folderId = { "versions" }
        )
        val updated = ManifestJournalReplayer.replay(current, plan.entries).manifest
        assertEquals(4L, updated.revision)
        assertEquals("Backgram Versions", plan.versionsFolder.name)
        assertEquals("versions", updated.files.single { it.id == "old-id" }.parentFolderId)
        assertEquals("notes.txt", updated.files.single { it.id == "new-id" }.name)
        assertEquals(emptySha, updated.files.single { it.id == "old-id" }.sha256)
        assertEquals(2, updated.files.size)
    }

    @Test fun localReplacementKeepsOldFileAsVersionAndPromotesVerifiedTemp() {
        val directory = Files.createTempDirectory("version-replacement").toFile()
        try {
            val destination = File(directory, "notes.txt").apply { writeText("old") }
            val replacement = File(directory, ".notes.pending").apply { writeText("new") }
            // Calculate the expected digest in-test to avoid a fixture tied to implementation internals.
            val expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
            val version = VersionedReplacementEngine.replaceLocalFile(destination, replacement, expected, 123L)
            assertEquals("old", version.readText())
            assertEquals("new", destination.readText())
            assertFalse(replacement.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun invalidDownloadedHashDoesNotTouchCurrentFile() {
        val directory = Files.createTempDirectory("version-replacement").toFile()
        try {
            val destination = File(directory, "notes.txt").apply { writeText("old") }
            val replacement = File(directory, ".notes.pending").apply { writeText("new") }
            assertThrows(IllegalArgumentException::class.java) {
                VersionedReplacementEngine.replaceLocalFile(destination, replacement, changedSha, 123L)
            }
            assertEquals("old", destination.readText())
            assertEquals("new", replacement.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun refusesToReplaceDeviceFileChangedAfterAnalysis() {
        val directory = Files.createTempDirectory("version-replacement-stale-local").toFile()
        try {
            val destination = File(directory, "notes.txt").apply { writeText("newer local edit") }
            val replacement = File(directory, ".notes.pending").apply { writeText("cloud version") }
            val cloudHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest("cloud version".toByteArray()).joinToString("") { "%02x".format(it) }
            val staleHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest("old analysed content".toByteArray()).joinToString("") { "%02x".format(it) }
            assertThrows(IllegalArgumentException::class.java) {
                VersionedReplacementEngine.replaceLocalFile(destination, replacement, cloudHash, 123L, staleHash)
            }
            assertEquals("newer local edit", destination.readText())
            assertEquals("cloud version", replacement.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun refusesToOverwriteAnExistingVersionBackup() {
        val directory = Files.createTempDirectory("version-replacement").toFile()
        try {
            val destination = File(directory, "notes.txt").apply { writeText("old") }
            File(directory, "notes.txt.backgram-version-123").writeText("previous backup")
            val replacement = File(directory, ".notes.pending").apply { writeText("new") }
            val expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
            assertThrows(IllegalArgumentException::class.java) {
                VersionedReplacementEngine.replaceLocalFile(destination, replacement, expected, 123L)
            }
            assertEquals("old", destination.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun resumesPromotionWhenPreviousFileWasAlreadyMovedToVersionBackup() {
        val directory = Files.createTempDirectory("version-replacement-recovery").toFile()
        try {
            val destination = File(directory, "notes.txt")
            val version = File(directory, "notes.txt.backgram-version-123").apply { writeText("old") }
            val replacement = File(directory, ".notes.pending").apply { writeText("new") }
            val expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
            val original = java.security.MessageDigest.getInstance("SHA-256")
                .digest("old".toByteArray()).joinToString("") { "%02x".format(it) }
            val recovered = VersionedReplacementEngine.replaceLocalFile(destination, replacement, expected, 123L, original)
            assertEquals(version, recovered)
            assertEquals("old", version.readText())
            assertEquals("new", destination.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun repeatedPromotionAfterSuccessfulRenameIsIdempotent() {
        val directory = Files.createTempDirectory("version-replacement-idempotent").toFile()
        try {
            val destination = File(directory, "notes.txt").apply { writeText("old") }
            val replacement = File(directory, ".notes.pending").apply { writeText("new") }
            val expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
            val first = VersionedReplacementEngine.replaceLocalFile(destination, replacement, expected, 123L)
            val retryTemp = File(directory, ".notes.retry").apply { writeText("new") }
            val second = VersionedReplacementEngine.replaceLocalFile(destination, retryTemp, expected, 123L)
            assertEquals(first, second)
            assertEquals("old", second.readText())
            assertEquals("new", destination.readText())
            assertFalse(retryTemp.exists())
        } finally { directory.deleteRecursively() }
    }

}
