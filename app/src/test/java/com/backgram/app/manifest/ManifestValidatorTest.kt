package com.backgram.app.manifest

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestValidatorTest {
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun validManifest() = CloudManifest(
        revision = 1L,
        parentRevision = null,
        createdAtEpochMillis = 100L,
        folders = listOf(CloudFolder("folder-root", null, "Documents", 10L, 20L)),
        files = listOf(
            CloudFile(
                id = "file-1",
                parentFolderId = "folder-root",
                name = "notes.txt",
                mimeType = "text/plain",
                sizeBytes = 5L,
                sha256 = hashA,
                modifiedAtEpochMillis = 30L,
                chunks = listOf(CloudChunk(0, 0L, 5L, hashB, 101L, "telegram-file-1")),
            ),
        ),
    )

    @Test
    fun acceptsValidManifest() {
        assertTrue(ManifestValidator.validate(validManifest()).isValid)
    }

    @Test
    fun rejectsMissingParentFolder() {
        val manifest = validManifest().copy(
            files = validManifest().files.map { it.copy(parentFolderId = "missing") },
        )
        assertFalse(ManifestValidator.validate(manifest).isValid)
    }

    @Test
    fun rejectsFolderCycle() {
        val manifest = validManifest().copy(
            folders = listOf(
                CloudFolder("a", "b", "A", 1L, 1L),
                CloudFolder("b", "a", "B", 1L, 1L),
            ),
        )
        assertTrue(ManifestValidator.validate(manifest).errors.any { it.contains("cycle") })
    }

    @Test
    fun rejectsChunkGapAndSizeMismatch() {
        val manifest = validManifest().copy(
            files = listOf(
                validManifest().files.single().copy(
                    chunks = listOf(CloudChunk(1, 2L, 2L, hashB, 101L, "telegram-file-1")),
                ),
            ),
        )
        val errors = ManifestValidator.validate(manifest).errors
        assertTrue(errors.any { it.contains("chunk index") })
        assertTrue(errors.any { it.contains("chunk offset") })
        assertTrue(errors.any { it.contains("file size") })
    }

    @Test
    fun acceptsEmptyFileWithStandardEmptyHash() {
        val manifest = validManifest().copy(
            files = listOf(
                validManifest().files.single().copy(
                    sizeBytes = 0L,
                    sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                    chunks = emptyList(),
                ),
            ),
        )
        assertTrue(ManifestValidator.validate(manifest).isValid)
    }
}
