package com.backgram.app.sync

import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder
import com.backgram.app.manifest.CloudManifest
import com.backgram.app.manifest.JournalOperationType
import com.backgram.app.manifest.ManifestJournalEntry
import com.backgram.app.manifest.ManifestJournalReplayer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Plans replacements as immutable manifest revisions. The old Telegram chunks remain
 * referenced by a versioned record; the replacement is promoted to the original path.
 */
object VersionedReplacementEngine {
    const val VERSIONS_FOLDER_NAME = "Backgram Versions"

    data class CloudReplacementPlan(
        val entries: List<ManifestJournalEntry>,
        val archivedFile: CloudFile,
        val replacementFile: CloudFile,
        val versionsFolder: CloudFolder,
    )

    fun planCloudReplacement(
        manifest: CloudManifest,
        oldFileId: String,
        replacement: CloudFile,
        now: Long,
        entryId: () -> String = { UUID.randomUUID().toString() },
        folderId: () -> String = { UUID.randomUUID().toString() },
    ): CloudReplacementPlan {
        require(now >= 0L) { "Replacement timestamp cannot be negative." }
        val old = manifest.files.singleOrNull { it.id == oldFileId }
            ?: throw IllegalArgumentException("The current cloud version no longer exists.")
        require(replacement.id != old.id) { "Replacement must have a new logical file ID." }
        require(replacement.name == old.name && replacement.parentFolderId == old.parentFolderId) {
            "Replacement must target the same virtual path as the current version."
        }
        require(replacement.sha256.matches(Regex("(?i)[a-f0-9]{64}")) && replacement.sizeBytes >= 0L) {
            "Replacement metadata is invalid."
        }
        require(replacement.chunks.map { it.index } == replacement.chunks.indices.toList()) {
            "Replacement chunks are not contiguous."
        }

        val existingFolder = manifest.folders.singleOrNull {
            it.parentFolderId == null && it.name == VERSIONS_FOLDER_NAME
        }
        val versionsFolder = existingFolder ?: CloudFolder(
            id = folderId(), parentFolderId = null, name = VERSIONS_FOLDER_NAME,
            createdAtEpochMillis = now, modifiedAtEpochMillis = now
        )
        require(manifest.files.none { it.id == versionsFolder.id } &&
            manifest.folders.none { it.id == versionsFolder.id || (it.parentFolderId == null && it.name == VERSIONS_FOLDER_NAME && it.id != versionsFolder.id) }) {
            "The versions folder identity is ambiguous."
        }

        val parentName = old.parentFolderId?.let { parentId ->
            manifest.folders.firstOrNull { it.id == parentId }?.name ?: "Unknown"
        } ?: "Root"
        val stamp = now.toString()
        val baseName = "$parentName - ${old.name} - $stamp"
        val occupied = manifest.files.map { it.name.lowercase() }.toMutableSet()
        var archiveName = baseName
        var suffix = 2
        while (!occupied.add(archiveName.lowercase())) {
            archiveName = "$baseName ($suffix)"
            suffix++
        }
        val archived = old.copy(
            parentFolderId = versionsFolder.id,
            name = archiveName,
            modifiedAtEpochMillis = maxOf(old.modifiedAtEpochMillis, now)
        )
        val promoted = replacement.copy(
            parentFolderId = old.parentFolderId,
            name = old.name,
            modifiedAtEpochMillis = maxOf(replacement.modifiedAtEpochMillis, now)
        )

        var revision = manifest.revision
        val entries = mutableListOf<ManifestJournalEntry>()
        fun append(operation: JournalOperationType, target: String, folder: CloudFolder? = null, file: CloudFile? = null) {
            val next = Math.addExact(revision, 1L)
            entries += ManifestJournalEntry(
                entryId = entryId(), baseRevision = revision, revision = next,
                createdAtEpochMillis = now, operation = operation, targetId = target,
                folder = folder, file = file
            )
            revision = next
        }
        if (existingFolder == null) append(JournalOperationType.UPSERT_FOLDER, versionsFolder.id, folder = versionsFolder)
        append(JournalOperationType.UPSERT_FILE, archived.id, file = archived)
        append(JournalOperationType.UPSERT_FILE, promoted.id, file = promoted)

        val replayed = ManifestJournalReplayer.replay(manifest, entries).manifest
        require(replayed.files.singleOrNull { it.id == old.id } == archived)
        require(replayed.files.singleOrNull { it.id == promoted.id } == promoted)
        return CloudReplacementPlan(entries, archived, promoted, versionsFolder)
    }

    /**
     * Promotes a fully downloaded and hash-verified temporary file. Existing destination
     * is first renamed into a sibling version file. If promotion fails, rollback is attempted.
     */
    fun replaceLocalFile(
        destination: File,
        verifiedTemporaryFile: File,
        expectedSha256: String,
        now: Long,
        expectedOriginalSha256: String? = null,
    ): File {
        require(destination.isFile || File(destination.parentFile, "${destination.name}.backgram-version-$now").isFile) {
            "The current device file and its version backup are both missing."
        }
        require(verifiedTemporaryFile.isFile && verifiedTemporaryFile != destination) {
            "The downloaded replacement temporary file is missing."
        }
        require(expectedSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Invalid expected SHA-256." }
        require(sha256(verifiedTemporaryFile).equals(expectedSha256, true)) {
            "Downloaded replacement failed SHA-256 verification."
        }
        require(now >= 0L)
        if (expectedOriginalSha256 != null) {
            require(expectedOriginalSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Invalid expected original SHA-256." }
        }
        val version = File(destination.parentFile, "${destination.name}.backgram-version-$now")
        val parent = destination.parentFile ?: throw IllegalStateException("Destination folder is unavailable.")
        val canonicalParent = parent.canonicalFile
        require(verifiedTemporaryFile.canonicalFile.parentFile == canonicalParent) {
            "Temporary replacement must be in the destination folder for an atomic rename."
        }
        require(destination.canonicalFile.parentFile == canonicalParent) { "Destination path is invalid." }
        require(!Files.isSymbolicLink(destination.toPath()) && !Files.isSymbolicLink(version.toPath())) {
            "Replacement paths cannot be symbolic links."
        }

        // Idempotent recovery: the same transfer session reuses its timestamped backup.
        if (destination.isFile && version.isFile) {
            require(sha256(destination).equals(expectedSha256, true)) {
                "A replacement backup exists but the canonical file is not the expected new version."
            }
            if (expectedOriginalSha256 != null) {
                require(sha256(version).equals(expectedOriginalSha256, true)) {
                    "The preserved device version changed after sync analysis."
                }
            }
            verifiedTemporaryFile.delete()
            return version
        }
        if (destination.isFile) {
            if (expectedOriginalSha256 != null) {
                require(sha256(destination).equals(expectedOriginalSha256, true)) {
                    "The device file changed after sync analysis; replacement was cancelled."
                }
            }
            Files.move(destination.toPath(), version.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } else {
            require(version.isFile) {
                "The current device file and its version backup are both missing."
            }
            if (expectedOriginalSha256 != null) {
                require(sha256(version).equals(expectedOriginalSha256, true)) {
                    "The preserved device version does not match the analysed original."
                }
            }
        }
        try {
            Files.move(verifiedTemporaryFile.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (failure: Throwable) {
            if (!destination.exists() && version.exists()) {
                runCatching { Files.move(version.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                    .onFailure { failure.addSuppressed(it) }
            }
            throw failure
        }
        return version
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
