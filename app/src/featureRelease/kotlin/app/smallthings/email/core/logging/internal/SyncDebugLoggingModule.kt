package app.smallthings.email.core.logging.internal

import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import com.eygraber.uri.Uri
import org.koin.dsl.module

internal val syncDebugLoggingModule = module {
    single<DebugLogConfigurator> {
        object : DebugLogConfigurator {
            override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) = Unit
        }
    }
    single<SyncDebugLogExporter> {
        object : SyncDebugLogExporter {
            override suspend fun export(destination: Uri): Unit = error("Sync log export is unavailable in this build")
        }
    }
}
