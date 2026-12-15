package com.backgram.app.telegram

import android.content.Context
import android.net.Uri
import android.os.Build
import com.backgram.app.BuildConfig
import com.backgram.app.manifest.CloudManifest
import com.backgram.app.manifest.CloudFolder
import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudChunk
import com.backgram.app.manifest.JournalOperationType
import com.backgram.app.manifest.ManifestJournalEntry
import com.backgram.app.manifest.ManifestJournalCompactor
import com.backgram.app.manifest.ManifestJournalReplayer
import com.backgram.app.manifest.TdLibManifestJournalStore
import com.backgram.app.manifest.SnapshotRecoveryCoordinator
import com.backgram.app.manifest.TdLibSnapshotStore
import com.backgram.app.transfer.BackgroundTransferScheduler
import com.backgram.app.transfer.LocalFileStager
import com.backgram.app.transfer.StagedLocalFile
import com.backgram.app.transfer.TransferSession
import com.backgram.app.transfer.TransferSessionStore
import com.backgram.app.transfer.TransferDirection
import com.backgram.app.transfer.TransferStatus
import com.backgram.app.transfer.TransferChunkSession
import com.backgram.app.transfer.TransferChunkStatus
import com.backgram.app.transfer.PersistentSyncUploadQueue
import com.backgram.app.transfer.SyncUploadQueueItem
import com.backgram.app.sync.LocalSyncFile
import com.backgram.app.sync.SyncBaseline
import com.backgram.app.sync.SyncBaselineStore
import com.backgram.app.sync.SyncPlanner
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream
import java.security.Key
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

enum class TelegramAuthStep { INITIALIZING, PHONE, CODE, PASSWORD, EMAIL, EMAIL_CODE, REGISTRATION, OTHER_DEVICE, READY, ERROR, CLOSED }

data class TelegramAuthUiState(
    val step: TelegramAuthStep = TelegramAuthStep.INITIALIZING,
    val message: String = "Connecting to Telegram…",
    val error: String? = null,
    val otherDeviceLink: String? = null,
    val displayName: String? = null,
)

data class CloudManifestUiState(
    val isWorking: Boolean = false,
    val revision: Long? = null,
    val message: String? = null,
    val error: String? = null,
    val folders: List<CloudFolder> = emptyList(),
    val files: List<CloudFile> = emptyList(),
    val journalEntries: Int = 0,
)

data class LocalFileUiState(
    val isWorking: Boolean = false,
    val stagedFile: StagedLocalFile? = null,
    val error: String? = null,
)

data class CloudGroupUiState(
    val isChecking: Boolean = false,
    val isDiscovering: Boolean = false,
    val isCreating: Boolean = false,
    val notFound: Boolean = false,
    val chatId: Long? = null,
    val title: String? = null,
    val error: String? = null,
)

class TdLibManager(context: Context) {
    private val app = context.applicationContext
    private val transferSessionStore = TransferSessionStore(File(app.filesDir, "backgram-transfer-sessions"))
    private val syncUploadQueue = PersistentSyncUploadQueue(File(app.filesDir, "backgram-sync-upload-queue.json"))
    private val mutableState = MutableStateFlow(TelegramAuthUiState())
    val state: StateFlow<TelegramAuthUiState> = mutableState.asStateFlow()
    private val cloudPreferences = app.getSharedPreferences("backgram_cloud", Context.MODE_PRIVATE)
    private val mutableCloudGroup = MutableStateFlow(CloudGroupUiState())
    val cloudGroupState: StateFlow<CloudGroupUiState> = mutableCloudGroup.asStateFlow()
    private val mutableManifestState = MutableStateFlow(CloudManifestUiState())
    private val mutableLocalFileState = MutableStateFlow(LocalFileUiState())
    val localFileState: StateFlow<LocalFileUiState> = mutableLocalFileState.asStateFlow()
    val manifestState: StateFlow<CloudManifestUiState> = mutableManifestState.asStateFlow()
    private val mutableTransferSessions = MutableStateFlow<List<TransferSession>>(emptyList())
    val transferSessions: StateFlow<List<TransferSession>> = mutableTransferSessions.asStateFlow()
    private val cancelledTransfers = ConcurrentHashMap.newKeySet<String>()
    private val pausedTransfers = ConcurrentHashMap.newKeySet<String>()
    private val pendingSyncDownloads = java.util.concurrent.ConcurrentLinkedQueue<Triple<CloudFile, Uri, String?>>()
    @Volatile private var syncUploadStarting = false
    @Volatile private var manifestOperationRunning = false
    @Volatile private var client: Client? = null
    @Volatile private var started = false
    @Volatile private var cloudDiscoveryStarted = false

    init {
        recoverInterruptedSessions()
        refreshTransferSessions()
        restoreInterruptedUpload()
    }

    private fun recoverInterruptedSessions() {
        runCatching {
            transferSessionStore.all().filter {
                it.status == TransferStatus.RUNNING || it.status == TransferStatus.PENDING
            }.forEach { session ->
                transferSessionStore.save(session.copy(
                    status = TransferStatus.PAUSED,
                    lastError = "App closed before this transfer finished. Retry to continue."
                ))
            }
        }
    }

    private fun saveTransferSession(session: TransferSession): TransferSession {
        val saved = transferSessionStore.save(session)
        refreshTransferSessions()
        return saved
    }

    fun refreshTransferSessions() {
        mutableTransferSessions.value = runCatching { transferSessionStore.all() }.getOrDefault(emptyList())
    }

    fun pendingSyncUploadCount(): Int = syncUploadQueue.all().count {
        it.status != com.backgram.app.transfer.SyncUploadQueueStatus.FAILED
    }

    /** Reads the durable transfer record directly, including updates made by a worker. */
    fun getTransferSession(sessionId: String): TransferSession? =
        runCatching { transferSessionStore.get(sessionId) }.getOrNull()

    fun cancelTransfer(sessionId: String) {
        val session = transferSessionStore.get(sessionId) ?: return
        if (session.status == TransferStatus.COMPLETED || session.status == TransferStatus.CANCELLED) return
        pausedTransfers.remove(sessionId)
        cancelledTransfers.add(sessionId)
        if (!manifestOperationRunning) {
            saveTransferSession(session.copy(status = TransferStatus.CANCELLED, lastError = "Cancelled by user."))
        }
    }

    /** Pauses work when Android stops a foreground worker, for example after network loss. */
    fun pauseTransfer(sessionId: String) {
        val session = transferSessionStore.get(sessionId) ?: return
        if (session.status == TransferStatus.COMPLETED || session.status == TransferStatus.CANCELLED) return
        pausedTransfers.add(sessionId)
        cancelledTransfers.add(sessionId)
        if (!manifestOperationRunning) {
            saveTransferSession(session.copy(status = TransferStatus.PAUSED, lastError = "Paused by Android; retry when background execution is available."))
        }
    }

    fun isUserCancellationRequested(sessionId: String): Boolean =
        cancelledTransfers.contains(sessionId) && !pausedTransfers.contains(sessionId)

    private fun ensureTransferNotCancelled(sessionId: String) {
        if (cancelledTransfers.contains(sessionId)) {
            throw java.util.concurrent.CancellationException("Transfer cancelled by user.")
        }
    }

    fun retryTransfer(sessionId: String) {
        val session = transferSessionStore.get(sessionId) ?: return
        if (session.status == TransferStatus.COMPLETED) return
        when (session.direction) {
            TransferDirection.UPLOAD -> {
                val staged = StagedLocalFile(
                    id = session.logicalFileId,
                    originalUri = session.originalUri.orEmpty(),
                    displayName = session.displayName,
                    mimeType = session.mimeType,
                    sizeBytes = session.sizeBytes,
                    sha256 = session.fileSha256,
                    localPath = session.localPath
                )
                if (!File(staged.localPath).isFile) {
                    mutableLocalFileState.value = mutableLocalFileState.value.copy(error = "The staged source file is missing. Select the original file again.")
                    return
                }
                session.syncQueueItemId?.let(syncUploadQueue::markRunning)
                saveTransferSession(session.copy(status = TransferStatus.PAUSED, lastError = null))
                mutableLocalFileState.value = LocalFileUiState(stagedFile = staged)
                cancelledTransfers.remove(sessionId)
                pausedTransfers.remove(sessionId)
                uploadStagedFile(session.syncRelativePath, session.syncQueueItemId, session.replaceCloudFileId, session.replacementTargetRelativePath)
            }
            TransferDirection.DOWNLOAD -> {
                val cloudFile = mutableManifestState.value.files.firstOrNull { it.id == session.logicalFileId }
                val uri = session.destinationUri?.let(Uri::parse)
                if (cloudFile == null || uri == null) {
                    mutableManifestState.value = mutableManifestState.value.copy(error = "Refresh the cloud catalogue and choose a download destination again.")
                    return
                }
                saveTransferSession(session.copy(status = TransferStatus.PAUSED, lastError = null))
                cancelledTransfers.remove(sessionId)
                pausedTransfers.remove(sessionId)
                downloadCloudFile(cloudFile, uri, session.replaceLocalVersion, session.expectedLocalSha256ForReplacement)
            }
        }
    }

    private fun restoreInterruptedUpload() {
        val session = runCatching { transferSessionStore.all() }.getOrNull()
            ?.firstOrNull { it.direction == TransferDirection.UPLOAD && !it.isFinished && File(it.localPath).isFile }
            ?: return
        mutableLocalFileState.value = LocalFileUiState(stagedFile = StagedLocalFile(
            id = session.logicalFileId,
            originalUri = session.originalUri.orEmpty(),
            displayName = session.displayName,
            mimeType = session.mimeType,
            sizeBytes = session.sizeBytes,
            sha256 = session.fileSha256,
            localPath = session.localPath,
        ), error = "An interrupted upload was recovered. Retry to continue from verified chunks.")
    }

    @Synchronized fun start() {
        if (started) return
        started = true
        if (BuildConfig.TELEGRAM_API_ID <= 0 || BuildConfig.TELEGRAM_API_HASH.isBlank()) {
            fatal("Telegram API credentials are missing. Configure TELEGRAM_API_ID and TELEGRAM_API_HASH.")
            return
        }
        try {
            System.loadLibrary("tdjni")
            client = Client.create(object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    if (result is TdApi.UpdateAuthorizationState) onAuthorizationState(result.authorizationState)
                }
            }, null, null)
            client?.send(TdApi.GetAuthorizationState(), resultHandler("Checking saved Telegram session"))
        } catch (t: Throwable) {
            fatal("TDLib initialization failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun submitPhone(value: String) {
        val phone = value.trim().replace(" ", "")
        if (!phone.startsWith("+") || phone.length < 8) { error("Use international phone format, e.g. +8801XXXXXXXXX."); return }
        send(TdApi.SetAuthenticationPhoneNumber(phone, null), "Sending login request…")
    }
    fun submitCode(value: String) {
        if (value.isBlank()) { error("Enter the code sent by Telegram."); return }
        send(TdApi.CheckAuthenticationCode(value.trim()), "Verifying login code…")
    }
    fun submitPassword(value: String) {
        if (value.isBlank()) { error("Enter your Telegram two-step verification password."); return }
        send(TdApi.CheckAuthenticationPassword(value), "Verifying password…")
    }
    fun submitEmail(value: String) {
        val email = value.trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) { error("Enter a valid email address."); return }
        send(TdApi.SetAuthenticationEmailAddress(email), "Submitting email address…")
    }
    fun submitEmailCode(value: String) {
        if (value.isBlank()) { error("Enter the email verification code."); return }
        send(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(value.trim())), "Verifying email code…")
    }
    fun register(first: String, last: String) {
        if (first.isBlank()) { error("First name is required."); return }
        send(TdApi.RegisterUser(first.trim(), last.trim(), false), "Registering Telegram account…")
    }
    fun resendCode() = send(TdApi.ResendAuthenticationCode(), "Requesting another code…")
    fun logOut() {
        cloudPreferences.edit().remove("chat_id").remove("chat_title").apply()
        mutableCloudGroup.value = CloudGroupUiState()
        send(TdApi.LogOut(), "Signing out…")
    }

    /** Finds the existing Backgram cloud group on this Telegram account (including a fresh install). */
    fun discoverCloudGroup() {
        if (mutableState.value.step != TelegramAuthStep.READY) {
            mutableCloudGroup.value = mutableCloudGroup.value.copy(error = "Connect your Telegram account first.")
            return
        }
        if (mutableCloudGroup.value.chatId != null || mutableCloudGroup.value.isDiscovering || mutableCloudGroup.value.isChecking) return
        val active = client ?: run {
            mutableCloudGroup.value = CloudGroupUiState(error = "Telegram client is not ready. Reopen Backgram and try again.")
            return
        }
        cloudDiscoveryStarted = true
        mutableCloudGroup.value = CloudGroupUiState(isDiscovering = true)
        try {
            active.send(TdApi.SearchChatsOnServer("Backgram Cloud", null, 50), object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    if (result is TdApi.Error) {
                        mutableCloudGroup.value = CloudGroupUiState(
                            error = "Could not search Telegram chats (${result.code}): ${result.message}"
                        )
                        return
                    }
                    if (result !is TdApi.Chats) {
                        mutableCloudGroup.value = CloudGroupUiState(error = "Unexpected response while searching for Backgram Cloud.")
                        return
                    }
                    val ids = result.chatIds.distinct()
                    if (ids.isEmpty()) {
                        mutableCloudGroup.value = CloudGroupUiState(notFound = true)
                        return
                    }
                    val remaining = java.util.concurrent.atomic.AtomicInteger(ids.size)
                    val matches = java.util.Collections.synchronizedList(mutableListOf<TdApi.Chat>())
                    ids.forEach { id ->
                        active.send(TdApi.GetChat(id), object : Client.ResultHandler {
                            override fun onResult(chatResult: TdApi.Object) {
                                if (chatResult is TdApi.Chat && chatResult.title == "Backgram Cloud" &&
                                    chatResult.type is TdApi.ChatTypeSupergroup &&
                                    !(chatResult.type as TdApi.ChatTypeSupergroup).isChannel) {
                                    matches.add(chatResult)
                                }
                                if (remaining.decrementAndGet() == 0) {
                                    val found = synchronized(matches) { matches.toList() }
                                    when (found.size) {
                                        1 -> saveCloudGroup(found.single())
                                        0 -> mutableCloudGroup.value = CloudGroupUiState(notFound = true)
                                        else -> mutableCloudGroup.value = CloudGroupUiState(
                                            error = "More than one group is named Backgram Cloud. Rename the intended private group to a unique title, then search again."
                                        )
                                    }
                                }
                            }
                        })
                    }
                }
            })
        } catch (t: Throwable) {
            mutableCloudGroup.value = CloudGroupUiState(error = t.message ?: "Could not search for the Backgram cloud group.")
        }
    }

    private fun saveCloudGroup(chat: TdApi.Chat) {
        cloudPreferences.edit().putLong("chat_id", chat.id).putString("chat_title", chat.title).apply()
        mutableCloudGroup.value = CloudGroupUiState(chatId = chat.id, title = chat.title)
    }


    /** Restores the committed snapshot and replays the Telegram-backed journal. */
    fun restoreOrInitializeCloudManifest() {
        runManifestOperation("Reading cloud catalogue…") { active, chatId ->
            val snapshots = SnapshotRecoveryCoordinator(TdLibSnapshotStore(active, chatId))
            val restored = snapshots.recover().snapshot
            if (restored == null) {
                snapshots.publish(CloudManifest(
                    revision = 1L, parentRevision = null,
                    createdAtEpochMillis = System.currentTimeMillis(),
                    folders = emptyList(), files = emptyList(),
                ))
            }
            val journal = TdLibManifestJournalStore(active, chatId)
            val base = snapshots.recover().snapshot?.manifest ?: throw IllegalStateException("No committed cloud snapshot could be recovered")
            val events = journal.readAll()
            val replay = ManifestJournalReplayer.replay(base, events)
            CloudManifestUiState(
                revision = replay.manifest.revision,
                folders = replay.manifest.folders.sortedBy { it.name.lowercase() },
                files = replay.manifest.files.sortedBy { it.name.lowercase() },
                journalEntries = events.size,
                message = if (restored == null) "Cloud catalogue initialized." else
                    "Cloud catalogue restored; ${replay.appliedEntryIds.size} journal change(s) replayed."
            )
        }
    }

    /** Copies a user-selected SAF document into private staging and verifies its SHA-256. */
    fun stageLocalFile(uri: Uri) {
        if (mutableState.value.step != TelegramAuthStep.READY || mutableCloudGroup.value.chatId == null) {
            mutableLocalFileState.value = LocalFileUiState(error = "Connect Telegram and prepare the Backgram Cloud group first.")
            return
        }
        if (mutableLocalFileState.value.isWorking) return
        mutableLocalFileState.value = LocalFileUiState(isWorking = true)
        Thread {
            try {
                val staged = LocalFileStager(
                    app.contentResolver,
                    File(app.filesDir, "backgram-staging")
                ).stage(uri)
                mutableLocalFileState.value = LocalFileUiState(
                    stagedFile = staged
                )
            } catch (t: Throwable) {
                mutableLocalFileState.value = LocalFileUiState(
                    error = t.message ?: "Could not stage the selected document."
                )
            }
        }.apply { name = "Backgram-FileStaging"; isDaemon = true }.start()
    }

    /** Persists a sync candidate immediately; staging and upload happen one file at a time. */
    fun stageAndUploadSyncFile(local: LocalSyncFile) = enqueueSyncUpload(local)

    fun enqueueSyncUpload(local: LocalSyncFile) {
        enqueueSyncUploadInternal(local, null, null)
    }

    /** Queues a local update under a temporary cloud path; the previous cloud version is retained. */
    fun enqueueVersionedSyncUpload(local: LocalSyncFile, oldCloudFileId: String) {
        require(oldCloudFileId.isNotBlank()) { "A cloud file version must be selected." }
        val originalPath = local.relativePath
        val fileName = File(originalPath).name
        val temporaryFolder = ".backgram-pending-${UUID.randomUUID()}"
        enqueueSyncUploadInternal(local.copy(relativePath = "$temporaryFolder/$fileName"), oldCloudFileId, originalPath)
    }

    private fun enqueueSyncUploadInternal(
        local: LocalSyncFile,
        replaceCloudFileId: String?,
        replacementTargetRelativePath: String?,
    ) {
        runCatching { syncUploadQueue.enqueue(local, replaceCloudFileId, replacementTargetRelativePath) }
            .onSuccess { processNextSyncUpload() }
            .onFailure { mutableLocalFileState.value = LocalFileUiState(error = it.message ?: "Could not save sync upload queue.") }
    }

    private fun processNextSyncUpload() {
        val item: SyncUploadQueueItem
        synchronized(this) {
            if (syncUploadStarting || manifestOperationRunning || pendingSyncDownloads.isNotEmpty()) return
            if (mutableState.value.step != TelegramAuthStep.READY ||
                mutableCloudGroup.value.chatId == null || mutableManifestState.value.revision == null) return
            if (mutableLocalFileState.value.isWorking) return
            if (transferSessionStore.all().any {
                it.direction == TransferDirection.UPLOAD && it.status == TransferStatus.RUNNING
            }) return
            item = syncUploadQueue.nextPending() ?: return
            syncUploadQueue.markRunning(item.id)
            syncUploadStarting = true
        }
        Thread {
            try {
                val staged = item.stagedFile?.takeIf { File(it.localPath).isFile } ?: LocalFileStager(
                    app.contentResolver,
                    File(app.filesDir, "backgram-staging")
                ).stage(Uri.fromFile(File(item.localFile.absolutePath)))
                require(staged.sizeBytes == item.localFile.sizeBytes &&
                    staged.sha256.equals(item.localFile.sha256, true)) {
                    "Local file changed after sync analysis. Analyze changes again before uploading."
                }
                syncUploadQueue.saveStaged(item.id, staged)
                mutableLocalFileState.value = LocalFileUiState(stagedFile = staged)
                uploadStagedFile(item.localFile.relativePath, item.id, item.replaceCloudFileId, item.replacementTargetRelativePath)
            } catch (t: Throwable) {
                syncUploadQueue.markFailed(item.id, t.message ?: "Could not stage sync upload.")
                mutableLocalFileState.value = LocalFileUiState(error = t.message ?: "Could not stage sync upload.")
            } finally {
                synchronized(this) { syncUploadStarting = false }
                processNextSyncUpload()
            }
        }.apply { name = "Backgram-SyncUploadQueue"; isDaemon = true }.start()
    }

    private fun saveVerifiedSyncBaseline(relativePath: String?, cloudFile: CloudFile) {
        if (relativePath.isNullOrBlank()) return
        SyncBaselineStore(File(app.filesDir, "backgram-sync-baselines.json")).upsert(
            SyncBaseline(relativePath, cloudFile.id, cloudFile.sha256)
        )
    }

    private fun saveVerifiedDownloadBaseline(cloudFile: CloudFile) {
        val relativePath = SyncPlanner.cloudRelativePath(cloudFile, mutableManifestState.value.folders)
        saveVerifiedSyncBaseline(relativePath, cloudFile)
    }

    /** Adds a folder-aware download to a serialized queue; only one manifest transfer runs at a time. */
    fun enqueueSyncDownload(cloudFile: CloudFile, destination: File) {
        pendingSyncDownloads.add(Triple(cloudFile, Uri.fromFile(destination), null))
        processNextSyncDownload()
    }

    fun enqueueVersionedSyncDownload(cloudFile: CloudFile, destination: File, expectedLocalSha256: String) {
        require(destination.isFile) { "The existing device file must be present before replacing it." }
        require(expectedLocalSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "The analysed device hash is invalid." }
        pendingSyncDownloads.add(Triple(cloudFile, Uri.fromFile(destination), expectedLocalSha256))
        processNextSyncDownload()
    }

    private fun processNextSyncDownload() {
        synchronized(this) {
            if (manifestOperationRunning || syncUploadStarting) return
            val next = pendingSyncDownloads.poll() ?: return
            // runManifestOperation acquires the same monitor re-entrantly before it starts its worker.
            downloadCloudFile(next.first, next.second, next.third != null, next.third)
        }
    }

    fun clearStagedFile() {
        mutableLocalFileState.value.stagedFile?.let { staged ->
            val resumable = transferSessionStore.get(staged.id)?.let { !it.isFinished } == true
            if (!resumable) File(staged.localPath).delete()
        }
        mutableLocalFileState.value = LocalFileUiState()
    }


    /** Uploads a staged file as verified Telegram document chunks, then commits one logical file record. */
    fun uploadStagedFile(
        syncRelativePath: String? = null,
        syncQueueItemId: String? = null,
        replaceCloudFileId: String? = null,
        replacementTargetRelativePath: String? = null,
    ) {
        val staged = mutableLocalFileState.value.stagedFile
        if (staged == null) {
            mutableLocalFileState.value = mutableLocalFileState.value.copy(error = "Choose and stage a file first.")
            return
        }
        runManifestOperation("Uploading " + staged.displayName + " to Telegram…", allowSyncUploadReservation = syncQueueItemId != null) { active, chatId ->
            val source = File(staged.localPath)
            require(source.isFile && source.length() == staged.sizeBytes) { "The staged file is missing or has changed." }
            val digest = MessageDigest.getInstance("SHA-256")
            source.inputStream().buffered(64 * 1024).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(actualHash.equals(staged.sha256, true)) { "Staged file integrity check failed; upload cancelled." }

            val policy = com.backgram.app.transfer.ChunkPolicy(
                maxUploadBytes = 1_900_000_000L,
                safetyMarginBytes = 100_000_000L
            )
            val descriptors = if (staged.sizeBytes == 0L) emptyList()
                else com.backgram.app.transfer.ChunkPlanner.plan(staged.sizeBytes, policy)
            val planned = if (descriptors.isEmpty()) {
                listOf(TransferChunkSession(index = 0, offsetBytes = 0L, sizeBytes = 0L))
            } else descriptors.map {
                TransferChunkSession(it.index.toInt(), it.offsetBytes, it.sizeBytes)
            }
            val previousSession = transferSessionStore.get(staged.id)
            var session = previousSession ?: transferSessionStore.save(TransferSession(
                id = staged.id,
                direction = TransferDirection.UPLOAD,
                logicalFileId = staged.id,
                displayName = staged.displayName,
                localPath = staged.localPath,
                originalUri = staged.originalUri,
                mimeType = staged.mimeType,
                sizeBytes = staged.sizeBytes,
                fileSha256 = staged.sha256,
                chunks = planned,
                createdAtEpochMs = System.currentTimeMillis(),
                syncRelativePath = syncRelativePath,
                syncQueueItemId = syncQueueItemId,
                replaceCloudFileId = replaceCloudFileId,
                replacementTargetRelativePath = replacementTargetRelativePath
            ))
            require(session.direction == TransferDirection.UPLOAD &&
                session.logicalFileId == staged.id &&
                session.sizeBytes == staged.sizeBytes &&
                session.fileSha256.equals(staged.sha256, true) &&
                session.localPath == staged.localPath &&
                session.chunks.map { Triple(it.index, it.offsetBytes, it.sizeBytes) } ==
                    planned.map { Triple(it.index, it.offsetBytes, it.sizeBytes) }) {
                "A saved transfer session does not match this staged file."
            }
            require(session.status != TransferStatus.CANCELLED) { "This transfer was cancelled. Stage the file again to start a new upload." }
            val effectiveSyncRelativePath = syncRelativePath ?: session.syncRelativePath
            val effectiveSyncQueueItemId = syncQueueItemId ?: session.syncQueueItemId
            val effectiveReplaceCloudFileId = replaceCloudFileId ?: session.replaceCloudFileId
            val effectiveReplacementTargetPath = replacementTargetRelativePath ?: session.replacementTargetRelativePath
            session = transferSessionStore.save(session.copy(
                status = TransferStatus.RUNNING,
                lastError = null,
                syncRelativePath = effectiveSyncRelativePath,
                syncQueueItemId = effectiveSyncQueueItemId,
                replaceCloudFileId = effectiveReplaceCloudFileId,
                replacementTargetRelativePath = effectiveReplacementTargetPath
            ))
            val uploadedChunks = mutableListOf<CloudChunk>()
            val temporaryParts = mutableListOf<File>()
            try {
                // The worker monitors this live transfer and resumes it if Android kills the app process.
                BackgroundTransferScheduler.enqueue(app, session.id)
                // Recover Telegram messages accepted by Telegram just before the app/process died,
                // but whose message IDs were not yet persisted in the local transfer journal.
                val orphanedMessages = if (previousSession != null &&
                    previousSession.chunks.any { it.status == TransferChunkStatus.PENDING }) {
                    findOrphanedUploadChunks(active, chatId, staged.id)
                } else emptyMap()
                planned.forEach { plan ->
                    ensureTransferNotCancelled(session.id)
                    val saved = session.chunks[plan.index]
                    if (saved.status == TransferChunkStatus.COMPLETED) {
                        val messageId = saved.telegramMessageId
                            ?: throw IllegalStateException("Saved chunk ${plan.index} is missing its Telegram message id.")
                        val remoteId = saved.telegramFileId
                            ?: throw IllegalStateException("Saved chunk ${plan.index} is missing its Telegram file id.")
                        val hash = saved.sha256
                            ?: throw IllegalStateException("Saved chunk ${plan.index} is missing its integrity hash.")
                        uploadedChunks += CloudChunk(
                            plan.index, plan.offsetBytes, plan.sizeBytes, hash, messageId, remoteId
                        )
                        return@forEach
                    }

                    val part = File.createTempFile("backgram-chunk-", ".part", app.cacheDir)
                    temporaryParts += part
                    if (plan.sizeBytes > 0L) {
                        java.io.RandomAccessFile(source, "r").use { input ->
                            java.io.FileOutputStream(part).use { output ->
                                input.seek(plan.offsetBytes)
                                val buffer = ByteArray(64 * 1024)
                                var remaining = plan.sizeBytes
                                while (remaining > 0L) {
                                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    require(count > 0) { "Staged file ended while preparing chunk ${plan.index}." }
                                    output.write(buffer, 0, count)
                                    remaining -= count.toLong()
                                }
                                output.flush()
                                output.fd.sync()
                            }
                        }
                    }
                    val chunkDigest = MessageDigest.getInstance("SHA-256")
                    part.inputStream().buffered(64 * 1024).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) { val n = input.read(buffer); if (n < 0) break; chunkDigest.update(buffer, 0, n) }
                    }
                    val hash = chunkDigest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    val marker = "backgram:v1:${staged.id}:${plan.index}:${hash}"
                    val uploaded = orphanedMessages[marker] ?: uploadDocumentPart(
                        active, chatId, part, staged.id, plan.index, hash
                    )
                    uploadedChunks += CloudChunk(
                        plan.index, plan.offsetBytes, plan.sizeBytes, hash, uploaded.first, uploaded.second
                    )
                    val updatedChunks = session.chunks.toMutableList()
                    updatedChunks[plan.index] = saved.copy(
                        sha256 = hash,
                        status = TransferChunkStatus.COMPLETED,
                        telegramMessageId = uploaded.first,
                        telegramFileId = uploaded.second
                    )
                    session = transferSessionStore.save(session.copy(chunks = updatedChunks))
                }

                val now = System.currentTimeMillis()
                val snapshots = SnapshotRecoveryCoordinator(TdLibSnapshotStore(active, chatId))
                val base = snapshots.recover().snapshot?.manifest
                    ?: throw IllegalStateException("Initialize or restore the cloud catalogue first.")
                val journal = TdLibManifestJournalStore(active, chatId)
                var current = ManifestJournalReplayer.replay(base, journal.readAll()).manifest
                var parentFolderId: String? = null
                val pathSegments = effectiveSyncRelativePath?.replace('\\', '/')?.split('/')
                if (pathSegments != null) {
                    require(pathSegments.size >= 1 && pathSegments.none { it.isBlank() || it == "." || it == ".." }) {
                        "Sync upload path is invalid."
                    }
                    require(pathSegments.last().equals(staged.displayName, ignoreCase = false)) {
                        "Sync upload path does not match the staged filename."
                    }
                    pathSegments.dropLast(1).forEach { segment ->
                        val existingFolder = current.folders.firstOrNull {
                            it.parentFolderId == parentFolderId && it.name.equals(segment, ignoreCase = true)
                        }
                        if (existingFolder != null) {
                            parentFolderId = existingFolder.id
                        } else {
                            val folder = CloudFolder(UUID.randomUUID().toString(), parentFolderId, segment, now, now)
                            journal.append(ManifestJournalEntry(
                                entryId = UUID.randomUUID().toString(),
                                baseRevision = current.revision,
                                revision = current.revision + 1L,
                                createdAtEpochMillis = now,
                                operation = JournalOperationType.UPSERT_FOLDER,
                                targetId = folder.id,
                                folder = folder
                            ))
                            current = ManifestJournalReplayer.replay(base, journal.readAll()).manifest
                            parentFolderId = folder.id
                        }
                    }
                }
                val cloudFile = CloudFile(
                    id = staged.id, parentFolderId = parentFolderId, name = staged.displayName,
                    mimeType = staged.mimeType, sizeBytes = staged.sizeBytes, sha256 = staged.sha256,
                    modifiedAtEpochMillis = now, chunks = uploadedChunks.sortedBy { it.index }
                )
                val existing = current.files.firstOrNull { it.id == cloudFile.id }
                if (existing == null) {
                    val entry = ManifestJournalEntry(
                        entryId = UUID.randomUUID().toString(), baseRevision = current.revision,
                        revision = current.revision + 1L, createdAtEpochMillis = now,
                        operation = JournalOperationType.UPSERT_FILE, targetId = cloudFile.id, file = cloudFile
                    )
                    journal.append(entry)
                } else {
                    require(existing.sha256.equals(cloudFile.sha256, true) && existing.sizeBytes == cloudFile.sizeBytes) {
                        "A different cloud file already uses this transfer id."
                    }
                }
                var events = journal.readAll()
                current = ManifestJournalReplayer.replay(base, events).manifest
                var baselinePath = effectiveSyncRelativePath
                if (effectiveReplaceCloudFileId != null) {
                    val targetPath = effectiveReplacementTargetPath
                        ?: throw IllegalStateException("Version replacement is missing its canonical device path.")
                    val oldCloudFile = current.files.singleOrNull { it.id == effectiveReplaceCloudFileId }
                        ?: throw IllegalStateException("The cloud version selected for replacement no longer exists.")
                    val uploadedRecord = current.files.singleOrNull { it.id == cloudFile.id }
                        ?: throw IllegalStateException("The verified replacement upload is missing from the cloud catalogue.")
                    val normalizedTarget = targetPath.replace('\\', '/').trim('/')
                    val replacementSegments = pathSegments
                        ?: throw IllegalStateException("Versioned replacement upload path is missing.")
                    val temporaryPath = replacementSegments.joinToString("/")
                    require(replacementSegments.size == 2 && replacementSegments.first().startsWith(".backgram-pending-")) {
                        "Versioned replacement upload did not use an isolated temporary cloud folder."
                    }
                    val actualOldPath = SyncPlanner.cloudRelativePath(oldCloudFile, current.folders)
                    val actualNewPath = SyncPlanner.cloudRelativePath(uploadedRecord, current.folders)

                    if (actualOldPath == normalizedTarget) {
                        require(actualNewPath == temporaryPath) {
                            "The uploaded replacement is not in its isolated temporary cloud folder."
                        }
                        val canonicalReplacement = uploadedRecord.copy(
                            parentFolderId = oldCloudFile.parentFolderId,
                            name = oldCloudFile.name,
                            modifiedAtEpochMillis = now
                        )
                        val replacementPlan = com.backgram.app.sync.VersionedReplacementEngine.planCloudReplacement(
                            current, oldCloudFile.id, canonicalReplacement, now
                        )
                        replacementPlan.entries.forEach(journal::append)
                        events = journal.readAll()
                        current = ManifestJournalReplayer.replay(base, events).manifest
                    } else {
                        // Recover safely if the app stopped after archiving the old record but before promotion.
                        require(current.folders.any {
                            it.id == oldCloudFile.parentFolderId &&
                                it.parentFolderId == null &&
                                it.name == com.backgram.app.sync.VersionedReplacementEngine.VERSIONS_FOLDER_NAME
                        }) {
                            "The previous cloud version moved unexpectedly; manual review is required."
                        }
                        require(actualNewPath == temporaryPath || actualNewPath == normalizedTarget) {
                            "The replacement upload moved to an unexpected cloud path."
                        }
                        if (actualNewPath == temporaryPath) {
                            val targetSegments = normalizedTarget.split('/')
                            require(targetSegments.isNotEmpty() && targetSegments.none { it.isBlank() || it == "." || it == ".." }) {
                                "The canonical replacement path is invalid."
                            }
                            var targetParentId: String? = null
                            targetSegments.dropLast(1).forEach { segment ->
                                val matches = current.folders.filter {
                                    it.parentFolderId == targetParentId && it.name == segment
                                }
                                require(matches.size == 1) { "The original cloud folder path is missing or ambiguous." }
                                targetParentId = matches.single().id
                            }
                            val promoted = uploadedRecord.copy(
                                parentFolderId = targetParentId,
                                name = targetSegments.last(),
                                modifiedAtEpochMillis = now
                            )
                            journal.append(ManifestJournalEntry(
                                entryId = UUID.randomUUID().toString(),
                                baseRevision = current.revision,
                                revision = current.revision + 1L,
                                createdAtEpochMillis = now,
                                operation = JournalOperationType.UPSERT_FILE,
                                targetId = promoted.id,
                                file = promoted
                            ))
                            events = journal.readAll()
                            current = ManifestJournalReplayer.replay(base, events).manifest
                        }
                    }

                    // Remove the isolated staging folder only after the replacement is canonical.
                    val temporaryFolderId = parentFolderId
                    if (temporaryFolderId != null) {
                        val temporaryFolder = current.folders.singleOrNull { it.id == temporaryFolderId }
                        if (temporaryFolder != null) {
                            require(current.files.none { it.parentFolderId == temporaryFolderId } &&
                                current.folders.none { it.parentFolderId == temporaryFolderId }) {
                                "Temporary replacement folder is not empty; refusing to remove it."
                            }
                            journal.append(ManifestJournalEntry(
                                entryId = UUID.randomUUID().toString(),
                                baseRevision = current.revision,
                                revision = current.revision + 1L,
                                createdAtEpochMillis = now,
                                operation = JournalOperationType.DELETE_FOLDER,
                                targetId = temporaryFolder.id
                            ))
                            events = journal.readAll()
                            current = ManifestJournalReplayer.replay(base, events).manifest
                        }
                    }
                    baselinePath = normalizedTarget
                }
                val updated = current
                transferSessionStore.save(session.copy(status = TransferStatus.COMPLETED, lastError = null))
                if (baselinePath != null) {
                    val committedFile = updated.files.firstOrNull {
                        SyncPlanner.cloudRelativePath(it, updated.folders) == baselinePath.replace('\\', '/').trim('/')
                    }
                    if (committedFile != null) saveVerifiedSyncBaseline(baselinePath, committedFile)
                }
                effectiveSyncQueueItemId?.let(syncUploadQueue::remove)
                CloudManifestUiState(
                    revision = updated.revision, folders = updated.folders.sortedBy { it.name.lowercase() },
                    files = updated.files.sortedBy { it.name.lowercase() }, journalEntries = events.size,
                    message = if (effectiveReplaceCloudFileId != null)
                        "New cloud version saved. Previous copy preserved in Backgram Versions."
                    else "Uploaded and verified “" + staged.displayName + "” in " + uploadedChunks.size + " Telegram chunk(s)."
                )
            } catch (t: Throwable) {
                val paused = pausedTransfers.remove(session.id)
                val cancelled = cancelledTransfers.remove(session.id)
                val status = if (paused) TransferStatus.PAUSED
                    else if (cancelled || t is java.util.concurrent.CancellationException) TransferStatus.CANCELLED
                    else TransferStatus.FAILED
                transferSessionStore.save(session.copy(
                    status = status,
                    lastError = if (paused) "Paused by Android; retry when background execution is available."
                        else t.message ?: "Upload interrupted."
                ))
                effectiveSyncQueueItemId?.let { syncUploadQueue.markFailed(it, t.message ?: "Upload interrupted.") }
                refreshTransferSessions()
                throw t
            } finally {
                temporaryParts.forEach { it.delete() }
            }
        }
    }

    /**
     * Finds recent, fully uploaded chunk messages for this logical file. This closes the crash
     * window between Telegram accepting SendMessage and the local session persisting its result.
     * Only exact content-addressed markers are reused; incomplete/failed sends are ignored.
     */
    private fun findOrphanedUploadChunks(
        active: Client,
        chatId: Long,
        logicalFileId: String,
    ): Map<String, Pair<Long, String>> {
        val prefix = "backgram:v1:$logicalFileId:"
        val recovered = linkedMapOf<String, Pair<Long, String>>()
        var fromMessageId = 0L
        var pages = 0
        while (pages < 20) { // bounded scan: at most the latest 2,000 group messages
            val page = awaitTd(
                active, TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false), 60_000L
            ) as? TdApi.Messages ?: break
            if (page.messages.isEmpty()) break
            page.messages.forEach { message ->
                val content = message.content as? TdApi.MessageDocument ?: return@forEach
                val caption = content.caption.text
                if (!caption.startsWith(prefix)) return@forEach
                if (message.sendingState != null) return@forEach
                val document = content.document
                val remoteId = document.document.remote.id
                if (remoteId.isBlank()) return@forEach
                val suffix = caption.removePrefix(prefix)
                val parts = suffix.split(":")
                if (parts.size != 2 || parts[0].toIntOrNull() == null ||
                    !parts[1].matches(Regex("[a-fA-F0-9]{64}"))) return@forEach
                recovered.putIfAbsent(caption, message.id to remoteId)
            }
            val oldestId = page.messages.minOfOrNull { it.id } ?: break
            if (oldestId <= 0L || oldestId == fromMessageId || page.messages.size < 100) break
            fromMessageId = oldestId
            pages++
        }
        return recovered
    }

    private fun uploadDocumentPart(
        active: Client,
        chatId: Long,
        part: File,
        logicalFileId: String,
        chunkIndex: Int,
        chunkHash: String,
    ): Pair<Long, String> {
        val caption = "backgram:v1:$logicalFileId:$chunkIndex:$chunkHash"
        val inputDocument = TdApi.InputDocument(TdApi.InputFileLocal(part.absolutePath), null, false)
        val content = TdApi.InputMessageDocument(inputDocument, TdApi.FormattedText(caption, emptyArray()))
        val sent = awaitTd(active, TdApi.SendMessage(chatId, null, null, null, null, content), 60_000L) as? TdApi.Message
            ?: throw IllegalStateException("Telegram did not return the uploaded chunk message.")
        var confirmed = sent
        val deadline = System.currentTimeMillis() + 5 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            val current = awaitTd(active, TdApi.GetMessage(chatId, sent.id), 30_000L) as? TdApi.Message
                ?: throw IllegalStateException("Could not verify uploaded chunk.")
            val sending = current.sendingState
            if (sending is TdApi.MessageSendingStateFailed) {
                throw IllegalStateException("Telegram chunk upload failed: " + sending.error.message)
            }
            if (sending == null) { confirmed = current; break }
            Thread.sleep(1000L)
        }
        require(confirmed.sendingState == null) { "Telegram chunk upload is still pending. Retry when the connection is stable." }
        val document = (confirmed.content as? TdApi.MessageDocument)?.document
            ?: throw IllegalStateException("Telegram confirmed the chunk, but it is not a document.")
        val remoteId = document.document.remote.id
        require(remoteId.isNotBlank()) { "Telegram did not provide a reusable remote file identifier for the chunk." }
        return confirmed.id to remoteId
    }

    /** Downloads every Telegram chunk, verifies each part and the whole file, then writes the destination. */
    fun downloadCloudFile(cloudFile: CloudFile, destination: Uri, replaceLocalVersion: Boolean = false, expectedLocalSha256: String? = null) {
        runManifestOperation("Downloading " + cloudFile.name + "…") { active, chatId ->
            require(cloudFile.chunks.isNotEmpty() || cloudFile.sizeBytes == 0L) {
                "Cloud file has no downloadable chunks."
            }
            val ordered = cloudFile.chunks.sortedBy { it.index }
            var expectedOffset = 0L
            ordered.forEachIndexed { index, chunk ->
                require(chunk.index == index) { "Cloud chunk sequence is incomplete or duplicated." }
                require(chunk.offsetBytes == expectedOffset) { "Cloud chunk offsets are not contiguous." }
                require(chunk.sizeBytes >= 0L) { "Cloud chunk has an invalid size." }
                expectedOffset = Math.addExact(expectedOffset, chunk.sizeBytes)
            }
            require(expectedOffset == cloudFile.sizeBytes) { "Cloud chunks do not cover the complete logical file." }

            val sessionId = "download-" + MessageDigest.getInstance("SHA-256")
                .digest(cloudFile.id.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val downloadDirectory = File(app.filesDir, "backgram-downloads").apply { mkdirs() }
            val assembled = File(downloadDirectory, "$sessionId.partial")
            val planned = ordered.map { chunk ->
                TransferChunkSession(chunk.index, chunk.offsetBytes, chunk.sizeBytes, sha256 = chunk.sha256)
            }
            var session = transferSessionStore.get(sessionId) ?: transferSessionStore.save(TransferSession(
                id = sessionId,
                direction = TransferDirection.DOWNLOAD,
                logicalFileId = cloudFile.id,
                displayName = cloudFile.name,
                localPath = assembled.absolutePath,
                destinationUri = destination.toString(),
                mimeType = cloudFile.mimeType,
                sizeBytes = cloudFile.sizeBytes,
                fileSha256 = cloudFile.sha256,
                chunks = planned,
                createdAtEpochMs = System.currentTimeMillis(),
                replaceLocalVersion = replaceLocalVersion,
                expectedLocalSha256ForReplacement = expectedLocalSha256
            ))
            require(session.direction == TransferDirection.DOWNLOAD &&
                session.logicalFileId == cloudFile.id &&
                session.sizeBytes == cloudFile.sizeBytes &&
                session.fileSha256.equals(cloudFile.sha256, true) &&
                session.chunks.map { Triple(it.index, it.offsetBytes, it.sizeBytes) } ==
                    planned.map { Triple(it.index, it.offsetBytes, it.sizeBytes) }) {
                "A saved download session does not match this cloud file."
            }
            session = transferSessionStore.save(session.copy(
                destinationUri = destination.toString(),
                replaceLocalVersion = replaceLocalVersion,
                expectedLocalSha256ForReplacement = expectedLocalSha256,
                status = TransferStatus.RUNNING,
                lastError = null
            ))
            try {
                // Keep a durable worker alive to resume the download after process recreation.
                BackgroundTransferScheduler.enqueue(app, session.id)
                java.io.RandomAccessFile(assembled, "rw").use { output ->
                    ordered.forEach { chunk ->
                        ensureTransferNotCancelled(session.id)
                        val saved = session.chunks[chunk.index]
                        val alreadyVerified = saved.status == TransferChunkStatus.COMPLETED &&
                            saved.sha256.equals(chunk.sha256, true) &&
                            assembled.isFile &&
                            assembled.length() >= chunk.offsetBytes + chunk.sizeBytes &&
                            hashFileRange(assembled, chunk.offsetBytes, chunk.sizeBytes).equals(chunk.sha256, true)
                        if (alreadyVerified) return@forEach

                        val message = awaitTd(active, TdApi.GetMessage(chatId, chunk.telegramMessageId), 30_000L) as? TdApi.Message
                            ?: throw IllegalStateException("Telegram cloud message for chunk ${chunk.index} could not be found.")
                        val document = (message.content as? TdApi.MessageDocument)?.document
                            ?: throw IllegalStateException("Telegram message for chunk ${chunk.index} is not a document.")
                        val downloaded = awaitTd(
                            active, TdApi.DownloadFile(document.document.id, 32, 0L, 0L, true), 10 * 60_000L
                        ) as? TdApi.File ?: throw IllegalStateException("Telegram did not return downloaded chunk ${chunk.index}.")
                        require(downloaded.local.isDownloadingCompleted && downloaded.local.path.isNotBlank()) {
                            "Telegram download of chunk ${chunk.index} did not complete."
                        }
                        val part = File(downloaded.local.path)
                        require(part.isFile && part.length() == chunk.sizeBytes) {
                            "Downloaded chunk ${chunk.index} has an unexpected size."
                        }
                        val actualChunkHash = hashFileRange(part, 0L, part.length())
                        require(actualChunkHash.equals(chunk.sha256, true)) {
                            "SHA-256 mismatch in downloaded chunk ${chunk.index}; destination was not changed."
                        }
                        part.inputStream().buffered(64 * 1024).use { input ->
                            val buffer = ByteArray(64 * 1024)
                            output.seek(chunk.offsetBytes)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                        output.setLength(cloudFile.sizeBytes)
                        output.fd.sync()
                        val updatedChunks = session.chunks.toMutableList()
                        updatedChunks[chunk.index] = saved.copy(
                            sha256 = chunk.sha256,
                            status = TransferChunkStatus.COMPLETED,
                            telegramMessageId = chunk.telegramMessageId,
                            telegramFileId = chunk.telegramFileId
                        )
                        session = transferSessionStore.save(session.copy(chunks = updatedChunks))
                    }
                    output.setLength(cloudFile.sizeBytes)
                    output.fd.sync()
                }

                val actualWholeHash = hashFileRange(assembled, 0L, assembled.length())
                require(actualWholeHash.equals(cloudFile.sha256, true)) {
                    "Whole-file SHA-256 mismatch; destination was not changed."
                }

                val fileDestination = if (destination.scheme == "file") {
                    File(destination.path ?: throw IllegalArgumentException("Download destination path is missing."))
                } else null
                if (fileDestination != null) {
                    val parent = fileDestination.parentFile ?: throw IllegalStateException("Download destination has no parent folder.")
                    require(parent.isDirectory && fileDestination.canonicalFile.parentFile == parent.canonicalFile) {
                        "Download destination is outside its expected folder."
                    }
                    require(!java.nio.file.Files.isSymbolicLink(fileDestination.toPath())) {
                        "Download destination is a symbolic link."
                    }
                    if (replaceLocalVersion) {
                        val versionBackup = File(parent, "${fileDestination.name}.backgram-version-${session.createdAtEpochMs}")
                        require(fileDestination.isFile || versionBackup.isFile) {
                            "The current device file and its version backup are both missing; replacement was not applied."
                        }
                        val pending = File(parent, ".${fileDestination.name}.backgram-${session.id}.pending")
                        if (!pending.isFile || pending.length() != cloudFile.sizeBytes ||
                            !hashFileRange(pending, 0L, pending.length()).equals(cloudFile.sha256, true)) {
                            require(!pending.exists() || pending.delete()) { "Could not clear an invalid replacement staging file." }
                            assembled.inputStream().buffered(64 * 1024).use { input ->
                                java.io.FileOutputStream(pending).use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) { val count = input.read(buffer); if (count < 0) break; out.write(buffer, 0, count) }
                                    out.flush()
                                    out.fd.sync()
                                }
                            }
                        }
                        com.backgram.app.sync.VersionedReplacementEngine.replaceLocalFile(
                            fileDestination, pending, cloudFile.sha256, session.createdAtEpochMs, session.expectedLocalSha256ForReplacement
                        )
                    } else if (fileDestination.exists()) {
                        require(fileDestination.isFile && fileDestination.length() == cloudFile.sizeBytes &&
                            hashFileRange(fileDestination, 0L, fileDestination.length()).equals(cloudFile.sha256, true)) {
                            "A different device file already exists at this path; it will not be overwritten."
                        }
                    } else {
                        val pending = File(parent, ".${fileDestination.name}.backgram-${session.id}.pending")
                        require(!pending.exists() || pending.delete()) { "Could not clear an interrupted download staging file." }
                        assembled.inputStream().buffered(64 * 1024).use { input ->
                            java.io.FileOutputStream(pending).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) { val count = input.read(buffer); if (count < 0) break; out.write(buffer, 0, count) }
                                out.flush()
                                out.fd.sync()
                            }
                        }
                        try {
                            java.nio.file.Files.move(pending.toPath(), fileDestination.toPath())
                        } catch (t: Throwable) {
                            pending.delete()
                            throw t
                        }
                    }
                    require(fileDestination.isFile && fileDestination.length() == cloudFile.sizeBytes &&
                        hashFileRange(fileDestination, 0L, fileDestination.length()).equals(cloudFile.sha256, true)) {
                        "Published device file failed final integrity verification."
                    }
                } else {
                    val output = app.contentResolver.openOutputStream(destination, "wt")
                        ?: throw IllegalStateException("Android could not open the selected destination.")
                    assembled.inputStream().buffered(64 * 1024).use { input ->
                        output.buffered(64 * 1024).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) { val count = input.read(buffer); if (count < 0) break; out.write(buffer, 0, count) }
                            out.flush()
                        }
                    }
                }
                transferSessionStore.save(session.copy(status = TransferStatus.COMPLETED, lastError = null))
                if (destination.scheme == "file") saveVerifiedDownloadBaseline(cloudFile)
                mutableManifestState.value.copy(
                    isWorking = false,
                    message = "Downloaded and SHA-256 verified: " + cloudFile.name
                )
            } catch (t: Throwable) {
                val paused = pausedTransfers.remove(session.id)
                val cancelled = cancelledTransfers.remove(session.id)
                val status = if (paused) TransferStatus.PAUSED
                    else if (cancelled || t is java.util.concurrent.CancellationException) TransferStatus.CANCELLED
                    else TransferStatus.FAILED
                transferSessionStore.save(session.copy(
                    status = status,
                    lastError = if (paused) "Paused by Android; retry when background execution is available."
                        else t.message ?: "Download interrupted."
                ))
                refreshTransferSessions()
                throw t
            }
        }
    }

    private fun hashFileRange(file: File, offset: Long, length: Long): String {
        require(offset >= 0L && length >= 0L && file.isFile && file.length() >= offset + length)
        val digest = MessageDigest.getInstance("SHA-256")
        java.io.RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                require(count > 0) { "File ended while verifying a transfer chunk." }
                digest.update(buffer, 0, count)
                remaining -= count.toLong()
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /**
     * Commits an already-uploaded replacement as a new canonical version.
     * The previous file record is moved into Backgram Versions; its Telegram chunks are untouched.
     * Uploading the replacement bytes is intentionally a separate verified transfer step.
     */
    fun commitVersionedCloudReplacement(oldFileId: String, replacement: CloudFile) {
        runManifestOperation("Saving a new cloud file version…") { active, chatId ->
            val snapshots = SnapshotRecoveryCoordinator(TdLibSnapshotStore(active, chatId))
            val base = snapshots.recover().snapshot?.manifest
                ?: throw IllegalStateException("Initialize or restore the cloud catalogue first.")
            val journal = TdLibManifestJournalStore(active, chatId)
            val current = ManifestJournalReplayer.replay(base, journal.readAll()).manifest
            val uploaded = current.files.singleOrNull { it.id == replacement.id }
                ?: throw IllegalStateException("The replacement upload must be present in the current manifest before promotion.")
            require(uploaded.sha256.equals(replacement.sha256, true) &&
                uploaded.sizeBytes == replacement.sizeBytes && uploaded.chunks == replacement.chunks) {
                "Replacement upload metadata does not match the verified cloud record."
            }
            val old = current.files.singleOrNull { it.id == oldFileId }
                ?: throw IllegalStateException("The current cloud version no longer exists.")
            // The replacement may be uploaded under a temporary virtual path first.
            // Promotion changes only its manifest location; the verified Telegram chunks are reused.
            val canonicalReplacement = uploaded.copy(
                parentFolderId = old.parentFolderId,
                name = old.name,
                modifiedAtEpochMillis = System.currentTimeMillis()
            )
            val plan = com.backgram.app.sync.VersionedReplacementEngine.planCloudReplacement(
                current, oldFileId, canonicalReplacement, System.currentTimeMillis()
            )
            plan.entries.forEach(journal::append)
            val events = journal.readAll()
            val updated = ManifestJournalReplayer.replay(base, events).manifest
            CloudManifestUiState(
                revision = updated.revision,
                folders = updated.folders.sortedBy { it.name.lowercase() },
                files = updated.files.sortedBy { it.name.lowercase() },
                journalEntries = events.size,
                message = "New version saved. Previous copy preserved in Backgram Versions."
            )
        }
    }

    /** Deletes the Telegram message first, then writes the durable manifest tombstone. */
    fun deleteCloudFile(cloudFile: CloudFile) {
        runManifestOperation("Deleting " + cloudFile.name + " from Telegram Cloud…") { active, chatId ->
            val ids = cloudFile.chunks.map { it.telegramMessageId }.distinct().toLongArray()
            require(ids.isNotEmpty()) { "Cloud file has no Telegram message references." }
            val deleted = awaitTd(active, TdApi.DeleteMessages(chatId, ids, true), 60_000L)
            require(deleted is TdApi.Ok) { "Telegram did not confirm cloud deletion." }
            val snapshots = SnapshotRecoveryCoordinator(TdLibSnapshotStore(active, chatId))
            val base = snapshots.recover().snapshot?.manifest
                ?: throw IllegalStateException("Cloud catalogue snapshot is unavailable.")
            val journal = TdLibManifestJournalStore(active, chatId)
            val current = ManifestJournalReplayer.replay(base, journal.readAll()).manifest
            require(current.files.any { it.id == cloudFile.id }) { "File is no longer present in the cloud catalogue." }
            val now = System.currentTimeMillis()
            journal.append(ManifestJournalEntry(
                entryId = UUID.randomUUID().toString(), baseRevision = current.revision,
                revision = current.revision + 1L, createdAtEpochMillis = now,
                operation = JournalOperationType.DELETE_FILE, targetId = cloudFile.id
            ))
            val events = journal.readAll()
            val updated = ManifestJournalReplayer.replay(base, events).manifest
            CloudManifestUiState(
                revision = updated.revision, folders = updated.folders.sortedBy { it.name.lowercase() },
                files = updated.files.sortedBy { it.name.lowercase() }, journalEntries = events.size,
                message = "Deleted “" + cloudFile.name + "” from Telegram Cloud."
            )
        }
    }

    private fun awaitTd(active: Client, function: TdApi.Function<*>, timeoutMs: Long): TdApi.Object {
        val latch = CountDownLatch(1)
        var result: TdApi.Object? = null
        active.send(function) { value -> result = value; latch.countDown() }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IllegalStateException("Telegram request timed out.")
        val value = result ?: throw IllegalStateException("Telegram returned no response.")
        if (value is TdApi.Error) throw IllegalStateException("Telegram error " + value.code + ": " + value.message)
        return value
    }

    /** Creates a virtual folder at the selected manifest parent using an immutable journal event. */
    fun createCloudFolder(rawName: String, parentFolderId: String? = null) {
        val name = rawName.trim()
        if (name.isBlank() || name == "." || name == ".." || name.contains("/") || name.contains("\\") || name.length > 255) {
            mutableManifestState.value = mutableManifestState.value.copy(error = "Enter a valid folder name (1–255 characters, without path separators).")
            return
        }
        runManifestOperation("Creating cloud folder…") { active, chatId ->
            val snapshots = SnapshotRecoveryCoordinator(TdLibSnapshotStore(active, chatId))
            val base = snapshots.recover().snapshot?.manifest ?: throw IllegalStateException("Initialize or restore the cloud catalogue first")
            val journal = TdLibManifestJournalStore(active, chatId)
            val current = ManifestJournalReplayer.replay(base, journal.readAll()).manifest
            if (parentFolderId != null && current.folders.none { it.id == parentFolderId }) {
                throw IllegalStateException("The destination cloud folder no longer exists.")
            }
            if (current.folders.any { it.parentFolderId == parentFolderId && it.name.equals(name, ignoreCase = true) }) {
                throw IllegalStateException("A folder with this name already exists in the current location")
            }
            val now = System.currentTimeMillis()
            val folder = CloudFolder(UUID.randomUUID().toString(), parentFolderId, name, now, now)
            journal.append(ManifestJournalEntry(
                entryId = UUID.randomUUID().toString(),
                baseRevision = current.revision,
                revision = current.revision + 1L,
                createdAtEpochMillis = now,
                operation = JournalOperationType.UPSERT_FOLDER,
                targetId = folder.id,
                folder = folder,
            ))
            var events = journal.readAll()
            var updated = ManifestJournalReplayer.replay(base, events).manifest
            var status = "Folder “$name” saved to Telegram."
            if (events.size >= 100) {
                ManifestJournalCompactor(journal, snapshots).compact(base)
                updated = snapshots.recover().snapshot?.manifest
                    ?: throw IllegalStateException("Compacted cloud snapshot could not be recovered")
                events = journal.readAll()
                status += " Snapshot checkpoint created automatically."
            }
            CloudManifestUiState(
                revision = updated.revision,
                folders = updated.folders.sortedBy { it.name.lowercase() },
                files = updated.files.sortedBy { it.name.lowercase() },
                journalEntries = events.size,
                message = status
            )
        }
    }

    private fun runManifestOperation(label: String, allowSyncUploadReservation: Boolean = false, operation: (Client, Long) -> CloudManifestUiState) {
        val chatId = mutableCloudGroup.value.chatId
        val active = client
        if (mutableState.value.step != TelegramAuthStep.READY || chatId == null || active == null) {
            mutableManifestState.value = CloudManifestUiState(error = "Connect Telegram and select the Backgram Cloud group first.")
            return
        }
        synchronized(this) {
            if (manifestOperationRunning || (syncUploadStarting && !allowSyncUploadReservation)) return
            manifestOperationRunning = true
        }
        mutableManifestState.value = mutableManifestState.value.copy(isWorking = true, message = label, error = null)
        Thread {
            try {
                mutableManifestState.value = operation(active, chatId)
            } catch (t: Throwable) {
                mutableManifestState.value = mutableManifestState.value.copy(
                    isWorking = false, error = t.message ?: "Cloud catalogue operation failed."
                )
            } finally {
                synchronized(this) { manifestOperationRunning = false }
                processNextSyncDownload()
                processNextSyncUpload()
            }
        }.apply { name = "Backgram-CloudManifest"; isDaemon = true }.start()
    }

    /** Creates the single private supergroup used as Backgram's Telegram cloud container. */
    fun createCloudGroup() {
        if (mutableState.value.step != TelegramAuthStep.READY) {
            mutableCloudGroup.value = mutableCloudGroup.value.copy(error = "Connect your Telegram account first.")
            return
        }
        if (mutableCloudGroup.value.chatId != null || mutableCloudGroup.value.isCreating || mutableCloudGroup.value.isChecking) return
        mutableCloudGroup.value = CloudGroupUiState(isCreating = true)
        val request = TdApi.CreateNewSupergroupChat(
            "Backgram Cloud",
            false,
            false,
            "Private cloud storage for Backgram. Do not delete messages manually.",
            null,
            0,
            false
        )
        val active = client
        if (active == null) {
            mutableCloudGroup.value = CloudGroupUiState(error = "Telegram client is not ready. Reopen Backgram and try again.")
            return
        }
        try {
            active.send(request, object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    when (result) {
                        is TdApi.Chat -> {
                            val type = result.type
                            if (type !is TdApi.ChatTypeSupergroup || type.isChannel) {
                                mutableCloudGroup.value = CloudGroupUiState(
                                    error = "Telegram did not return a standard supergroup. No cloud group was saved."
                                )
                                return
                            }
                            saveCloudGroup(result)
                        }
                        is TdApi.Error -> mutableCloudGroup.value = CloudGroupUiState(
                            error = "Telegram error ${result.code}: ${result.message}"
                        )
                        else -> mutableCloudGroup.value = CloudGroupUiState(
                            error = "Unexpected Telegram response while creating the cloud group."
                        )
                    }
                }
            })
        } catch (t: Throwable) {
            mutableCloudGroup.value = CloudGroupUiState(error = t.message ?: "Could not create the Backgram cloud group.")
        }
    }

    private fun restoreSavedCloudGroup() {
        val savedId = cloudPreferences.getLong("chat_id", 0L)
        if (savedId == 0L) return
        mutableCloudGroup.value = CloudGroupUiState(isChecking = true)
        val active = client ?: run { mutableCloudGroup.value = CloudGroupUiState(); return }
        active.send(TdApi.GetChat(savedId), object : Client.ResultHandler {
            override fun onResult(result: TdApi.Object) {
                when (result) {
                    is TdApi.Chat -> {
                        val type = result.type
                        if (type is TdApi.ChatTypeSupergroup && !type.isChannel) {
                            mutableCloudGroup.value = CloudGroupUiState(chatId = result.id, title = result.title)
                        } else {
                            mutableCloudGroup.value = CloudGroupUiState(error = "The saved Backgram cloud group is no longer a standard supergroup.")
                        }
                    }
                    is TdApi.Error -> mutableCloudGroup.value = CloudGroupUiState(
                        error = "Saved cloud group is unavailable (${result.code}): ${result.message}"
                    )
                    else -> mutableCloudGroup.value = CloudGroupUiState(error = "Unexpected response while checking the saved cloud group.")
                }
            }
        })
    }

    private fun onAuthorizationState(auth: TdApi.AuthorizationState) {
        when (auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                mutableState.value = TelegramAuthUiState(message = "Preparing Telegram database…")
                try {
                    val request = TdApi.SetTdlibParameters().apply {
                        databaseDirectory = File(app.filesDir, "tdlib").absolutePath
                        filesDirectory = File(app.filesDir, "tdlib/files").absolutePath
                        // TDLib 1.8.x accepts the database key in SetTdlibParameters.
                        databaseEncryptionKey = DatabaseKeyStore(app).getOrCreate()
                        useFileDatabase = true
                        useChatInfoDatabase = true
                        useMessageDatabase = true
                        useSecretChats = false
                        apiId = BuildConfig.TELEGRAM_API_ID
                        apiHash = BuildConfig.TELEGRAM_API_HASH
                        systemLanguageCode = java.util.Locale.getDefault().toLanguageTag()
                        deviceModel = Build.MODEL ?: "Android"
                        systemVersion = Build.VERSION.RELEASE ?: "Android"
                        applicationVersion = BuildConfig.VERSION_NAME
                    }
                    send(request, "Initializing TDLib…")
                } catch (t: Throwable) {
                    fatal("Could not prepare encrypted Telegram database: ${t.message}")
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.PHONE, "Enter your Telegram phone number")
            is TdApi.AuthorizationStateWaitCode -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.CODE, "Enter the login code sent by Telegram")
            is TdApi.AuthorizationStateWaitPassword -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.PASSWORD, "Enter your Telegram two-step verification password")
            is TdApi.AuthorizationStateWaitEmailAddress -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.EMAIL, "Enter the email address requested by Telegram")
            is TdApi.AuthorizationStateWaitEmailCode -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.EMAIL_CODE, "Enter the email verification code")
            is TdApi.AuthorizationStateWaitRegistration -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.REGISTRATION, "Complete Telegram account registration")
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation ->
                mutableState.value = TelegramAuthUiState(TelegramAuthStep.OTHER_DEVICE, "Confirm this login on another Telegram device", otherDeviceLink = auth.link)
            is TdApi.AuthorizationStateWaitPremiumPurchase -> fatal("Telegram says a Premium purchase is required for this account.")
            is TdApi.AuthorizationStateReady -> {
                mutableState.value = TelegramAuthUiState(TelegramAuthStep.READY, "Telegram account connected")
                val savedCloudId = cloudPreferences.getLong("chat_id", 0L)
                if (savedCloudId != 0L) restoreSavedCloudGroup()
                else if (!cloudDiscoveryStarted) discoverCloudGroup()
                client?.send(TdApi.GetMe(), object : Client.ResultHandler {
                    override fun onResult(result: TdApi.Object) {
                        if (result is TdApi.User) {
                            val name = listOf(result.firstName, result.lastName).filter { it.isNotBlank() }.joinToString(" ")
                            mutableState.value = mutableState.value.copy(displayName = name.ifBlank { null })
                        }
                    }
                })
            }
            is TdApi.AuthorizationStateLoggingOut -> mutableState.value = TelegramAuthUiState(message = "Signing out…")
            is TdApi.AuthorizationStateClosing -> mutableState.value = TelegramAuthUiState(message = "Closing Telegram session…")
            is TdApi.AuthorizationStateClosed -> mutableState.value = TelegramAuthUiState(TelegramAuthStep.CLOSED, "Telegram session closed")
            else -> fatal("Unsupported TDLib authorization state: ${auth.javaClass.simpleName}")
        }
    }

    private fun send(function: TdApi.Function<*>, label: String) {
        val active = client
        if (active == null) { error("Telegram client is not ready. Restart Backgram and try again."); return }
        mutableState.value = mutableState.value.copy(message = label, error = null)
        try {
            active.send(function, object : Client.ResultHandler {
                override fun onResult(result: TdApi.Object) {
                    if (result is TdApi.Error) error("Telegram error ${result.code}: ${result.message}")
                }
            })
        } catch (t: Throwable) { error(t.message ?: "Telegram request failed.") }
    }
    private fun resultHandler(label: String) = object : Client.ResultHandler {
        override fun onResult(result: TdApi.Object) {
            if (result is TdApi.Error) error("Telegram error ${result.code}: ${result.message}")
            else mutableState.value = mutableState.value.copy(message = label, error = null)
        }
    }
    private fun error(message: String) { mutableState.value = mutableState.value.copy(error = message) }
    private fun fatal(message: String) {
        mutableState.value = TelegramAuthUiState(TelegramAuthStep.ERROR, "Telegram connection needs attention", message)
    }
}

/** A random TDLib database key encrypted at rest with an Android Keystore AES-GCM key. */
private class DatabaseKeyStore(context: Context) {
    private val file = File(context.filesDir, "tdlib/database-key.enc")
    private val alias = "backgram.tdlib.database-key.v1"

    @Synchronized fun getOrCreate(): ByteArray {
        if (file.exists()) return decrypt(file.readBytes())
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val payload = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(raw)
        file.parentFile?.mkdirs()
        val pending = File(file.parentFile, file.name + ".pending")
        FileOutputStream(pending).use { it.write(payload); it.flush(); it.fd.sync() }
        if (!pending.renameTo(file)) { pending.delete(); throw IllegalStateException("Unable to save encrypted database key") }
        return raw
    }

    private fun decrypt(data: ByteArray): ByteArray {
        require(data.isNotEmpty())
        val size = data[0].toInt() and 0xff
        require(size in 12..16 && data.size > size + 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, data.copyOfRange(1, size + 1)))
        return cipher.doFinal(data.copyOfRange(size + 1, data.size))
    }

    private fun keystoreKey(): Key {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}
