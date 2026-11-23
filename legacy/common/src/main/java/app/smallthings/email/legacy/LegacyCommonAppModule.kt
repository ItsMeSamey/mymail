package app.smallthings.email.legacy

import app.smallthings.email.compat.feature.widget.message.list.messageListWidgetModule
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetUpdateListener
import app.smallthings.email.compat.feature.widget.unread.unreadWidgetModule
import app.smallthings.email.legacy.account.newAccountModule
import app.smallthings.email.legacy.backends.backendsModule
import app.smallthings.email.legacy.controller.ControllerExtension
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.crypto.openpgp.OpenPgpEncryptionExtractor
import app.smallthings.email.legacy.notification.notificationModule
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister
import app.smallthings.email.legacy.resources.resourcesModule
import app.smallthings.email.legacy.storage.storageModule
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import app.smallthings.email.core.preference.storage.StoragePersister
import org.koin.core.qualifier.named
import org.koin.dsl.module

val legacyCommonAppModule = module {
    single<MessagingListenerProvider> {
        DefaultMessagingListenerProvider(
            listeners = listOf(
                get<UnreadWidgetUpdateListener>(),
            ),
        )
    }
    single(named("controllerExtensions")) { emptyList<ControllerExtension>() }
    single<EncryptionExtractor> { OpenPgpEncryptionExtractor.newInstance() }
    single<StoragePersister> {
        LegacyMailStoragePersister(get(), get())
    }
    single<FeatureFlagProvider> { get<MultiFeatureFlagProviderEvaluator>() }
}

val legacyCommonAppModules = listOf(
    legacyCommonAppModule,
    messageListWidgetModule,
    unreadWidgetModule,
    notificationModule,
    resourcesModule,
    backendsModule,
    storageModule,
    newAccountModule,
)
