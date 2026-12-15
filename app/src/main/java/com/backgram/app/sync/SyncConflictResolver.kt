package com.backgram.app.sync

import java.io.File

/**
 * Conflict copies are deliberately non-destructive: never replace either original.
 * The alternate name is deterministic so rescanning does not create endless variants.
 */
object SyncConflictResolver {
    fun alternateRelativePath(relativePath: String, label: String): String {
        val normalized = relativePath.replace('\\\\', '/')
        require(normalized.isNotBlank() && !normalized.startsWith('/') &&
            normalized.split('/').none { it.isBlank() || it == "." || it == ".." }) {
            "Conflict path must be a safe relative file path."
        }
        require(label.matches(Regex("[A-Za-z0-9 _-]{1,32}"))) { "Invalid conflict copy label." }
        val slash = normalized.lastIndexOf('/')
        val directory = if (slash >= 0) normalized.substring(0, slash + 1) else ""
        val name = normalized.substring(slash + 1)
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        return directory + "$stem ($label)$extension"
    }

    fun localAsCloudConflictCopy(local: LocalSyncFile, label: String = "device copy"): LocalSyncFile =
        local.copy(relativePath = alternateRelativePath(local.relativePath, label))

    fun cloudAsDeviceConflictCopy(cloud: CloudSyncFile, label: String = "cloud copy"): String =
        alternateRelativePath(cloud.relativePath, label)

    /** Resolve a conflict by preserving the chosen side as an additional copy, never overwriting. */
    fun keepLocalAsSeparateCloudCopy(
        local: LocalSyncFile,
        upload: (LocalSyncFile) -> Unit,
    ) {
        upload(localAsCloudConflictCopy(local))
    }

    fun keepCloudAsSeparateDeviceCopy(
        cloud: CloudSyncFile,
        destinationRoot: File,
        download: (CloudSyncFile, File) -> Unit,
    ) {
        val alternate = cloudAsDeviceConflictCopy(cloud)
        val destination = SyncDownloadDestination.resolve(destinationRoot, alternate)
        download(cloud, destination)
    }

    fun keepBoth(
        local: LocalSyncFile,
        cloud: CloudSyncFile,
        destinationRoot: File,
        upload: (LocalSyncFile) -> Unit,
        download: (CloudSyncFile, File) -> Unit,
    ) {
        keepLocalAsSeparateCloudCopy(local, upload)
        keepCloudAsSeparateDeviceCopy(cloud, destinationRoot, download)
    }
}
