package com.becoming.dashboard.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.becoming.dashboard.platform.AppRuntimeGraph

class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val graph = AppRuntimeGraph.get(applicationContext)
        return when (graph.syncClient.syncNow()) {
            is SyncRunResult.Success -> Result.success()
            is SyncRunResult.AuthOrRevokedError -> Result.failure()
            is SyncRunResult.UnconfiguredOrOffline -> {
                if (graph.syncClient.isCloudConfigured()) Result.retry() else Result.success()
            }
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "guardian_outbox_sync"

        fun enqueueWhenConnected(context: Context) {
            val req = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, req)
        }
    }
}
