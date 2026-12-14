package com.backgram.app.transfer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.Constraints
import com.backgram.app.BackgramRuntime
import com.backgram.app.R
import com.backgram.app.telegram.TelegramAuthStep
import com.backgram.app.transfer.TransferStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** Enqueues a durable, network-constrained transfer that survives Activity/process recreation. */
object BackgroundTransferScheduler {
    internal const val KEY_SESSION_ID = "transfer_session_id"

    fun enqueue(context: Context, sessionId: String) {
        require(sessionId.isNotBlank())
        val request = OneTimeWorkRequestBuilder<BackgroundTransferWorker>()
            .setInputData(Data.Builder().putString(KEY_SESSION_ID, sessionId).build())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria( androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            workName(sessionId), ExistingWorkPolicy.KEEP, request
        )
    }

    fun cancel(context: Context, sessionId: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(workName(sessionId))
    }

    internal fun workName(sessionId: String) = "backgram-transfer-$sessionId"
}

class BackgroundTransferWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val sessionId = inputData.getString(BackgroundTransferScheduler.KEY_SESSION_ID)
            ?: return Result.failure()
        val manager = BackgramRuntime.telegram(applicationContext)
        try {
            setForeground(createForegroundInfo("Preparing secure Telegram connection"))
            manager.start()

            val auth = withTimeoutOrNull(120_000L) {
                manager.state.first { it.step == TelegramAuthStep.READY || it.step == TelegramAuthStep.ERROR }
            } ?: run {
                pauseForRetry(manager, sessionId)
                return Result.retry()
            }
            if (auth.step != TelegramAuthStep.READY) {
                pauseForRetry(manager, sessionId)
                return Result.failure()
            }

            val group = withTimeoutOrNull(90_000L) {
                manager.cloudGroupState.first { it.chatId != null || it.error != null }
            } ?: run {
                pauseForRetry(manager, sessionId)
                return Result.retry()
            }
            if (group.chatId == null) {
                pauseForRetry(manager, sessionId)
                return Result.failure()
            }

            // A fresh worker process must restore the cloud catalogue before retrying downloads.
            manager.restoreOrInitializeCloudManifest()
            val catalogue = withTimeoutOrNull(180_000L) {
                manager.manifestState.first { !it.isWorking && (it.revision != null || it.error != null) }
            } ?: run {
                pauseForRetry(manager, sessionId)
                return Result.retry()
            }
            if (catalogue.revision == null) {
                pauseForRetry(manager, sessionId)
                return Result.retry()
            }

            var session = manager.getTransferSession(sessionId) ?: return Result.failure()
            if (session.status == TransferStatus.COMPLETED) return Result.success()
            if (session.status == TransferStatus.CANCELLED) return Result.failure()
            if (session.status != TransferStatus.RUNNING) {
                manager.retryTransfer(sessionId)
            }

            var lastPausedRetryAt = System.currentTimeMillis()
            var lastNotificationAt = 0L
            while (true) {
                delay(1_500L)
                manager.refreshTransferSessions()
                session = manager.getTransferSession(sessionId) ?: return Result.failure()
                val now = System.currentTimeMillis()
                if (session.status == TransferStatus.PAUSED && now - lastPausedRetryAt >= 10_000L) {
                    lastPausedRetryAt = now
                    manager.retryTransfer(sessionId)
                }
                if (now - lastNotificationAt >= 30_000L) {
                    lastNotificationAt = now
                    setForeground(createForegroundInfo("Transferring ${session.displayName}"))
                }
                when (session.status) {
                    TransferStatus.COMPLETED -> return Result.success()
                    TransferStatus.CANCELLED -> return Result.failure()
                    TransferStatus.FAILED -> return if (runAttemptCount < 4) Result.retry() else Result.failure()
                    TransferStatus.PENDING, TransferStatus.RUNNING, TransferStatus.PAUSED -> {
                        // The worker remains foreground while TDLib performs chunk I/O.
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (!manager.isUserCancellationRequested(sessionId)) {
                manager.pauseTransfer(sessionId)
            }
            throw cancelled
        } catch (error: Throwable) {
            pauseForRetry(manager, sessionId)
            return if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }

    private fun pauseForRetry(manager: com.backgram.app.telegram.TdLibManager, sessionId: String) {
        if (!manager.isUserCancellationRequested(sessionId)) {
            manager.pauseTransfer(sessionId)
        }
    }

    private fun createForegroundInfo(message: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "backgram_transfers"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Backgram transfers", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Backgram transfer")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(4107, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(4107, notification)
        }
    }
}
