package com.backgram.app.sync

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

    fun isExecutable(item: SyncPlanItem): Boolean =
        (item.action == SyncAction.UPLOAD_NEW && item.local != null) ||
            (item.action == SyncAction.DOWNLOAD_NEW && item.cloud != null)
}
