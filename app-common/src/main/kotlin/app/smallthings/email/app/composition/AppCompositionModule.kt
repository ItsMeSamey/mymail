package app.smallthings.email.app.composition

import app.smallthings.email.app.composition.core.coreCompositionModule
import app.smallthings.email.app.composition.feature.mail.mailCompositionModule
import app.smallthings.email.feature.account.core.featureAccountCoreModule
import app.smallthings.email.feature.notification.impl.inject.featureNotificationModule
import org.koin.core.module.Module
import org.koin.dsl.module

internal val appCompositionModule: Module = module {
    includes(
        coreCompositionModule,
        featureAccountCoreModule,
        mailCompositionModule,
        featureNotificationModule,
    )
}
