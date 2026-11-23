package app.smallthings.email.app.common.feature

import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract
import app.smallthings.email.compat.feature.launcher.di.featureLauncherModule
import app.smallthings.email.app.common.feature.account.appCommonFeatureAccountModule
import app.smallthings.email.app.common.feature.mail.appCommonFeatureMailModule
import app.smallthings.email.feature.account.avatar.di.featureAccountAvatarModule
import app.smallthings.email.feature.mail.message.composer.internal.featureMessageComposerModule
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

internal val appCommonFeatureModule = module {
    includes(appCommonFeatureMailModule)
    includes(appCommonFeatureAccountModule)
    includes(featureAccountAvatarModule)
    includes(featureLauncherModule)
    includes(featureMessageComposerModule)

    factory<FeatureLauncherExternalContract.MessageListLauncher> {
        MessageListLauncher(
            context = androidContext(),
        )
    }

    single<NavigationDrawerExternalContract.DrawerConfigLoader> {
        NavigationDrawerConfigLoader(get())
    }

    single<NavigationDrawerExternalContract.DrawerConfigWriter> {
        NavigationDrawerConfigWriter(get())
    }
}
