package app.smallthings.email.app.composition

import app.smallthings.email.app.composition.core.coreCompositionModule
import app.smallthings.email.app.composition.feature.mail.mailCompositionModule
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.feature.account.core.featureAccountCoreModule
import app.smallthings.email.feature.notification.impl.inject.featureNotificationModule
import app.smallthings.email.feature.notification.impl.intent.action.UpdateServerSettingsNotificationActionIntentCreator
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.dsl.module

internal val appCompositionModule: Module = module {
    includes(
        coreCompositionModule,
        featureAccountCoreModule,
        mailCompositionModule,
        featureNotificationModule,
    )

    factory {
        val context = androidApplication()
        UpdateServerSettingsNotificationActionIntentCreator(
            context = context,
            incomingSettingsIntent = { accountId ->
                FeatureLauncherActivity.getIntent(context, FeatureLauncherTarget.AccountEditIncomingSettings(accountId))
            },
            outgoingSettingsIntent = { accountId ->
                FeatureLauncherActivity.getIntent(context, FeatureLauncherTarget.AccountEditOutgoingSettings(accountId))
            },
        )
    }
}
