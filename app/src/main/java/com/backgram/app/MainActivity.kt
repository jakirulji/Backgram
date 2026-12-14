package com.backgram.app

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.backgram.app.manifest.CloudFile
import com.backgram.app.transfer.BackgroundTransferScheduler
import com.backgram.app.telegram.TelegramAuthStep
import com.backgram.app.telegram.TdLibManager

private val Ink = Color(0xFF101916)
private val Panel = Color(0xFF1A2521)
private val Mint = Color(0xFF8CE0B5)
private val Muted = Color(0xFFA6B5AE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = BackgramRuntime.telegram(applicationContext)
        manager.start()
        setContent { MaterialTheme { BackgramApp(manager) } }
    }
}

@Composable
private fun BackgramApp(manager: TdLibManager) {
    val state by manager.state.collectAsState()
    val cloudGroup by manager.cloudGroupState.collectAsState()
    val cloudManifest by manager.manifestState.collectAsState()
    val localFile by manager.localFileState.collectAsState()
    val transferSessions by manager.transferSessions.collectAsState()
    val context = LocalContext.current
    val legacyStoragePermissions = remember {
        if (Build.VERSION.SDK_INT <= 28) arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    var hasAllFilesAccess by remember {
        mutableStateOf(if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else legacyStoragePermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
    }
    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> hasAllFilesAccess = legacyStoragePermissions.all { grants[it] == true } }
    val allFilesAccessSettings = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasAllFilesAccess = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else legacyStoragePermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(manager::stageLocalFile)
    }
    var pendingCloudDownload by remember { mutableStateOf<CloudFile?>(null) }
    var pendingCloudDownloadPath by remember { mutableStateOf<String?>(null) }
    var pendingCloudDelete by remember { mutableStateOf<CloudFile?>(null) }
    val cloudDownloadPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val selected = pendingCloudDownload
        pendingCloudDownload = null
        val syncPath = pendingCloudDownloadPath
        pendingCloudDownloadPath = null
        if (uri != null && selected != null) manager.downloadCloudFile(selected, uri, syncPath)
    }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var cloudFolderName by remember { mutableStateOf("") }


    pendingCloudDelete?.let { selected ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingCloudDelete = null },
            title = { Text("Delete from Telegram Cloud?") },
            text = { Text("“${selected.name}” and its stored Telegram message will be permanently deleted from your Backgram Cloud group. The device original is not affected.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingCloudDelete = null
                    manager.deleteCloudFile(selected)
                }) { Text("Delete permanently") }
            },
            dismissButton = { TextButton(onClick = { pendingCloudDelete = null }) { Text("Cancel") } }
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(Mint, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                        Text("B", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    }
                    Text("BACKGRAM", Modifier.padding(start = 12.dp), color = Color.White,
                        fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                }
                Spacer(Modifier.height(52.dp))
                Text("Your files.\nOne connected space.", color = Color.White, fontSize = 36.sp,
                    lineHeight = 43.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                Text("Connect your Telegram account to create your private cloud library.",
                    color = Muted, fontSize = 14.sp, lineHeight = 22.sp)
                Spacer(Modifier.height(18.dp))
                Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("DEVICE STORAGE ACCESS", color = Mint, fontSize = 11.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Text(
                            if (hasAllFilesAccess && Build.VERSION.SDK_INT >= 30) "All files access is enabled."
                            else if (hasAllFilesAccess) "Legacy storage permission is enabled; Android scoped-storage restrictions still apply."
                            else "Allow Backgram to browse and manage files across shared device storage.",
                            color = Color.White, fontSize = 13.sp, lineHeight = 19.sp
                        )
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 30) {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    allFilesAccessSettings.launch(intent)
                                } else {
                                    legacyStoragePermissionLauncher.launch(legacyStoragePermissions)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (hasAllFilesAccess) "Storage access enabled" else "Grant storage access")
                        }
                        Text(
                            "Android restricts protected app-data folders. Access to shared storage depends on this system permission.",
                            color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                DeviceFileBrowser(
                    hasAllFilesAccess = hasAllFilesAccess,
                    onGrantAccess = {
                        if (Build.VERSION.SDK_INT >= 30) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            allFilesAccessSettings.launch(intent)
                        }
                    },
                    onOpenFile = { file ->
                        runCatching {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
                            val view = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(view, "Open with"))
                        }.onFailure {
                            Toast.makeText(context, "No compatible app found, or file could not be opened.", Toast.LENGTH_LONG).show()
                        }
                    }
                )
                SyncCenter(
                    hasAllFilesAccess = hasAllFilesAccess,
                    cloudReady = cloudManifest.revision != null,
                    cloudFolders = cloudManifest.folders,
                    cloudFiles = cloudManifest.files,
                    onUploadLocal = manager::stageAndUploadSyncFile,
                    onDownloadCloud = { candidate ->
                        pendingCloudDownload = candidate.file
                        pendingCloudDownloadPath = candidate.relativePath
                        cloudDownloadPicker.launch(candidate.file.name)
                    },
                )
                Spacer(Modifier.height(22.dp))
                Surface(color = Panel, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).background(if (state.step == TelegramAuthStep.READY) Mint else Color(0xFFFFC36B), CircleShape))
                            Text(
                                if (state.step == TelegramAuthStep.READY) "TELEGRAM CONNECTED" else "TELEGRAM AUTHORIZATION",
                                Modifier.padding(start = 9.dp), color = Mint, fontSize = 11.sp,
                                fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp
                            )
                        }
                        Text(state.displayName?.let { "Connected as $it" } ?: state.message,
                            color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        when (state.step) {
                            TelegramAuthStep.PHONE -> {
                                OutlinedTextField(phone, { phone = it }, label = { Text("Phone number (+880…)") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Button(onClick = { manager.submitPhone(phone) }, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
                            }
                            TelegramAuthStep.CODE -> {
                                OutlinedTextField(code, { code = it }, label = { Text("Telegram login code") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Button(onClick = { manager.submitCode(code); code = "" }, modifier = Modifier.fillMaxWidth()) { Text("Verify code") }
                                TextButton(onClick = { manager.resendCode() }) { Text("Resend code") }
                            }
                            TelegramAuthStep.PASSWORD -> {
                                OutlinedTextField(password, { password = it }, label = { Text("Two-step verification password") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                                    visualTransformation = PasswordVisualTransformation())
                                Button(onClick = { manager.submitPassword(password); password = "" }, modifier = Modifier.fillMaxWidth()) { Text("Verify password") }
                            }
                            TelegramAuthStep.EMAIL -> {
                                OutlinedTextField(email, { email = it }, label = { Text("Email address") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Button(onClick = { manager.submitEmail(email) }, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
                            }
                            TelegramAuthStep.EMAIL_CODE -> {
                                OutlinedTextField(code, { code = it }, label = { Text("Email verification code") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Button(onClick = { manager.submitEmailCode(code); code = "" }, modifier = Modifier.fillMaxWidth()) { Text("Verify email code") }
                            }
                            TelegramAuthStep.REGISTRATION -> {
                                OutlinedTextField(firstName, { firstName = it }, label = { Text("First name") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                OutlinedTextField(lastName, { lastName = it }, label = { Text("Last name (optional)") },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                                Button(onClick = { manager.register(firstName, lastName) }, modifier = Modifier.fillMaxWidth()) { Text("Create account") }
                            }
                            TelegramAuthStep.OTHER_DEVICE -> {
                                Text("Confirm this login on a device where Telegram is already signed in:",
                                    color = Muted, fontSize = 13.sp)
                                SelectionContainer { Text(state.otherDeviceLink.orEmpty(), color = Mint, fontSize = 12.sp) }
                            }
                            TelegramAuthStep.READY -> {
                                Text("Your Telegram session is saved locally. TDLib will restore it when Backgram opens again.",
                                    color = Muted, fontSize = 13.sp, lineHeight = 20.sp)
                                Spacer(Modifier.height(8.dp))
                                when {
                                    cloudGroup.chatId != null -> {
                                        Text("PRIVATE CLOUD GROUP READY", color = Mint, fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                        Text(cloudGroup.title ?: "Backgram Cloud", color = Color.White,
                                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                        Text("Group ID: ${cloudGroup.chatId}", color = Muted, fontSize = 12.sp)
                                        Text("Group found and saved for this installation. Telegram account search is used to recover it on another installation.",
                                            color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                                    }
                                    cloudGroup.isChecking -> {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(color = Mint, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                            Text("Checking saved cloud group…", Modifier.padding(start = 10.dp), color = Muted, fontSize = 13.sp)
                                        }
                                    }
                                    cloudGroup.isDiscovering -> {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(color = Mint, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                            Text("Searching your Telegram account for an existing Backgram Cloud…",
                                                Modifier.padding(start = 10.dp), color = Muted, fontSize = 13.sp)
                                        }
                                    }
                                    cloudGroup.isCreating -> {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(color = Mint, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                            Text("Creating your private cloud group…", Modifier.padding(start = 10.dp), color = Muted, fontSize = 13.sp)
                                        }
                                    }
                                    cloudGroup.notFound -> {
                                        Text("No existing group named Backgram Cloud was found in this Telegram account. If you created it on another device, make sure that account is the same and the group is still accessible.",
                                            color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                                        Button(onClick = { manager.createCloudGroup() }, modifier = Modifier.fillMaxWidth()) {
                                            Text("Create private cloud group")
                                        }
                                    }
                                    else -> {
                                        Text("Backgram is checking your Telegram cloud container. Search again before creating a new group.",
                                            color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                                        Button(onClick = { manager.discoverCloudGroup() }, modifier = Modifier.fillMaxWidth()) {
                                            Text("Search existing cloud group")
                                        }
                                    }
                                }
                                cloudGroup.error?.let {
                                    Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp, lineHeight = 18.sp)
                                }
                                if (cloudGroup.chatId != null) {
                                    Spacer(Modifier.height(8.dp))
                                    TransferCenter(
                                        sessions = transferSessions,
                                        onRetry = { sessionId -> BackgroundTransferScheduler.enqueue(context, sessionId) },
                                        onCancel = { sessionId ->
                                            manager.cancelTransfer(sessionId)
                                            BackgroundTransferScheduler.cancel(context, sessionId)
                                        },
                                        onRefresh = manager::refreshTransferSessions
                                    )
                                    Spacer(Modifier.height(14.dp))
                                    Text("CLOUD CATALOGUE", color = Mint, fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    cloudManifest.revision?.let {
                                        Text("Verified manifest revision: $it", color = Color.White, fontSize = 13.sp)
                                    }
                                    cloudManifest.message?.let {
                                        Text(it, color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                                    }
                                    cloudManifest.error?.let {
                                        Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp, lineHeight = 18.sp)
                                    }
                                    Text("VIRTUAL FOLDERS · ${cloudManifest.folders.size}", color = Mint,
                                        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    OutlinedTextField(
                                        value = cloudFolderName,
                                        onValueChange = { cloudFolderName = it },
                                        label = { Text("New folder name") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        enabled = !cloudManifest.isWorking && cloudManifest.revision != null
                                    )
                                    Button(
                                        onClick = {
                                            manager.createCloudFolder(cloudFolderName)
                                            cloudFolderName = ""
                                        },
                                        enabled = !cloudManifest.isWorking && cloudManifest.revision != null && cloudFolderName.isNotBlank(),
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Create cloud folder") }
                                    if (cloudManifest.folders.isEmpty()) {
                                        Text("No virtual folders yet.", color = Muted, fontSize = 12.sp)
                                    } else {
                                        cloudManifest.folders.forEach { folder ->
                                            Text("▰  ${folder.name}", color = Color.White, fontSize = 14.sp)
                                        }
                                    }
                                    Text("Journal events retained: ${cloudManifest.journalEntries}",
                                        color = Muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Text("CLOUD FILES · ${cloudManifest.files.size}", color = Mint,
                                        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    if (cloudManifest.files.isEmpty()) {
                                        Text("No uploaded files yet.", color = Muted, fontSize = 12.sp)
                                    } else {
                                        cloudManifest.files.forEach { cloudFile ->
                                            Surface(color = Ink, shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.fillMaxWidth()) {
                                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                    Text(cloudFile.name, color = Color.White, fontSize = 13.sp,
                                                        fontWeight = FontWeight.SemiBold)
                                                    Text("${cloudFile.sizeBytes} bytes · SHA-256 stored",
                                                        color = Muted, fontSize = 10.sp)
                                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        TextButton(onClick = {
                                                            pendingCloudDownload = cloudFile
                                                            cloudDownloadPicker.launch(cloudFile.name)
                                                        }, enabled = !cloudManifest.isWorking) { Text("Download") }
                                                        TextButton(onClick = { pendingCloudDelete = cloudFile },
                                                            enabled = !cloudManifest.isWorking) { Text("Delete from cloud") }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("LOCAL FILE", color = Mint, fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    Button(
                                        onClick = { documentPicker.launch(arrayOf("*/*")) },
                                        enabled = !localFile.isWorking,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (localFile.isWorking) "Preparing selected file…" else "Choose a file from this device")
                                    }
                                    if (localFile.isWorking) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(color = Mint, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Text("Copying to private staging and calculating SHA-256…",
                                                Modifier.padding(start = 9.dp), color = Muted, fontSize = 12.sp)
                                        }
                                    }
                                    localFile.stagedFile?.let { file ->
                                        Text("READY FOR TRANSFER", color = Mint, fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                        Text(file.displayName, color = Color.White, fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold)
                                        Text("Size: ${file.sizeBytes} bytes · SHA-256 verified",
                                            color = Muted, fontSize = 11.sp)
                                        SelectionContainer {
                                            Text(file.sha256, color = Muted, fontSize = 10.sp)
                                        }
                                        Text("The original file remains untouched. Upload sends a separate copy to your private Telegram group.",
                                            color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                                        Button(onClick = { manager.uploadStagedFile() }, enabled = !cloudManifest.isWorking,
                                            modifier = Modifier.fillMaxWidth()) { Text("Upload to Telegram Cloud") }
                                        TextButton(onClick = { manager.clearStagedFile() }) { Text("Clear staged copy") }
                                    }
                                    localFile.error?.let {
                                        Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp, lineHeight = 18.sp)
                                    }
                                    Button(
                                        onClick = { manager.restoreOrInitializeCloudManifest() },
                                        enabled = !cloudManifest.isWorking,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        if (cloudManifest.isWorking) {
                                            CircularProgressIndicator(color = Ink, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Text("  ${cloudManifest.message ?: "Working…"}")
                                        } else {
                                            Text(if (cloudManifest.revision == null) "Initialize / Restore Cloud Catalogue" else "Refresh Cloud Catalogue")
                                        }
                                    }
                                }
                                TextButton(onClick = { manager.logOut() }) { Text("Log out") }
                            }
                            TelegramAuthStep.INITIALIZING, TelegramAuthStep.CLOSED ->
                                CircularProgressIndicator(color = Mint, modifier = Modifier.size(26.dp))
                            TelegramAuthStep.ERROR ->
                                Text("Close and reopen Backgram after resolving the connection issue.",
                                    color = Muted, fontSize = 13.sp)
                        }
                        state.error?.let {
                            Text(it, color = Color(0xFFFF9B91), fontSize = 12.sp, lineHeight = 18.sp)
                        }
                    }
                }
            }
            Column {
                Text("ANDROID • TELEGRAM-POWERED CLOUD LIBRARY", color = Muted, fontSize = 10.sp, letterSpacing = 1.1.sp)
                Spacer(Modifier.height(8.dp))
                Text("Login codes and passwords are entered only inside Backgram.",
                    color = Color.White.copy(alpha = 0.82f), fontSize = 12.sp)
            }
        }
    }
}
