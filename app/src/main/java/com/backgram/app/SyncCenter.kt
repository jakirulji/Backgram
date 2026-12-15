package com.backgram.app

import android.os.Environment
import androidx.compose.ui.platform.LocalContext
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder
import com.backgram.app.sync.CloudSyncFile
import com.backgram.app.sync.LocalSyncScanner
import com.backgram.app.sync.SyncAction
import com.backgram.app.sync.SyncBaseline
import com.backgram.app.sync.SyncBaselineStore
import com.backgram.app.sync.SyncActionExecutor
import com.backgram.app.sync.SyncConflictResolver
import com.backgram.app.sync.SyncPlan
import com.backgram.app.sync.SyncPlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SyncCenter(
    hasAllFilesAccess: Boolean,
    cloudReady: Boolean,
    cloudFolders: List<CloudFolder>,
    cloudFiles: List<CloudFile>,
    onUploadLocal: (com.backgram.app.sync.LocalSyncFile) -> Unit,
    onReplaceCloudVersion: (com.backgram.app.sync.LocalSyncFile, CloudSyncFile) -> Unit,
    onReplaceDeviceVersion: (CloudSyncFile, com.backgram.app.sync.LocalSyncFile) -> Unit,
    onDownloadCloud: (CloudSyncFile, File) -> Unit,
) {
    var scanning by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<SyncPlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var queuedUploads by remember { mutableStateOf(0) }
    var queuedDownloads by remember { mutableStateOf(0) }
    var skippedDownloads by remember { mutableStateOf<List<String>>(emptyList()) }
    val context = LocalContext.current
    val baselineStore = remember(context) { SyncBaselineStore(File(context.filesDir, "backgram-sync-baselines.json")) }
    val scope = rememberCoroutineScope()

    Surface(color = Color(0xFF1A2521), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("TWO-WAY SYNC", color = Color(0xFF8CE0B5), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text("Compare device storage with Telegram Cloud", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Backgram hashes local files and compares them with the cloud catalogue. Missing files are never treated as deletion.",
                color = Color(0xFFA6B5AE), fontSize = 12.sp, lineHeight = 18.sp
            )
            Button(
                onClick = {
                    scanning = true
                    error = null
                    scope.launch {
                        try {
                            plan = withContext(Dispatchers.IO) {
                                val root = Environment.getExternalStorageDirectory()
                                val local = LocalSyncScanner.scan(root)
                                val cloud = cloudFiles.map { file ->
                                    CloudSyncFile(SyncPlanner.cloudRelativePath(file, cloudFolders), file)
                                }.filterNot { candidate ->
                                    candidate.relativePath.substringBefore('/').startsWith(".backgram-pending-")
                                }
                                val previous = baselineStore.load()
                                val result = SyncPlanner.plan(local, cloud, previous)
                                val matched = result.items.mapNotNull { item ->
                                    if (item.action == SyncAction.IN_SYNC && item.cloud != null) SyncBaseline(item.relativePath, item.cloud.file.id, item.cloud.file.sha256) else null
                                }
                                if (matched.isNotEmpty()) {
                                    val unchanged = previous.filter { old -> matched.none { it.relativePath == old.relativePath } }
                                    baselineStore.save(unchanged + matched)
                                }
                                result
                            }
                            queuedUploads = 0
                            queuedDownloads = 0
                            skippedDownloads = emptyList()
                        } catch (t: Throwable) {
                            error = t.message ?: "Sync analysis failed."
                        } finally {
                            scanning = false
                        }
                    }
                },
                enabled = hasAllFilesAccess && cloudReady && !scanning,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (scanning) CircularProgressIndicator(color = Color(0xFF101916), strokeWidth = 2.dp)
                else Text("Analyze changes")
            }
            if (!hasAllFilesAccess) Text("Grant All files access before scanning device storage.", color = Color(0xFFFFC36B), fontSize = 12.sp)
            if (!cloudReady) Text("Initialize or restore the Telegram Cloud catalogue first.", color = Color(0xFFFFC36B), fontSize = 12.sp)
            error?.let { Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp) }
            plan?.let { result ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Summary("Upload", result.uploadCount)
                    Summary("Download", result.downloadCount)
                    Summary("Conflict", result.conflictCount)
                    Summary("Matched", result.inSyncCount)
                }
                val safeUploadCount = result.items.count { it.action == SyncAction.UPLOAD_NEW && it.local != null }
                val safeDownloadCount = result.items.count { it.action == SyncAction.DOWNLOAD_NEW && it.cloud != null }
                if (safeUploadCount > 0) {
                    Button(onClick = {
                        queuedUploads = SyncActionExecutor.executeNewUploads(result.items, onUploadLocal)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("Queue all $safeUploadCount new uploads")
                    }
                }
                if (safeDownloadCount > 0) {
                    Button(
                        onClick = {
                            scope.launch {
                                val queue = withContext(Dispatchers.IO) {
                                    SyncActionExecutor.executeNewDownloads(
                                        result.items, Environment.getExternalStorageDirectory(), onDownloadCloud
                                    )
                                }
                                queuedDownloads += queue.queued
                                skippedDownloads = queue.skipped
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Queue all $safeDownloadCount new downloads") }
                }
                if (queuedUploads > 0) {
                    Text("$queuedUploads upload(s) saved to the persistent queue; transfers run one at a time.", color = Color(0xFF8CE0B5), fontSize = 11.sp)
                }
                if (queuedDownloads > 0) {
                    Text("$queuedDownloads download(s) queued in their original folder paths.", color = Color(0xFF8CE0B5), fontSize = 11.sp)
                }
                skippedDownloads.forEach { Text("Skipped: $it", color = Color(0xFFFFC36B), fontSize = 10.sp) }
                Text("REVIEW REQUIRED", color = Color(0xFF8CE0B5), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                result.items.take(30).forEach { item ->
                    Column(Modifier.fillMaxWidth().background(Color(0xFF24332D), RoundedCornerShape(10.dp)).padding(10.dp)) {
                        Text(item.relativePath, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(item.action.name.replace('_', ' '), color = actionColor(item.action), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(item.explanation, color = Color(0xFFA6B5AE), fontSize = 11.sp, lineHeight = 16.sp)
                        when (item.action) {
                            SyncAction.UPLOAD_NEW -> {
                                Button(onClick = {
                                    SyncActionExecutor.execute(item, onUploadLocal, {})
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Queue resumable upload")
                                }
                            }
                            SyncAction.DOWNLOAD_NEW -> {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            try {
                                                val queued = withContext(Dispatchers.IO) {
                                                    SyncActionExecutor.executeNewDownload(
                                                        item, Environment.getExternalStorageDirectory(), onDownloadCloud
                                                    )
                                                }
                                                if (queued) queuedDownloads++
                                            } catch (t: Throwable) {
                                                error = t.message ?: "Could not queue cloud download."
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Download to original folder") }
                            }
                            SyncAction.CONFLICT -> {
                                val local = item.local
                                val cloud = item.cloud
                                Text(
                                    "Choose a non-destructive resolution. Backgram saves a separately named copy; neither original is overwritten or deleted.",
                                    color = Color(0xFFFFC36B), fontSize = 10.sp, lineHeight = 14.sp
                                )
                                if (local != null && cloud != null) {
                                    Button(onClick = {
                                        try {
                                            SyncConflictResolver.keepLocalAsSeparateCloudCopy(local, onUploadLocal)
                                            queuedUploads++
                                        } catch (t: Throwable) {
                                            error = t.message ?: "Could not preserve the device copy."
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Keep device copy + save cloud copy separately")
                                    }
                                    Button(onClick = {
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    SyncConflictResolver.keepCloudAsSeparateDeviceCopy(
                                                        cloud, Environment.getExternalStorageDirectory(), onDownloadCloud
                                                    )
                                                }
                                                queuedDownloads++
                                            } catch (t: Throwable) {
                                                error = t.message ?: "Could not preserve the cloud copy."
                                            }
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Keep cloud copy + save device copy separately")
                                    }
                                    Button(onClick = {
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    SyncConflictResolver.keepCloudAsSeparateDeviceCopy(
                                                        cloud, Environment.getExternalStorageDirectory(), onDownloadCloud
                                                    )
                                                }
                                                SyncConflictResolver.keepLocalAsSeparateCloudCopy(local, onUploadLocal)
                                                queuedDownloads++
                                                queuedUploads++
                                            } catch (t: Throwable) {
                                                error = t.message ?: "Could not preserve both conflict copies."
                                            }
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Keep both copies")
                                    }
                                } else {
                                    Text("This is a missing-side or duplicate-cloud-path case. Restore or inspect the missing item manually; no automatic action is offered.",
                                        color = Color(0xFFFFC36B), fontSize = 10.sp)
                                }
                            }
                            SyncAction.UPLOAD_UPDATE -> {
                                val local = item.local
                                val cloud = item.cloud
                                Text(
                                    "The device copy changed. Upload it as the current cloud version; the previous cloud copy will be preserved in Backgram Versions.",
                                    color = Color(0xFFFFC36B), fontSize = 10.sp, lineHeight = 14.sp
                                )
                                if (local != null && cloud != null) {
                                    Button(onClick = {
                                        try {
                                            onReplaceCloudVersion(local, cloud)
                                            queuedUploads++
                                        } catch (t: Throwable) {
                                            error = t.message ?: "Could not queue versioned cloud replacement."
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Replace cloud version (keep old version)")
                                    }
                                }
                            }
                            SyncAction.DOWNLOAD_UPDATE -> {
                                Text(
                                    "The cloud copy changed. Replace the device copy only after the complete download passes SHA-256 verification. The previous device file is retained as a version backup.",
                                    color = Color(0xFFFFC36B), fontSize = 10.sp, lineHeight = 14.sp
                                )
                                val local = item.local
                                item.cloud?.let { cloud ->
                                    if (local != null) {
                                        Button(onClick = {
                                            try {
                                                onReplaceDeviceVersion(cloud, local)
                                                queuedDownloads++
                                            } catch (t: Throwable) {
                                                error = t.message ?: "Could not queue local version replacement."
                                            }
                                        }, modifier = Modifier.fillMaxWidth()) {
                                            Text("Replace device version (keep old version)")
                                        }
                                    }
                                    Button(onClick = {
                                        scope.launch {
                                            try {
                                                SyncConflictResolver.keepCloudAsSeparateDeviceCopy(
                                                    cloud, Environment.getExternalStorageDirectory(), onDownloadCloud
                                                )
                                                queuedDownloads++
                                            } catch (t: Throwable) {
                                                error = t.message ?: "Could not save cloud version separately."
                                            }
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Download cloud version as separate copy")
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                if (result.items.size > 30) Text("Showing first 30 of " + result.items.size + " entries.", color = Color(0xFFA6B5AE), fontSize = 11.sp)
                Text(
                    "New files use resumable transfers. Local changes can replace the cloud version only after a verified upload, with the previous cloud copy preserved in Backgram Versions. Cloud-side updates can replace the device copy after SHA-256 verification; the previous device version is retained. Missing-side cases never trigger deletion.",
                    color = Color(0xFFFFC36B), fontSize = 11.sp, lineHeight = 16.sp
                )
            }
        }
    }
}

@Composable
private fun Summary(label: String, count: Int) {
    Column {
        Text(count.toString(), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Color(0xFFA6B5AE), fontSize = 9.sp)
    }
}

private fun actionColor(action: SyncAction): Color = when (action) {
    SyncAction.IN_SYNC -> Color(0xFF8CE0B5)
    SyncAction.UPLOAD_NEW, SyncAction.UPLOAD_UPDATE -> Color(0xFF8BC7FF)
    SyncAction.DOWNLOAD_NEW, SyncAction.DOWNLOAD_UPDATE -> Color(0xFFBDA7FF)
    else -> Color(0xFFFFC36B)
}
