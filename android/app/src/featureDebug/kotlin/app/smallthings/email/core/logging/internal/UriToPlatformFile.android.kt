package app.smallthings.email.core.logging.internal

import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import com.eygraber.uri.Uri
import com.eygraber.uri.toAndroidUri
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.writeString
import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.file.FileLogSink

internal fun uriToPlatformFile(uri: Uri): PlatformFile = PlatformFile(uri.toAndroidUri())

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

internal class DefaultSyncDebugLogExporter(
    private val fileLogSink: () -> FileLogSink,
    private val logFile: () -> PlatformFile,
    private val destinationFile: (Uri) -> PlatformFile,
) : SyncDebugLogExporter {
    override suspend fun export(destination: Uri) {
        // FileLogSink only creates its file when flushing events, but an empty log can still be exported.
        val logFile = logFile()
        if (!logFile.exists()) {
            logFile.writeString("")
        }

        fileLogSink().exportAndClear(destinationFile(destination))
    }
}
