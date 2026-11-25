package app.smallthings.email.legacy.job

import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

class FileLogLimitWorkManager(
    private val workManager: WorkManager,
) {
    suspend fun scheduleFileLogTimeLimit(contentUriString: String): Flow<WorkInfo?> {
        val data = workDataOf("exportUriString" to contentUriString)
        val workRequest: OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncDebugWorker>()
                .setInitialDelay(TWENTY_FOUR_HOURS, TimeUnit.HOURS)
                .setInputData(data)
                .addTag(SYNC_TAG)
                .setBackoffCriteria(BackoffPolicy.LINEAR, INITIAL_BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
                .build()
        try {
            workManager.enqueueUniqueWork(SYNC_TAG, ExistingWorkPolicy.REPLACE, workRequest).await()
        } catch (error: CancellationException) {
            workManager.cancelWorkById(workRequest.id)
            throw error
        }
        return workManager.getWorkInfoByIdFlow(workRequest.id)
    }

    fun cancelFileLogTimeLimit() {
        workManager.cancelUniqueWork(SYNC_TAG)
    }

    companion object {
        const val SYNC_TAG = "sync_debug_timer"
        private const val INITIAL_BACKOFF_DELAY_MINUTES = 5L
        private const val TWENTY_FOUR_HOURS = 24L
    }
}
