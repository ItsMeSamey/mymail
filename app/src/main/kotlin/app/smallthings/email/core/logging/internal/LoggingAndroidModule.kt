package app.smallthings.email.core.logging.internal

import android.content.ContentResolver
import android.net.Uri
import app.smallthings.email.core.logging.LogcatExporter
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.io.IOUtils
import org.koin.dsl.module

val coreLoggingAndroidModule = module {
    factory<ProcessExecutor> { RealProcessExecutor() }
    factory<LogcatExporter> {
        AndroidLogcatExporter(
            contentResolver = get(),
            processExecutor = get(),
        )
    }
}

internal class AndroidLogcatExporter(
    private val contentResolver: ContentResolver,
    private val processExecutor: ProcessExecutor,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LogcatExporter {
    override suspend fun export(destination: Uri) {
        return withContext(coroutineDispatcher) {
            val outputStream = contentResolver.openOutputStream(destination, "wt")
                ?: error("Error opening contentUri for writing")

            outputStream.use {
                processExecutor.exec("logcat -d").use { inputStream ->
                    IOUtils.copy(inputStream, outputStream)
                }
            }
        }
    }
}

internal interface ProcessExecutor {
    fun exec(command: String): InputStream
}

internal class RealProcessExecutor : ProcessExecutor {
    override fun exec(command: String): InputStream {
        val process = Runtime.getRuntime().exec(command)
        return process.inputStream
    }
}
