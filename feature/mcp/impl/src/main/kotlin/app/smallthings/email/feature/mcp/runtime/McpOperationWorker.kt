package app.smallthings.email.feature.mcp.runtime

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.smallthings.email.feature.mcp.android.McpEndpoint
import kotlinx.coroutines.CancellationException
import org.koin.mp.KoinPlatform

/** Default WorkManager constructor; persisted mail operations must never be automatically retried. */
class McpOperationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(OPERATION_ID)?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            ?: return Result.failure()
        return try {
            KoinPlatform.getKoin().get<McpEndpoint>().runOperation(id)
            Result.success()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // STARTED recovery is UNKNOWN. READY can be reconciled on the next explicit provider use.
            Result.failure()
        }
    }

    companion object {
        internal const val OPERATION_ID = "operation_id"
    }
}
