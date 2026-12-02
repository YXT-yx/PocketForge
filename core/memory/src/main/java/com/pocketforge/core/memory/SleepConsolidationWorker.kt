package com.pocketforge.core.memory

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pocketforge.core.common.WorkspaceManager
import java.util.concurrent.TimeUnit

/**
 * Idle & Charging "Sleep Consolidation" Background Worker.
 * Runs automatically when the Android device is charging and idle to deduplicate semantic memory,
 * prune outdated graph edges, and distill successful episodic runs into L3 Procedural Skills.
 */
class SleepConsolidationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return runCatching {
            val engine = engineProvider?.invoke() ?: HybridMemoryEngine(
                applicationContext,
                WorkspaceManager(applicationContext)
            )
            engine.runSleepConsolidation()
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "pocketforge_sleep_memory_consolidation"

        @Volatile
        var engineProvider: (() -> HybridMemoryEngine)? = null

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()

            val request = PeriodicWorkRequestBuilder<SleepConsolidationWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
