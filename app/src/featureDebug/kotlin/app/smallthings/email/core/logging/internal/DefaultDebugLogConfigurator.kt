package app.smallthings.email.core.logging.internal

import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.file.FileLogSink
import app.smallthings.email.core.logging.DebugLogConfigurator

internal class SyncDebugCapture(createSink: () -> FileLogSink) {
    private val sink = lazy(createSink)

    fun forRecording(): FileLogSink = sink.value

    fun ifRecordingWasEnabled(): FileLogSink? = if (sink.isInitialized()) sink.value else null
}

internal class DefaultDebugLogConfigurator(
    private val syncDebugCompositeSink: CompositeLogSink,
    private val capture: SyncDebugCapture,
    private val isDebugBuild: Boolean,
) : DebugLogConfigurator {
    override fun recordingFlush(): (suspend () -> Unit)? = capture.ifRecordingWasEnabled()?.let { it::flush }

    override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) {
        if (isDebugBuild && isSyncLoggingEnabled) {
            syncDebugCompositeSink.manager.add(capture.forRecording())
        } else {
            capture.ifRecordingWasEnabled()?.let { syncDebugCompositeSink.manager.remove(it) }
        }
    }
}
