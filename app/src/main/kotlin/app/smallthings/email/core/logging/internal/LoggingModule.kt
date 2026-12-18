package app.smallthings.email.core.logging.internal

import net.thunderbird.components.core.logging.DefaultLogger
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.LogSink
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.ToggleableLogger
import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.console.ConsoleLogSink
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.common.inject.getList
import app.smallthings.email.core.common.inject.singleListOf
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module

const val DEFAULT_LOGGING_ENABLED = "defaultLoggingEnabled"
const val SYNC_DEBUG_LOG = "syncDebug"

val coreLoggingModule = module {
    includes(syncDebugLoggingModule)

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
}
