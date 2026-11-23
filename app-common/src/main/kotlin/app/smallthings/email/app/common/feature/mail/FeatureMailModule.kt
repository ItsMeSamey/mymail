package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.legacy.backends.ImapBackendFactory
import app.smallthings.email.legacy.mailstore.DefaultSpecialFolderUpdater
import app.smallthings.email.app.common.feature.mail.message.mailMessageModule
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.backend.imap.DefaultImapRemoteFolderCreatorFactory
import app.smallthings.email.backend.imap.ImapRemoteFolderCreatorFactory
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal val appCommonFeatureMailModule = module {

    includes(mailMessageModule)

    factory<SpecialFolderUpdater.Factory> {
        DefaultSpecialFolderUpdater.Factory(
            accountManager = get(),
            remoteFolderQueryRepository = get(),
            folderDetailsRepository = get(),
            specialFolderSelectionStrategy = get(),
            coroutineScope = get(named("AppCoroutineScope")),
            logger = get(),
        )
    }

    single<ImapRemoteFolderCreatorFactory> {
        DefaultImapRemoteFolderCreatorFactory(
            logger = get(),
            backendFactory = get<ImapBackendFactory>(),
        )
    }

    single<RemoteFolderCreator.Factory> {
        RemoteFolderCreatorResolver(
            accountManager = get(),
            imapFactory = get(),
        )
    }
}
