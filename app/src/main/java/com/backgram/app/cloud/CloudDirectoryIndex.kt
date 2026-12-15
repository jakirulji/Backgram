package com.backgram.app.cloud

import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder

/** Safe, manifest-backed directory projection for the virtual cloud browser. */
object CloudDirectoryIndex {
    data class Contents(val folders: List<CloudFolder>, val files: List<CloudFile>)

    fun contents(
        parentFolderId: String?,
        folders: List<CloudFolder>,
        files: List<CloudFile>,
        query: String = ""
    ): Contents {
        val normalized = query.trim()
        val childFolders = folders.asSequence()
            .filter { it.parentFolderId == parentFolderId }
            .filter { normalized.isEmpty() || it.name.contains(normalized, ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
            .toList()
        val childFiles = files.asSequence()
            .filter { it.parentFolderId == parentFolderId }
            .filter { normalized.isEmpty() || it.name.contains(normalized, ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
            .toList()
        return Contents(childFolders, childFiles)
    }

    /** Returns root-to-current order; malformed or cyclic ancestry is rejected, never looped. */
    fun breadcrumb(currentId: String?, folders: List<CloudFolder>): List<CloudFolder> {
        if (currentId == null) return emptyList()
        val byId = folders.associateBy { it.id }
        val seen = mutableSetOf<String>()
        val reversed = mutableListOf<CloudFolder>()
        var cursor: String? = currentId
        while (cursor != null) {
            require(seen.add(cursor)) { "Cloud folder hierarchy contains a cycle." }
            val folder = byId[cursor] ?: throw IllegalArgumentException("Cloud folder no longer exists.")
            reversed += folder
            cursor = folder.parentFolderId
        }
        return reversed.asReversed()
    }

    fun requireValidFolderName(rawName: String): String {
        val name = rawName.trim()
        require(name.isNotEmpty() && name != "." && name != ".." &&
            name.length <= 255 && '/' !in name && '\\' !in name) {
            "Enter a valid folder name (1–255 characters, without path separators)."
        }
        return name
    }
}
