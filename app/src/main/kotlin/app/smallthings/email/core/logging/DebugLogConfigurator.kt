package app.smallthings.email.core.logging

import android.net.Uri

interface DebugLogConfigurator {
    fun updateSyncLogging(isSyncLoggingEnabled: Boolean)

    /** Returns a flush operation only after recording has opened a file sink. */
    fun recordingFlush(): (suspend () -> Unit)? = null
}

interface LogcatExporter {
    suspend fun export(destination: Uri)
}
