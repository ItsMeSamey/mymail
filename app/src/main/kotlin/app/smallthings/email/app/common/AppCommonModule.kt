package app.smallthings.email.app.common

import app.smallthings.email.legacy.legacyCommonAppModules
import app.smallthings.email.legacy.legacyCoreModule
import app.smallthings.email.legacy.legacyUiModules
import app.smallthings.email.app.common.account.appCommonAccountModule
import app.smallthings.email.app.common.activity.DefaultActivityProvider
import app.smallthings.email.app.common.appConfig.AndroidPlatformConfigProvider
import app.smallthings.email.app.common.core.appCommonCoreModule
import app.smallthings.email.app.common.feature.appCommonFeatureModule
import app.smallthings.email.app.common.startup.appCommonStartupModule
import app.smallthings.email.app.composition.appCompositionModule
import app.smallthings.email.core.android.common.activity.ActivityProvider
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.dsl.module

val appCommonModule: Module = module {
    includes(legacyCommonAppModules)
    includes(legacyCoreModule)
    includes(legacyUiModules)

    includes(
        appCompositionModule,
        appCommonAccountModule,
        appCommonCoreModule,
        appCommonFeatureModule,
        appCommonStartupModule,
    )

    single<PlatformConfigProvider> { AndroidPlatformConfigProvider() }
    single<ActivityProvider>(createdAtStart = true) {
        DefaultActivityProvider(
            application = androidApplication(),
            logger = get(),
        )
    }
}
