package app.smallthings.email.legacy.controller

import android.content.Context
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.domain.GetFolderIdsForTypeUseCase
import app.smallthings.email.compat.legacy.mailstore.domain.SetPushForFolderUseCase
import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerRegistry
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.notification.NotificationStrategy
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountCapabilities
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.notification.api.NotificationManager
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module

val controllerModule = module {
    single {
        MessagingController(
            get<Context>(),
            get<NotificationController>(),
            get<NotificationStrategy>(),
            get<LocalStoreProvider>(),
            get<BackendManager>(),
            get<MessageStoreManager>(),
            get<SaveMessageDataCreator>(),
            get<LocalDeleteOperationDecider>(),
            get<LocalMessageUidPrefixProvider>(),
            get(named("controllerExtensions")),
            get<FeatureFlagProvider>(),
            get<Logger>(named("syncDebug")),
            get<Logger>(),
            get<NotificationManager>(),
            get<OutboxFolderManager>(),
            get<LegacyAccountManager>(),
        )
    } binds arrayOf(MessagingControllerRegistry::class)

    single {
        MessagingControllerWrapper(
            messagingController = get(),
        )
    } bind FolderSynchronizer::class

    single {
        UnifiedFolderSynchronizer(
            accountManager = get(),
            outboxFolderManager = get(),
            folderSynchronizer = get(),
        )
    }

    single<AccountCapabilities> {
        RealAccountCapabilities(
            messagingController = get(),
            accountManager = get(),
        )
    }

    single<MessagingControllerRegistry> { get<MessagingController>() }

    single<MessageCountsProvider> {
        DefaultMessageCountsProvider(
            accountManager = get(),
            messageStoreManager = get(),
            messagingControllerRegistry = get(),
            outboxFolderManager = get(),
            logger = get(),
        )
    }

    single<GetFolderIdsForTypeUseCase> {
        GetFolderIdsForTypeUseCase(
            messageStoreManager = get(),
        )
    }

    single<SetPushForFolderUseCase> {
        SetPushForFolderUseCase(
            messageStoreManager = get(),
        )
    }
}
