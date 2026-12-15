package com.backgram.app.sync

import java.io.File

/**
 * Routes only unambiguous first-time transfers to the existing resumable transfer layer.
 * Updates are intentionally deferred until cloud file-version replacement is implemented.
 */
object SyncActionExecutor {
    fun execute(
        item: SyncPlanItem,
        upload: (LocalSyncFile) -> Unit,
        download: (CloudSyncFile) -> Unit,
    ): Boolean {
        return when (item.action) {
            SyncAction.UPLOAD_NEW -> {
                val local = item.local ?: return false
                upload(local)
                true
            }
            SyncAction.DOWNLOAD_NEW -> {
                val cloud = item.cloud ?: return false
                download(cloud)
                true
            }
            else -> false
        }
    }

    /** Queue safe local-only candidates; never dispatch updates, conflicts or deletions. */
    fun executeNewUploads(items: List<SyncPlanItem>, upload: (LocalSyncFile) -> Unit): Int {
        var queued = 0
        items.forEach { item ->
            val local = item.local
            if (item.action == SyncAction.UPLOAD_NEW && local != null) {
                upload(local)
                queued++
            }
        }
        return queued
    }

    /** Resolve a cloud-only file to its original virtual path without overwriting device data. */
    fun executeNewDownload(
        item: SyncPlanItem,
        destinationRoot: File,
        download: (CloudSyncFile, File) -> Unit,
    ): Boolean {
        if (item.action != SyncAction.DOWNLOAD_NEW) return false
        val cloud = item.cloud ?: return false
        val destination = SyncDownloadDestination.resolve(destinationRoot, item.relativePath)
        download(cloud, destination)
        return true
    }

    /** Queue all safe cloud-only files. A collision or invalid path skips only that item. */
    fun executeNewDownloads(
        items: List<SyncPlanItem>,
        destinationRoot: File,
        download: (CloudSyncFile, File) -> Unit,
    ): SyncDownloadQueueResult {
        var queued = 0
        val skipped = mutableListOf<String>()
        items.forEach { item ->
            if (item.action != SyncAction.DOWNLOAD_NEW) return@forEach
            val cloud = item.cloud
            if (cloud == null) {
                skipped += "${item.relativePath}: cloud record is missing"
                return@forEach
            }
            try {
                val destination = SyncDownloadDestination.resolve(destinationRoot, item.relativePath)
                download(cloud, destination)
                queued++
            } catch (error: Exception) {
                skipped += "${item.relativePath}: ${error.message ?: "could not prepare destination"}"
            }
        }
        return SyncDownloadQueueResult(queued, skipped)
    }

    fun isExecutable(item: SyncPlanItem): Boolean =
        (item.action == SyncAction.UPLOAD_NEW && item.local != null) ||
            (item.action == SyncAction.DOWNLOAD_NEW && item.cloud != null)
}

data class SyncDownloadQueueResult(val queued: Int, val skipped: List<String>)
