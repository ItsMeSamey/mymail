package app.smallthings.email.legacy.job

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import org.koin.core.parameter.parametersOf
import org.koin.java.KoinJavaComponent.getKoin

class LegacyMailWorkerFactory : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        // Don't attempt to load classes outside of our namespace.
        if (!workerClassName.startsWith("app.smallthings.email.legacy") &&
            !workerClassName.startsWith("app.smallthings.email.app.common")) {
            return null
        }

        val workerClass = Class.forName(workerClassName).kotlin
        return getKoin().getOrNull(workerClass) { parametersOf(workerParameters) }
    }
}
