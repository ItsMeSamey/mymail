package app.smallthings.email.legacy.job

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.eygraber.uri.Uri
import kotlinx.coroutines.CancellationException
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.update

private const val TAG = "SyncDebugWorker"

class SyncDebugWorker(
    context: Context,
    val baseLogger: Logger,
    private val logExporter: SyncDebugLogExporter,
    private val debugLogConfigurator: DebugLogConfigurator,
    parameters: WorkerParameters,
    val generalSettingsManager: GeneralSettingsManager,
    private val isDebugBuild: Boolean,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val result = try {
            // Enforce the build restriction when queued work executes, not only in the settings UI.
            if (!isDebugBuild) return Result.failure()

            val uriString = inputData.getString("exportUriString")
            if (uriString == null) {
                Result.failure()
            } else {
                logExporter.export(Uri.parse(uriString))
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            baseLogger.error(tag = TAG, message = { "Failed to export log" }, throwable = e)
            Result.failure()
        } finally {
            debugLogConfigurator.updateSyncLogging(false)
            generalSettingsManager.update { settings ->
                settings.copy(debugging = settings.debugging.copy(isSyncLoggingEnabled = false))
            }
        }

        return result
    }
}
