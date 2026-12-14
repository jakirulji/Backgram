package com.backgram.app.sync

import com.backgram.app.manifest.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncActionExecutorTest {
    private val local = LocalSyncFile("docs/new.txt", "/storage/docs/new.txt", 4, 1, "a".repeat(64))
    private val cloud = CloudSyncFile("docs/cloud.txt", CloudFile(
        id = "cloud-1", parentFolderId = null, name = "cloud.txt", mimeType = "text/plain",
        sizeBytes = 4, sha256 = "b".repeat(64), modifiedAtEpochMillis = 1, chunks = emptyList()
    ))

    @Test fun uploadNewDispatchesToResumableUploadGateway() {
        var uploaded: LocalSyncFile? = null
        val item = SyncPlanItem("docs/new.txt", SyncAction.UPLOAD_NEW, local = local, explanation = "new")
        assertTrue(SyncActionExecutor.execute(item, { uploaded = it }, {}))
        assertEquals(local, uploaded)
    }

    @Test fun downloadNewDispatchesToResumableDownloadGateway() {
        var downloaded: CloudSyncFile? = null
        val item = SyncPlanItem("docs/cloud.txt", SyncAction.DOWNLOAD_NEW, cloud = cloud, explanation = "new")
        assertTrue(SyncActionExecutor.execute(item, {}, { downloaded = it }))
        assertEquals(cloud, downloaded)
    }

    @Test fun updatesAndConflictsAreNeverAutomaticallyDispatched() {
        val update = SyncPlanItem("docs/a.txt", SyncAction.UPLOAD_UPDATE, local = local, cloud = cloud, explanation = "update")
        val conflict = SyncPlanItem("docs/a.txt", SyncAction.CONFLICT, local = local, cloud = cloud, explanation = "conflict")
        var calls = 0
        assertFalse(SyncActionExecutor.execute(update, { calls++ }, { calls++ }))
        assertFalse(SyncActionExecutor.execute(conflict, { calls++ }, { calls++ }))
        assertEquals(0, calls)
    }

    @Test fun missingPayloadCannotBeDispatched() {
        val invalid = SyncPlanItem("docs/a.txt", SyncAction.UPLOAD_NEW, explanation = "missing payload")
        assertFalse(SyncActionExecutor.execute(invalid, {}, {}))
    }
    @Test fun batchUploadQueuesOnlyNewLocalFiles() {
        val newA = SyncPlanItem("docs/a.txt", SyncAction.UPLOAD_NEW, local = local.copy(relativePath = "docs/a.txt"), explanation = "new")
        val newB = SyncPlanItem("docs/b.txt", SyncAction.UPLOAD_NEW, local = local.copy(relativePath = "docs/b.txt"), explanation = "new")
        val update = SyncPlanItem("docs/c.txt", SyncAction.UPLOAD_UPDATE, local = local, cloud = cloud, explanation = "update")
        val conflict = SyncPlanItem("docs/d.txt", SyncAction.CONFLICT, local = local, cloud = cloud, explanation = "conflict")
        val invalid = SyncPlanItem("docs/e.txt", SyncAction.UPLOAD_NEW, explanation = "missing")
        val uploaded = mutableListOf<LocalSyncFile>()
        val count = SyncActionExecutor.executeNewUploads(listOf(newA, newB, update, conflict, invalid)) { uploaded += it }
        assertEquals(2, count)
        assertEquals(listOf("docs/a.txt", "docs/b.txt"), uploaded.map { it.relativePath })
    }

}
