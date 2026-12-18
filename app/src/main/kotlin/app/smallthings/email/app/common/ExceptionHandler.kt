package app.smallthings.email.app.common

import app.smallthings.email.core.logging.DebugLogConfigurator
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger

private const val TAG = "ExceptionHandler"

internal class ExceptionHandler(
    private val defaultHandler: Thread.UncaughtExceptionHandler?,
    private val logger: Logger,
    private val debugLogging: DebugLogConfigurator?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            logger.error(tag = TAG, throwable = e) { "UncaughtException" }
            debugLogging?.recordingFlush()?.let { flush ->
                runBlocking { flush() }
            }
        } finally {
            defaultHandler?.uncaughtException(t, e)
        }
    }
}
