package app.smallthings.email.core.logging.internal

import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.file.FileLogSink
import app.smallthings.email.core.logging.DebugLogConfigurator

internal class DefaultDebugLogConfigurator(
    private val syncDebugCompositeSink: CompositeLogSink,
    private val syncDebugFileLogSink: FileLogSink,
    private val isDebugBuild: Boolean,
) : DebugLogConfigurator {
    override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) {
        if (isDebugBuild && isSyncLoggingEnabled) {
            syncDebugCompositeSink.manager.add(syncDebugFileLogSink)
        } else {
            syncDebugCompositeSink.manager.remove(syncDebugFileLogSink)
        }
    }
}
