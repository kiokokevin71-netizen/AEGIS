package com.example.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.AegisApplication
import com.example.data.remote.BackgroundRecoveryOutcome
import com.example.data.remote.BridgeConnectionManager

/**
 * Deferrable background recovery task executed by WorkManager when network returns
 * or when periodic recovery is needed after temporary disconnections.
 */
class BridgeRecoveryWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        @Volatile
        var testConnectionManagerOverride: BridgeConnectionManager? = null
    }

    override suspend fun doWork(): Result {
        val manager = testConnectionManagerOverride
            ?: (applicationContext as? AegisApplication)?.bridgeConnectionManager
            ?: return Result.success()

        return when (manager.performBackgroundRecoveryCheck()) {
            BackgroundRecoveryOutcome.HEALTHY_OR_NOOP,
            BackgroundRecoveryOutcome.RECOVERED -> Result.success()
            BackgroundRecoveryOutcome.TRANSIENT_FAILURE -> Result.retry()
            BackgroundRecoveryOutcome.AUTH_FAILURE -> Result.failure()
        }
    }
}
