package app.smallthings.email.core.logging.internal

import app.smallthings.email.core.logging.LogcatExporter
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
