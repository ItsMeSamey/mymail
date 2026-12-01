package app.smallthings.email.core.logging.internal

import io.github.vinceglb.filekit.PlatformFile
import net.thunderbird.components.core.logging.DefaultLogger
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.LogSink
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.ToggleableLogger
import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.console.ConsoleLogSink
import net.thunderbird.components.core.logging.file.FileLogSink
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.common.inject.getList
import app.smallthings.email.core.common.inject.singleListOf
import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module

const val DEFAULT_LOGGING_ENABLED = "defaultLoggingEnabled"
const val SYNC_DEBUG_LOG = "syncDebug"
private const val SYNC_DEBUG_LOG_FILE_NAME = "email-sync-debug.txt"

val coreLoggingModule = module {
    single<LogLevelProvider> { LogLevelProvider { get<LogLevel>() } }

    singleListOf<LogSink>(
        { ConsoleLogSink(level = LogLevel.VERBOSE) },
    )

    single<CompositeLogSink> {
        CompositeLogSink(
            logLevelProvider = get(),
            sinks = getList(),
        )
    }

    single {
        ToggleableLogger(
            delegate = DefaultLogger(sink = get<CompositeLogSink>()),
            enabled = get<PlatformConfigProvider>().isDebug && get<Boolean>(named(DEFAULT_LOGGING_ENABLED)),
        )
    }.binds(arrayOf(Logger::class))

    single<LoggingControl> {
        val logger = get<ToggleableLogger>()
        val isDebugBuild = get<PlatformConfigProvider>().isDebug
        object : LoggingControl by logger {
            override fun setEnabled(enabled: Boolean) {
                logger.setEnabled(isDebugBuild && enabled)
            }
        }
    }

    single { SyncDebugCapture { get<FileLogSink>(named(SYNC_DEBUG_LOG)) } }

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
            capture = get(),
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
