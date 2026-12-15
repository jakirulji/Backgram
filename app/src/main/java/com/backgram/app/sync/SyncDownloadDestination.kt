package com.backgram.app.sync

import java.io.File
import java.nio.file.Files

/**
 * Builds a destination from a normalized cloud-relative path.
 * Existing files, path traversal and symlinked path components are rejected.
 */
object SyncDownloadDestination {
    fun resolve(root: File, relativePath: String): File {
        require(root.exists() && root.isDirectory) { "Sync download root is not an accessible directory." }
        val canonicalRoot = root.canonicalFile
        val normalized = relativePath.replace('\\', '/')
        require(
            normalized.isNotBlank() &&
                !normalized.startsWith('/') &&
                !normalized.endsWith('/') &&
                normalized.split('/').none { it.isBlank() || it == "." || it == ".." }
        ) { "Cloud path is not a safe relative file path." }

        val segments = normalized.split('/')
        var parent = canonicalRoot
        segments.dropLast(1).forEach { segment ->
            val next = File(parent, segment)
            require(!Files.isSymbolicLink(next.toPath())) { "A destination folder is a symbolic link." }
            if (!next.exists()) {
                require(next.mkdir()) { "Could not create destination folder: $segment" }
            }
            require(next.isDirectory) { "A file blocks destination folder: $segment" }
            val canonical = next.canonicalFile
            require(canonical.path.startsWith(canonicalRoot.path + File.separator)) {
                "Cloud path escapes the sync root."
            }
            require(canonical.parentFile == parent.canonicalFile) {
                "A destination folder resolves outside its expected parent."
            }
            parent = canonical
        }

        val destination = File(parent, segments.last())
        require(!Files.isSymbolicLink(destination.toPath())) { "Destination is a symbolic link." }
        require(!destination.exists()) { "A device item already exists at this cloud path; it will not be overwritten." }
        require(destination.canonicalFile.parentFile == parent.canonicalFile) {
            "Cloud path escapes the sync root."
        }
        return destination
    }
}
