package app.smallthings.email.core.logging.internal

import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import io.github.vinceglb.filekit.PlatformFile
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.file.FileLogSink
import org.koin.core.qualifier.named
import org.koin.dsl.module

private const val SYNC_DEBUG_LOG_FILE_NAME = "email-sync-debug.txt"

internal val syncDebugLoggingModule = module {
    single<FileLogSink>(named(SYNC_DEBUG_LOG)) {
        FileLogSink(
            level = LogLevel.DEBUG,
            file = syncDebugLogFile(directoryProvider = get()),
        )
    }

    single<SyncDebugLogExporter> {
        DefaultSyncDebugLogExporter(
            fileLogSink = { get<FileLogSink>(named(SYNC_DEBUG_LOG)) },
            logFile = { syncDebugLogFile(directoryProvider = get()) },
            destinationFile = ::uriToPlatformFile,
        )
    }

    single<DebugLogConfigurator> {
        DefaultDebugLogConfigurator(
            syncDebugCompositeSink = get<CompositeLogSink>(named(SYNC_DEBUG_LOG)),
            capture = SyncDebugCapture { get<FileLogSink>(named(SYNC_DEBUG_LOG)) },
            isDebugBuild = get<PlatformConfigProvider>().isDebug,
        )
    }
}

/**
 * Synchronizes and provides a debug log file within the application's files directory.
 *
 * @param directoryProvider An instance of [DirectoryProvider] used to retrieve the platform-specific files directory.
 * @return A [PlatformFile] representing the synchronized debug log file.
 */
private fun syncDebugLogFile(directoryProvider: DirectoryProvider): PlatformFile {
    val filesDirectory = requireNotNull(directoryProvider.getFilesDir().path)
    return PlatformFile(PlatformFile(filesDirectory), SYNC_DEBUG_LOG_FILE_NAME)
}
