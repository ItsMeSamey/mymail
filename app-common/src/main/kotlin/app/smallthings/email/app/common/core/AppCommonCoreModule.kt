package app.smallthings.email.app.common.core

import app.smallthings.email.app.common.appVersion.DefaultAppVersionProvider
import app.smallthings.email.app.common.core.configstore.appCommonConfigStoreModule
import app.smallthings.email.app.common.core.file.appCommonFileModule
import app.smallthings.email.app.common.core.ui.appCommonCoreUiModule
import app.smallthings.email.core.common.provider.AppVersionProvider
import app.smallthings.email.core.logging.internal.coreLoggingAndroidModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

val appCommonCoreModule: Module = module {
    includes(
        appCommonConfigStoreModule,
        appCommonFileModule,
        appCommonCoreUiModule,
        coreLoggingAndroidModule,
    )

    single<AppVersionProvider> { DefaultAppVersionProvider(context = androidContext(), logger = get()) }
}
