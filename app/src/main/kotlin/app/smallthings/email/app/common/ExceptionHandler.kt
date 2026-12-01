package app.smallthings.email.app.common

import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.file.FileLogSink

private const val TAG = "ExceptionHandler"

internal class ExceptionHandler(
    private val defaultHandler: Thread.UncaughtExceptionHandler?,
    private val logger: Logger,
    private val recordingSink: () -> FileLogSink?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            logger.error(tag = TAG, throwable = e) { "UncaughtException" }
            recordingSink()?.let { sink ->
                runBlocking { sink.flush() }
            }
        } finally {
            defaultHandler?.uncaughtException(t, e)
        }
    }
}
