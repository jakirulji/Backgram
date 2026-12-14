package com.backgram.app.sync

import com.backgram.app.manifest.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPlannerTest {
    private fun local(hash: String) = LocalSyncFile("docs/a.txt", "/tmp/a.txt", 3, 1, hash)
    private fun cloud(hash: String) = CloudSyncFile("docs/a.txt", CloudFile(
        id = "cloud-a", parentFolderId = "folder-docs", name = "a.txt", mimeType = "text/plain",
        sizeBytes = 3, sha256 = hash, modifiedAtEpochMillis = 1, chunks = emptyList()
    ))
    private val baseline = SyncBaseline("docs/a.txt", "cloud-a", "base")

    @Test fun equalHashesAreInSync() {
        assertEquals(SyncAction.IN_SYNC, SyncPlanner.plan(listOf(local("same")), listOf(cloud("same"))).items.single().action)
    }
    @Test fun localOnlyFileUploads() {
        assertEquals(SyncAction.UPLOAD_NEW, SyncPlanner.plan(listOf(local("local")), emptyList()).items.single().action)
    }
    @Test fun cloudOnlyFileDownloads() {
        assertEquals(SyncAction.DOWNLOAD_NEW, SyncPlanner.plan(emptyList(), listOf(cloud("cloud"))).items.single().action)
    }
    @Test fun oneSidedChangesUseBaseline() {
        assertEquals(SyncAction.UPLOAD_UPDATE, SyncPlanner.plan(listOf(local("local-new")), listOf(cloud("base")), listOf(baseline)).items.single().action)
        assertEquals(SyncAction.DOWNLOAD_UPDATE, SyncPlanner.plan(listOf(local("base")), listOf(cloud("cloud-new")), listOf(baseline)).items.single().action)
    }
    @Test fun simultaneousChangesBecomeConflict() {
        assertEquals(SyncAction.CONFLICT, SyncPlanner.plan(listOf(local("local-new")), listOf(cloud("cloud-new")), listOf(baseline)).items.single().action)
    }
    @Test fun missingSideNeverBecomesDelete() {
        assertEquals(SyncAction.LOCAL_MISSING, SyncPlanner.plan(emptyList(), listOf(cloud("base")), listOf(baseline)).items.single().action)
        assertEquals(SyncAction.CLOUD_MISSING, SyncPlanner.plan(listOf(local("base")), emptyList(), listOf(baseline)).items.single().action)
    }
    @Test fun untrackedDifferentCopiesAreConflict() {
        assertEquals(SyncAction.CONFLICT, SyncPlanner.plan(listOf(local("local")), listOf(cloud("cloud"))).items.single().action)
    }
}
