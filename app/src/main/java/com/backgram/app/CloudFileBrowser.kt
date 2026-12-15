package com.backgram.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.backgram.app.cloud.CloudDirectoryIndex
import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder
import java.util.Locale

private val CloudBrowserPanel = Color(0xFF1A2521)
private val CloudBrowserMint = Color(0xFF8CE0B5)
private val CloudBrowserMuted = Color(0xFFA6B5AE)

@Composable
fun CloudFileBrowser(
    folders: List<CloudFolder>,
    files: List<CloudFile>,
    isWorking: Boolean,
    onCreateFolder: (String, String?) -> Unit,
    onDownload: (CloudFile) -> Unit,
    onDelete: (CloudFile) -> Unit
) {
    var currentFolderId by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var sortBySize by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var showCreateFolder by remember { mutableStateOf(false) }
    var selectedDelete by remember { mutableStateOf<CloudFile?>(null) }

    val breadcrumb = remember(currentFolderId, folders) {
        runCatching { CloudDirectoryIndex.breadcrumb(currentFolderId, folders) }.getOrDefault(emptyList())
    }
    val contents = remember(currentFolderId, folders, files, search, sortBySize) {
        CloudDirectoryIndex.contents(currentFolderId, folders, files, search).let { found ->
            if (sortBySize) found.copy(files = found.files.sortedByDescending { it.sizeBytes })
            else found
        }
    }

    LaunchedEffect(currentFolderId, breadcrumb) {
        if (currentFolderId != null && breadcrumb.isEmpty()) currentFolderId = null
    }

    selectedDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { selectedDelete = null },
            title = { Text("Delete from cloud?") },
            text = { Text("“${file.name}” and its Telegram messages will be permanently deleted. Your device copy will remain untouched.") },
            confirmButton = {
                TextButton(onClick = { selectedDelete = null; onDelete(file) }) { Text("Delete permanently") }
            },
            dismissButton = { TextButton(onClick = { selectedDelete = null }) { Text("Cancel") } }
        )
    }

    if (showCreateFolder) {
        AlertDialog(
            onDismissRequest = { showCreateFolder = false },
            title = { Text("New cloud folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newFolderName.isNotBlank() && !isWorking,
                    onClick = {
                        onCreateFolder(newFolderName, currentFolderId)
                        newFolderName = ""
                        showCreateFolder = false
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolder = false }) { Text("Cancel") } }
        )
    }

    Surface(color = CloudBrowserPanel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("MY CLOUD", color = CloudBrowserMint, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.weight(1f))
                Text("${folders.size} folders · ${files.size} files", color = CloudBrowserMuted, fontSize = 10.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { currentFolderId = null }, enabled = currentFolderId != null) { Text("Cloud root") }
                breadcrumb.forEach { folder ->
                    Text("/", color = CloudBrowserMuted, fontSize = 12.sp)
                    TextButton(onClick = { currentFolderId = folder.id }) { Text(folder.name, maxLines = 1) }
                }
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search this folder") },
                singleLine = true
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showCreateFolder = true }, enabled = !isWorking) { Text("+ New folder") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { sortBySize = !sortBySize }) {
                    Text(if (sortBySize) "Sort: size ↓" else "Sort: name")
                }
            }
            if (contents.folders.isEmpty() && contents.files.isEmpty()) {
                Text(
                    if (search.isBlank()) "This folder is empty. Create a folder or upload files from the device."
                    else "No matching items in this folder.",
                    color = CloudBrowserMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
            }
            contents.folders.forEach { folder ->
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color(0xFF101916), RoundedCornerShape(12.dp))
                        .clickable(enabled = !isWorking) { currentFolderId = folder.id }
                        .padding(horizontal = 12.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("▰", color = CloudBrowserMint, fontSize = 17.sp)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(folder.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Folder · ${folders.count { it.parentFolderId == folder.id }} subfolders · ${files.count { it.parentFolderId == folder.id }} files",
                            color = CloudBrowserMuted, fontSize = 10.sp)
                    }
                    Text("›", color = CloudBrowserMuted, fontSize = 22.sp)
                }
            }
            contents.files.forEach { file ->
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color(0xFF101916), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(fileIcon(file), color = CloudBrowserMint, fontSize = 17.sp)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(file.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("${formatCloudSize(file.sizeBytes)} · SHA-256 verified", color = CloudBrowserMuted, fontSize = 10.sp)
                    }
                    TextButton(onClick = { onDownload(file) }, enabled = !isWorking) { Text("Save") }
                    TextButton(onClick = { selectedDelete = file }, enabled = !isWorking) { Text("⋮") }
                }
            }
        }
    }
}

private fun fileIcon(file: CloudFile): String {
    val mime = file.mimeType.orEmpty().lowercase(Locale.ROOT)
    return when {
        mime.startsWith("image/") -> "▧"
        mime.startsWith("video/") -> "▶"
        mime.startsWith("audio/") -> "♫"
        mime.contains("pdf") || file.name.endsWith(".pdf", true) -> "▤"
        else -> "▣"
    }
}

private fun formatCloudSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    do { value /= 1024.0; unit++ } while (value >= 1024.0 && unit < units.lastIndex)
    return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
}
