package app.smallthings.email.core.logging

interface DebugLogConfigurator {
    fun updateSyncLogging(isSyncLoggingEnabled: Boolean)

    /** Returns a flush operation only after recording has opened a file sink. */
    fun recordingFlush(): (suspend () -> Unit)? = null
}
