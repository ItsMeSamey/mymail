package app.smallthings.email.app.common.core.configstore

import app.smallthings.email.core.configstore.backend.AndroidConfigBackendFileManager
import app.smallthings.email.core.configstore.backend.ConfigBackendFileManager
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module

internal val appCommonConfigStoreModule = module {
    single<ConfigBackendFileManager> {
        AndroidConfigBackendFileManager(
            context = androidApplication(),
        )
    }
}
