package com.backgram.app

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

private val BrowserPanel = Color(0xFF1A2521)
private val BrowserMint = Color(0xFF8CE0B5)
private val BrowserMuted = Color(0xFFA6B5AE)

@Composable
internal fun DeviceFileBrowser(hasAllFilesAccess: Boolean, onGrantAccess: () -> Unit, onOpenFile: (File) -> Unit) {
    var currentDirectory by remember { mutableStateOf(Environment.getExternalStorageDirectory()) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var refreshToken by remember { mutableStateOf(0) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var newFolderName by remember { mutableStateOf("") }
    var operationMessage by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var showTrashManager by remember { mutableStateOf(false) }
    var showRetentionDialog by remember { mutableStateOf(false) }
    var trashRetentionDays by remember { mutableStateOf(0) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var moveDestination by remember { mutableStateOf("") }
    var showCopyDialog by remember { mutableStateOf(false) }
    var copyDestination by remember { mutableStateOf("") }
    var trashEntries by remember { mutableStateOf<List<TrashEntry>>(emptyList()) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var copyInProgress by remember { mutableStateOf(false) }
    var copyProgressBytes by remember { mutableStateOf(0L) }
    var copyTotalBytes by remember { mutableStateOf(0L) }
    var copyJob by remember { mutableStateOf<Job?>(null) }
    val context = LocalContext.current
    val trashStore = remember(context) { DurableTrashStore(context) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(trashStore) {
        val recovered = withContext(Dispatchers.IO) {
            runCatching {
                val safeRoot = Environment.getExternalStorageDirectory().canonicalFile
                trashRetentionDays = trashStore.retentionDays()
                trashStore.purgeExpired(safeRoot)
                trashStore.recover(safeRoot)
            }
        }
        recovered.onSuccess { trashEntries = it }
            .onFailure { operationMessage = it.message ?: "Could not load Backgram Trash." }
    }

    LaunchedEffect(currentDirectory, hasAllFilesAccess, refreshToken) {
        if (!hasAllFilesAccess) {
            entries = emptyList()
            error = null
        } else {
            loading = true
            error = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    require(currentDirectory.exists() && currentDirectory.isDirectory) {
                        "This folder is no longer available."
                    }
                    val canonicalParent = currentDirectory.canonicalFile
                    val children = currentDirectory.listFiles()
                        ?: throw SecurityException("Android could not read this folder.")
                    children.filter { child ->
                        !child.name.startsWith(".backgram-trash-") &&
                            !child.name.startsWith(".backgram-copy-") &&
                            runCatching { child.canonicalFile.parentFile == canonicalParent }.getOrDefault(false)
                    }.sortedWith(
                        compareBy<File> { !it.isDirectory }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                    )
                }
            }
            result.onSuccess { entries = it }
                .onFailure { error = it.message ?: "Unable to read this folder." }
            loading = false
        }
    }

    val root = remember { Environment.getExternalStorageDirectory().canonicalFile }
    val visibleEntries = entries.filter { it.name.contains(search.trim(), ignoreCase = true) }

    Surface(color = BrowserPanel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("DEVICE FILES", color = BrowserMint, fontSize = 11.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text("Browse shared storage", color = Color.White, fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold)
            if (!hasAllFilesAccess) {
                Text("Grant Android's All files access permission to browse shared storage.",
                    color = BrowserMuted, fontSize = 12.sp, lineHeight = 18.sp)
                Button(onClick = onGrantAccess, modifier = Modifier.fillMaxWidth()) {
                    Text("Grant storage access")
                }
            } else {
                Text(
                    currentDirectory.absolutePath.removePrefix(root.absolutePath).ifBlank { "Internal storage" },
                    color = BrowserMuted, fontSize = 11.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            currentDirectory.parentFile?.let { parent ->
                                if (parent.canonicalFile.path.startsWith(root.path)) currentDirectory = parent
                            }
                        },
                        enabled = currentDirectory.canonicalFile != root
                    ) { Text("← Back") }
                    TextButton(onClick = { currentDirectory = root; search = "" }) { Text("Storage root") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { refreshToken++ }) { Text("Refresh") }
                }
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("New folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        val name = newFolderName.trim()
                        val valid = name.isNotEmpty() && name != "." && name != ".." &&
                            !name.contains('/') && !name.contains('\\') &&
                            name.none { it.code < 32 } && name.length <= 255
                        if (!valid) {
                            operationMessage = "Enter a valid folder name (1–255 characters)."
                        } else {
                            val destination = File(currentDirectory, name)
                            val created = runCatching {
                                require(destination.canonicalFile.parentFile == currentDirectory.canonicalFile) {
                                    "Invalid folder path."
                                }
                                if (destination.exists()) false else destination.mkdir()
                            }.getOrElse {
                                operationMessage = it.message ?: "Could not create folder."
                                false
                            }
                            if (created) {
                                operationMessage = "Folder created."
                                newFolderName = ""
                                refreshToken++
                            } else if (operationMessage == null) {
                                operationMessage = "A file or folder with this name already exists, or creation failed."
                            }
                        }
                    }, enabled = newFolderName.isNotBlank()) { Text("Create folder") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        selectedPaths = if (selectedPaths.size == visibleEntries.size) emptySet()
                            else visibleEntries.map { it.absolutePath }.toSet()
                    }, enabled = visibleEntries.isNotEmpty()) {
                        Text(if (selectedPaths.size == visibleEntries.size && visibleEntries.isNotEmpty()) "Clear" else "Select all")
                    }
                }
                if (selectedPaths.size == 1) {
                    val selectedFile = entries.firstOrNull { it.absolutePath in selectedPaths }
                    if (selectedFile != null && selectedFile.isDirectory) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                renameTarget = selectedFile
                                renameValue = selectedFile.name
                            }) { Text("Rename folder") }
                        }
                    }
                    if (selectedFile != null && selectedFile.isFile) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onOpenFile(selectedFile) }) { Text("Open") }
                            TextButton(onClick = {
                                renameTarget = selectedFile
                                renameValue = selectedFile.name
                            }) { Text("Rename") }
                            TextButton(onClick = {
                                val source = selectedFile
                                val base = source.nameWithoutExtension
                                val ext = source.extension
                                var suffix = 1
                                var destination = File(source.parentFile, base + "_copy" + if (ext.isBlank()) "" else "." + ext)
                                while (destination.exists()) {
                                    suffix++
                                    destination = File(source.parentFile, base + "_copy_" + suffix + if (ext.isBlank()) "" else "." + ext)
                                }
                                scope.launch {
                                    val copied = withContext(Dispatchers.IO) {
                                        runCatching {
                                            require(source.exists() && source.isFile) { "The selected file is unavailable." }
                                            source.copyTo(destination, overwrite = false)
                                        }
                                    }
                                    copied.onSuccess {
                                        operationMessage = "Copied as " + destination.name
                                        selectedPaths = emptySet()
                                        refreshToken++
                                    }.onFailure { operationMessage = it.message ?: "Copy failed." }
                                }
                            }) { Text("Copy") }
                        }
                    }
                }
                if (selectedPaths.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${selectedPaths.size} selected", color = BrowserMint, fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            copyDestination = currentDirectory.canonicalPath
                            showCopyDialog = true
                        }) { Text("Copy") }
                        TextButton(onClick = {
                            moveDestination = currentDirectory.canonicalPath
                            showMoveDialog = true
                        }) { Text("Move") }
                        TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                        TextButton(onClick = { selectedPaths = emptySet() }) { Text("Clear selection") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Backgram Trash • ${trashEntries.size} item(s)", color = BrowserMint, fontSize = 11.sp)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { showTrashManager = true }) { Text("Manage") }
                    TextButton(onClick = { showRetentionDialog = true }) { Text("Retention") }
                    TextButton(onClick = { confirmEmptyTrash = true }, enabled = trashEntries.isNotEmpty()) { Text("Empty") }
                }
                operationMessage?.let { message ->
                    Text(message, color = BrowserMuted, fontSize = 11.sp)
                }
                if (copyInProgress) {
                    val fraction = if (copyTotalBytes > 0L) (copyProgressBytes.toFloat() / copyTotalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Text("Copying… " + formatBytes(copyProgressBytes) + " / " + formatBytes(copyTotalBytes), color = BrowserMint, fontSize = 11.sp)
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = BrowserMint)
                    TextButton(onClick = { copyJob?.cancel() }) { Text("Cancel copy") }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search this folder") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = BrowserMint, modifier = Modifier.height(18.dp), strokeWidth = 2.dp)
                        Text("  Loading folder…", color = BrowserMuted, fontSize = 12.sp)
                    }
                }
                error?.let { Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp) }
                if (!loading && error == null && visibleEntries.isEmpty()) {
                    Text(if (search.isBlank()) "This folder is empty." else "No matching items.",
                        color = BrowserMuted, fontSize = 12.sp)
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(visibleEntries, key = { it.absolutePath }) { file ->
                        val selected = file.absolutePath in selectedPaths
                        Column(
                            Modifier.fillMaxWidth()
                                .background(if (selected) Color(0xFF29463B) else Color.Transparent,
                                    RoundedCornerShape(10.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (selectedPaths.isNotEmpty()) {
                                            selectedPaths = if (selected) selectedPaths - file.absolutePath
                                                else selectedPaths + file.absolutePath
                                        } else if (file.isDirectory) {
                                            currentDirectory = file
                                            search = ""
                                            selectedPaths = emptySet()
                                        }
                                    },
                                    onLongClick = {
                                        selectedPaths = if (selected) selectedPaths - file.absolutePath
                                            else selectedPaths + file.absolutePath
                                    }
                                )
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (file.isDirectory) "▰" else "▤",
                                    color = BrowserMint, fontSize = 16.sp)
                                Text(file.name, Modifier.padding(start = 10.dp).weight(1f),
                                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                if (file.isDirectory && selectedPaths.isEmpty()) Text("Open ›", color = BrowserMint, fontSize = 11.sp)
                            }
                            Text(
                                if (file.isDirectory) "Folder"
                                else "${formatBytes(file.length())}  •  ${file.extension.ifBlank { "File" }}",
                                Modifier.padding(start = 26.dp), color = BrowserMuted, fontSize = 10.sp
                            )
                        }
                    }
                }
                Text("Showing this folder only. Protected Android app-data locations remain restricted by Android.",
                    color = BrowserMuted, fontSize = 10.sp, lineHeight = 15.sp)
            }
        }
    }
    if (showCopyDialog) {
        DestinationFolderPickerDialog(
            title = "Copy selected items",
            root = root,
            initialDirectory = currentDirectory,
            actionLabel = "Copy here",
            onDismiss = { showCopyDialog = false },
            onChoose = { destination ->
                val targets = entries.filter { it.absolutePath in selectedPaths }
                showCopyDialog = false
                scope.launch {
                    if (copyInProgress) return@launch
                    copyInProgress = true
                    copyProgressBytes = 0L
                    copyTotalBytes = 0L
                    val thisJob = currentCoroutineContext()[Job]
                    copyJob = thisJob
                    try {
                        copyTotalBytes = withContext(Dispatchers.IO) { targets.sumOf { measureCopyBytes(it, root) } }
                        withContext(Dispatchers.IO) {
                            cleanupOrphanCopyStaging(destination)
                            val safeDestination = destination.canonicalFile
                            require(safeDestination.isDirectory) { "Destination folder does not exist." }
                            val rootPath = root.canonicalPath
                            require(safeDestination.path == rootPath || safeDestination.path.startsWith(rootPath + File.separator)) { "Destination must be inside shared storage." }
                            targets.forEach { source ->
                                ensureActive()
                                require(source.exists()) { "Item no longer exists: " + source.name }
                                val sourcePath = source.canonicalFile
                                require(sourcePath.parentFile == currentDirectory.canonicalFile) { "Selected item is outside the current folder." }
                                require(sourcePath != safeDestination && !safeDestination.path.startsWith(sourcePath.path + File.separator)) { "A folder cannot be copied into itself or one of its descendants." }
                                val target = File(safeDestination, source.name)
                                require(!target.exists()) { "Destination already contains: " + source.name }
                                copyEntrySafely(source, target, root, { copied -> copyProgressBytes += copied }, { thisJob?.isActive != true })
                            }
                        }
                        operationMessage = targets.size.toString() + " item(s) copied."
                        selectedPaths = emptySet()
                        refreshToken++
                    } catch (cancelled: CancellationException) {
                        operationMessage = "Copy cancelled. Incomplete temporary data was removed."
                        throw cancelled
                    } catch (failure: Throwable) {
                        operationMessage = failure.message ?: "Copy failed. Incomplete temporary copies were cleaned up where possible."
                    } finally {
                        copyInProgress = false
                        copyJob = null
                    }
                }
            }
        )
    }

    if (showMoveDialog) {
        DestinationFolderPickerDialog(
            title = "Move selected items",
            root = root,
            initialDirectory = currentDirectory,
            actionLabel = "Move here",
            onDismiss = { showMoveDialog = false },
            onChoose = { destination ->
                val targets = entries.filter { it.absolutePath in selectedPaths }
                showMoveDialog = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val moved = mutableListOf<Pair<File, File>>()
                        runCatching {
                            val rootPath = root.canonicalPath
                            val safeDestination = destination.canonicalFile
                            require(safeDestination.isDirectory) { "Destination folder does not exist." }
                            require(safeDestination.path == rootPath || safeDestination.path.startsWith(rootPath + File.separator)) {
                                "Destination must be inside shared storage."
                            }
                            targets.forEach { source ->
                                val sourcePath = source.canonicalFile
                                require(source.exists()) { "Item no longer exists: ${source.name}" }
                                require(sourcePath.parentFile == currentDirectory.canonicalFile) { "Selected item is outside the current folder." }
                                require(sourcePath != safeDestination && !safeDestination.path.startsWith(sourcePath.path + File.separator)) {
                                    "A folder cannot be moved into itself or one of its descendants."
                                }
                                val target = File(safeDestination, source.name)
                                require(!target.exists()) { "Destination already contains: ${source.name}" }
                                require(source.renameTo(target)) { "Move failed for ${source.name}. The destination may be on an unsupported filesystem." }
                                moved += source to target
                            }
                            moved.toList()
                        }.onFailure {
                            moved.asReversed().forEach { (source, target) ->
                                if (target.exists() && !source.exists()) target.renameTo(source)
                            }
                        }
                    }
                    result.onSuccess { batch ->
                        selectedPaths = emptySet()
                        operationMessage = "${batch.size} item(s) moved successfully."
                        refreshToken++
                    }.onFailure { operationMessage = it.message ?: "Move failed; completed moves were rolled back where possible." }
                }
            }
        )
    }

    if (confirmEmptyTrash) {
        AlertDialog(
            onDismissRequest = { confirmEmptyTrash = false },
            title = { Text("Permanently delete Trash contents?") },
            text = { Text("This permanently removes ${trashEntries.size} trashed item(s), including their folder contents. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmptyTrash = false
                    val batch = trashEntries
                    scope.launch {
                        val results = withContext(Dispatchers.IO) {
                            batch.map { entry ->
                                runCatching {
                                    val trashed = File(entry.trashPath).absoluteFile
                                    require(trashed.name.startsWith(".backgram-trash-")) { "Invalid trash entry." }
                                    require(trashed.exists()) { "Trash item is already missing." }
                                    require(trashed.deleteRecursively()) { "Could not permanently delete ${trashed.name}." }
                                    trashStore.remove(entry.id)
                                }
                            }
                        }
                        val failed = results.count { it.isFailure }
                        trashEntries = withContext(Dispatchers.IO) { trashStore.recover(root) }
                        operationMessage = if (failed == 0) "Trash permanently emptied." else "$failed item(s) could not be deleted."
                        refreshToken++
                    }
                }) { Text("Permanently delete") }
            },
            dismissButton = { TextButton(onClick = { confirmEmptyTrash = false }) { Text("Cancel") } }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Choose delete action") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${selectedPaths.size} selected item(s). Choose where to delete them from.",
                        color = BrowserMuted, fontSize = 12.sp)
                    Button(onClick = {
                        confirmDelete = false
                        val targets = entries.filter { it.absolutePath in selectedPaths }
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    targets.forEach { source ->
                                        require(source.exists()) { "Item no longer exists: ${source.name}" }
                                        require(source.canonicalFile.parentFile == currentDirectory.canonicalFile) { "Item is outside the current folder." }
                                    }
                                    targets.forEach { source ->
                                        require(source.deleteRecursively()) { "Could not delete ${source.name}." }
                                    }
                                }
                            }
                            result.onSuccess {
                                selectedPaths = emptySet()
                                operationMessage = "${targets.size} item(s) permanently deleted from this device."
                                refreshToken++
                            }.onFailure { operationMessage = it.message ?: "Device deletion failed." }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Delete from device") }
                    Button(onClick = {
                        confirmDelete = false
                        operationMessage = "Cloud deletion is unavailable until Telegram file upload and cloud sync are implemented. No local files were changed."
                    }, modifier = Modifier.fillMaxWidth(), enabled = false) { Text("Delete from cloud — not available yet") }
                    Button(onClick = {
                        confirmDelete = false
                        operationMessage = "Delete from both requires confirmed cloud deletion first. Cloud sync is not implemented, so no local files were changed."
                    }, modifier = Modifier.fillMaxWidth(), enabled = false) { Text("Delete from both — not available yet") }
                    Button(onClick = {
                        confirmDelete = false
                        val targets = entries.filter { it.absolutePath in selectedPaths }
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                val moved = mutableListOf<TrashEntry>()
                                runCatching {
                                    targets.forEach { source ->
                                        require(source.exists()) { "Item no longer exists: ${source.name}" }
                                        require(source.canonicalFile.parentFile == currentDirectory.canonicalFile) { "Item is outside the current folder." }
                                        val hidden = File(source.parentFile, ".backgram-trash-" + UUID.randomUUID().toString() + "-" + source.name)
                                        require(!hidden.exists()) { "Trash destination already exists." }
                                        val record = trashStore.addPending(source, hidden)
                                        try {
                                            require(source.renameTo(hidden)) { "Could not move ${source.name} to trash." }
                                            moved += record
                                        } catch (failure: Throwable) {
                                            trashStore.remove(record.id)
                                            throw failure
                                        }
                                    }
                                    moved.toList()
                                }.onFailure {
                                    moved.asReversed().forEach { entry ->
                                        val original = File(entry.originalPath)
                                        val hidden = File(entry.trashPath)
                                        if (hidden.exists() && !original.exists()) hidden.renameTo(original)
                                        if (!hidden.exists() || original.exists()) runCatching { trashStore.remove(entry.id) }
                                    }
                                }
                            }
                            result.onSuccess { batch ->
                                trashEntries = withContext(Dispatchers.IO) { trashStore.recover(root) }
                                selectedPaths = emptySet()
                                operationMessage = "${batch.size} item(s) moved to Backgram Trash."
                                refreshToken++
                            }.onFailure { operationMessage = it.message ?: "Move to Trash failed; completed changes were rolled back where possible." }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Move to trash") }
                }
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false }) { Text("Close") } }
        )
    }

    if (showRetentionDialog) {
        AlertDialog(
            onDismissRequest = { showRetentionDialog = false },
            title = { Text("Trash retention") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose how long deleted items stay in Backgram Trash. Expired items are permanently deleted automatically when Backgram next opens.",
                        color = BrowserMuted, fontSize = 12.sp)
                    listOf(0, 30, 60, 90).forEach { days ->
                        TextButton(
                            onClick = {
                                showRetentionDialog = false
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            trashStore.setRetentionDays(days)
                                            val rootFolder = Environment.getExternalStorageDirectory().canonicalFile
                                            trashStore.purgeExpired(rootFolder)
                                            trashStore.recover(rootFolder)
                                        }
                                    }
                                    result.onSuccess {
                                        trashRetentionDays = days
                                        trashEntries = it
                                        operationMessage = if (days == 0) "Trash items will be kept until manually emptied."
                                            else "Retention set to $days days. Already-expired items were permanently removed."
                                    }.onFailure { operationMessage = it.message ?: "Could not update Trash retention." }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text((if (days == 0) "Never automatically delete" else "$days days") +
                                if (trashRetentionDays == days) "  ✓" else "")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRetentionDialog = false }) { Text("Done") } }
        )
    }

    if (showTrashManager) {
        AlertDialog(
            onDismissRequest = { showTrashManager = false },
            title = { Text("Backgram Trash (${trashEntries.size})") },
            text = {
                if (trashEntries.isEmpty()) Text("Trash is empty.", color = BrowserMuted)
                else LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(trashEntries, key = { it.id }) { entry ->
                        val trashed = File(entry.trashPath)
                        val original = File(entry.originalPath)
                        Column(Modifier.fillMaxWidth().padding(vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(original.name, color = Color.White, fontWeight = FontWeight.Medium)
                            Text((if (trashed.isDirectory) "Folder" else formatBytes(if (trashed.isFile) trashed.length() else 0L)) +
                                " • " + original.parent, color = BrowserMuted, fontSize = 10.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching {
                                                require(trashed.exists()) { "Trash item is missing." }
                                                require(!original.exists()) { "The original name is already in use." }
                                                require(trashed.canonicalFile.parentFile == original.parentFile.canonicalFile) { "Invalid Trash location." }
                                                require(trashed.renameTo(original)) { "Could not restore ${original.name}." }
                                                trashStore.remove(entry.id)
                                            }
                                        }
                                        result.onSuccess {
                                            trashEntries = withContext(Dispatchers.IO) { trashStore.recover(root) }
                                            operationMessage = "Restored ${original.name}."
                                            refreshToken++
                                        }.onFailure { operationMessage = it.message ?: "Restore failed." }
                                    }
                                }) { Text("Restore") }
                                TextButton(onClick = {
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching {
                                                require(trashed.name.startsWith(".backgram-trash-")) { "Invalid Trash entry." }
                                                require(trashed.exists()) { "Trash item is missing." }
                                                require(trashed.deleteRecursively()) { "Could not permanently delete ${original.name}." }
                                                trashStore.remove(entry.id)
                                            }
                                        }
                                        result.onSuccess {
                                            trashEntries = withContext(Dispatchers.IO) { trashStore.recover(root) }
                                            operationMessage = "Permanently deleted ${original.name}."
                                        }.onFailure { operationMessage = it.message ?: "Permanent deletion failed." }
                                    }
                                }) { Text("Delete permanently") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTrashManager = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = {
                showTrashManager = false
                if (trashEntries.isNotEmpty()) confirmEmptyTrash = true
            }) { Text("Empty trash") } }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename item") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    label = { Text("New name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameValue.trim()
                    val valid = name.isNotEmpty() && name != "." && name != ".." &&
                        !name.contains('/') && !name.contains('\\') &&
                        name.none { it.code < 32 } && name.length <= 255
                    if (!valid) {
                        operationMessage = "Enter a valid file name (1–255 characters)."
                    } else {
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    require(target.exists()) { "The selected item is no longer available." }
                                    val destination = File(target.parentFile, name)
                                    require(destination.canonicalFile.parentFile == target.parentFile.canonicalFile) { "Invalid destination." }
                                    require(!destination.exists()) { "A file with that name already exists." }
                                    require(target.renameTo(destination)) { "Rename failed." }
                                    destination.name
                                }
                            }
                            result.onSuccess {
                                operationMessage = "Renamed to " + it
                                selectedPaths = emptySet()
                                refreshToken++
                            }.onFailure { operationMessage = it.message ?: "Rename failed." }
                        }
                        renameTarget = null
                    }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    do {
        value /= 1024.0
        unit++
    } while (value >= 1024.0 && unit < units.lastIndex)
    return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
}


/**
 * Copies one file or directory without loading file contents into memory.
 * A hidden sibling is used as a staging target and is renamed into place only
 * after the complete copy succeeds. Symbolic-link/path escapes are rejected.
 */
private fun cleanupOrphanCopyStaging(destination: File) {
    val safeDestination = destination.canonicalFile
    require(safeDestination.isDirectory) { "Destination folder does not exist." }
    safeDestination.listFiles()?.filter { child ->
        child.name.startsWith(".backgram-copy-") &&
            runCatching { child.canonicalFile.parentFile == safeDestination }.getOrDefault(false)
    }?.forEach { orphan ->
        require(orphan.deleteRecursively()) { "Could not clean incomplete copy: " + orphan.name }
    }
}
private fun measureCopyBytes(source: File, sharedRoot: File): Long {
    val rootPath = sharedRoot.canonicalPath
    val pending = ArrayDeque<File>()
    pending.add(source)
    var total = 0L
    while (pending.isNotEmpty()) {
        val item = pending.removeLast()
        val canonical = item.canonicalFile
        require(canonical.path == rootPath || canonical.path.startsWith(rootPath + File.separator)) { "Source is outside shared storage." }
        require(canonical.parentFile == item.parentFile?.canonicalFile) { "Symbolic links are not copied: " + item.name }
        if (item.isFile) total += item.length()
        else if (item.isDirectory) {
            val children = item.listFiles() ?: throw SecurityException("Could not read folder: " + item.name)
            children.forEach { child ->
                require(child.canonicalFile.parentFile == canonical) { "Symbolic links are not copied: " + child.name }
                pending.add(child)
            }
        } else throw IllegalArgumentException("Unsupported filesystem item: " + item.name)
    }
    return total
}

private fun copyEntrySafely(source: File, destination: File, sharedRoot: File, onBytesCopied: (Long) -> Unit, isCancelled: () -> Boolean) {
    val rootPath = sharedRoot.canonicalPath
    val sourcePath = source.canonicalFile
    require(sourcePath.path == rootPath || sourcePath.path.startsWith(rootPath + File.separator)) { "Source is outside shared storage." }
    require(source.canonicalFile.parentFile == source.parentFile?.canonicalFile) { "Symbolic links are not copied." }
    require(!destination.exists()) { "Destination already exists: " + destination.name }
    val staging = File(destination.parentFile, ".backgram-copy-" + UUID.randomUUID())
    fun checkCancelled() { if (isCancelled()) throw CancellationException("Copy cancelled.") }
    fun copyFile(from: File, to: File) {
        from.inputStream().buffered(64 * 1024).use { input ->
            java.io.FileOutputStream(to).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    onBytesCopied(count.toLong())
                }
                output.flush()
                output.fd.sync()
            }
        }
    }
    try {
        checkCancelled()
        if (source.isFile) copyFile(source, staging)
        else {
            require(source.isDirectory) { "Unsupported filesystem item." }
            check(staging.mkdir()) { "Could not create temporary copy folder." }
            val pending = ArrayDeque<Pair<File, File>>()
            pending.add(source to staging)
            while (pending.isNotEmpty()) {
                checkCancelled()
                val (from, to) = pending.removeLast()
                val fromCanonical = from.canonicalFile
                require(fromCanonical.path == rootPath || fromCanonical.path.startsWith(rootPath + File.separator)) { "Folder contains a path outside shared storage." }
                val children = from.listFiles() ?: throw SecurityException("Could not read folder: " + from.name)
                children.forEach { child ->
                    checkCancelled()
                    val canonical = child.canonicalFile
                    require(canonical.parentFile == fromCanonical) { "Symbolic links are not copied: " + child.name }
                    val target = File(to, child.name)
                    if (child.isDirectory) { check(target.mkdir()) { "Could not create folder: " + child.name }; pending.add(child to target) }
                    else if (child.isFile) copyFile(child, target)
                    else throw IllegalArgumentException("Unsupported item: " + child.name)
                }
            }
        }
        checkCancelled()
        check(staging.renameTo(destination)) { "Could not publish completed copy." }
    } catch (failure: Throwable) {
        staging.deleteRecursively()
        throw failure
    }
}
@Composable
private fun DestinationFolderPickerDialog(
    title: String,
    root: File,
    initialDirectory: File,
    actionLabel: String,
    onDismiss: () -> Unit,
    onChoose: (File) -> Unit
) {
    var directory by remember(root, initialDirectory) { mutableStateOf(initialDirectory) }
    var folders by remember { mutableStateOf<List<File>>(emptyList()) }
    var loadingFolders by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(directory, root) {
        loadingFolders = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val safeRoot = root.canonicalFile
                val safeDirectory = directory.canonicalFile
                require(safeDirectory.path == safeRoot.path ||
                    safeDirectory.path.startsWith(safeRoot.path + File.separator)) {
                    "Folder is outside shared storage."
                }
                require(safeDirectory.isDirectory) { "This folder is no longer available." }
                (safeDirectory.listFiles() ?: throw SecurityException("Could not read this folder."))
                    .filter { child ->
                        child.isDirectory &&
                            runCatching {
                                val canonical = child.canonicalFile
                                canonical.parentFile == safeDirectory &&
                                    (canonical.path == safeRoot.path ||
                                        canonical.path.startsWith(safeRoot.path + File.separator))
                            }.getOrDefault(false)
                    }
                    .sortedBy { it.name.lowercase(Locale.ROOT) }
            }
        }
        result.onSuccess {
            folders = it
            pickerError = null
        }.onFailure {
            folders = emptyList()
            pickerError = it.message ?: "Could not list folders."
        }
        loadingFolders = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    directory.canonicalPath.removePrefix(root.canonicalPath).ifBlank { "Internal storage" },
                    color = BrowserMuted,
                    fontSize = 11.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            directory.parentFile?.let { parent ->
                                val safeParent = runCatching { parent.canonicalFile }.getOrNull()
                                val safeRoot = runCatching { root.canonicalFile }.getOrNull()
                                if (safeParent != null && safeRoot != null &&
                                    (safeParent == safeRoot || safeParent.path.startsWith(safeRoot.path + File.separator))) {
                                    directory = safeParent
                                }
                            }
                        },
                        enabled = runCatching { directory.canonicalFile != root.canonicalFile }.getOrDefault(false)
                    ) { Text("← Back") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { directory = root }) { Text("Storage root") }
                }
                Text("Choose a destination folder. Tap a folder to open it, then select the current folder.",
                    color = BrowserMuted, fontSize = 11.sp, lineHeight = 16.sp)
                if (loadingFolders) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = BrowserMint, modifier = Modifier.height(18.dp), strokeWidth = 2.dp)
                        Text("  Loading folders…", color = BrowserMuted, fontSize = 12.sp)
                    }
                }
                pickerError?.let { Text(it, color = Color(0xFFFF9B91), fontSize = 11.sp) }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                    items(folders, key = { it.absolutePath }) { folder ->
                        TextButton(
                            onClick = { directory = folder },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("▰  ${folder.name}", modifier = Modifier.fillMaxWidth(), color = Color.White)
                        }
                    }
                }
                if (!loadingFolders && pickerError == null && folders.isEmpty()) {
                    Text("No subfolders here.", color = BrowserMuted, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onChoose(directory.canonicalFile) },
                enabled = !loadingFolders && pickerError == null &&
                    runCatching { directory.canonicalFile.isDirectory }.getOrDefault(false)
            ) { Text(actionLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
